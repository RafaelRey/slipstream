//! iAP2 over Bluetooth up to the WiFi handover.

mod bluetooth;
mod hfp;

pub use bluetooth::IapHost;

use std::{sync::Arc, time::Duration};

use backon::{ConstantBuilder, RetryableWithContext};
use bluer::{Address, Device, rfcomm::ReqError};
use eyre::Result;
use iap2_proto::{error::Iap2Error, iap2::Iap2};
use libslipstream::carplay_init::{CarplayInit, WifiCredentials};
use thiserror::Error;
use tokio::sync::{Semaphore, mpsc, oneshot};
use tokio_stream::StreamExt;
use tokio_util::sync::CancellationToken;
use tokio_util::task::AbortOnDropHandle;

use slipstream::config::Target;

use crate::wireless::bluetooth::{find_target_device, relink, request_is_target};

/// Cancel `handover` once on the accessory's AP; Bluetooth dropping after that is expected.
pub struct WifiOffhand {
    pub creds_tx: mpsc::Sender<WifiCredentials>,
    pub handover: CancellationToken,
}

const ACCEPT_RETRY_DELAY: Duration = Duration::from_secs(1);

/// Before cycling the link, with backoff: cycling a channel about to open tears it down.
const OFFER_WAIT: Duration = Duration::from_secs(20);
const OFFER_WAIT_MAX: Duration = Duration::from_secs(60);

struct LinkCtx {
    host: Arc<IapHost>,
    /// Resolved in the background; only paging needs it.
    device: tokio::sync::watch::Receiver<Option<Device>>,
    target: Target,
    wanted: Option<Address>,
    connect_attempt: Arc<Semaphore>,
}

#[derive(Error, Debug)]
pub enum LinkAttemptError {
    /// Not retryable.
    #[error("iAP2 profiles stream closed")]
    ProfilesClosed,
    #[error("iAP2 error: {0:?}")]
    Iap2(#[from] Iap2Error),
    #[error("Bluer error: {0:?}")]
    BluerError(#[from] bluer::Error),
    #[error("Semaphore acquire error: {0:?}")]
    AcquireError(#[from] tokio::sync::AcquireError),
    #[error("Semaphore try acquire error: {0:?}")]
    TrueAcquireError(#[from] tokio::sync::TryAcquireError),
}

async fn attempt_iap2_link(
    ctx: &mut LinkCtx,
) -> Result<Iap2<bluer::rfcomm::Stream>, LinkAttemptError> {
    let mut profile = ctx.host.iap_profile.lock().await;

    loop {
        tracing::debug!("Waiting for iAP2 connection requests");
        // Rechecked each wait: BlueZ may auto-connect a trusted device meanwhile.
        let mut wait = OFFER_WAIT;
        let rq = loop {
            tokio::select! {
                rq = profile.next() => break rq.ok_or(LinkAttemptError::ProfilesClosed)?,
                _ = tokio::time::sleep(wait) => {
                    let device = ctx.device.borrow().clone();
                    let Some(device) = device else {
                        tracing::debug!("No iAP channel offered; device not resolved yet");
                        continue;
                    };
                    tracing::info!(?wait, "No iAP channel offered; cycling the link");
                    relink(&device, &ctx.connect_attempt).await;
                    wait = (wait * 2).min(OFFER_WAIT_MAX);
                }
            }
        };
        let from = rq.device();
        // Profiles are adapter-wide, and the device may not be resolved yet.
        if !request_is_target(&ctx.host.adapter, from, &ctx.target, ctx.wanted).await {
            tracing::warn!(
                %from, target = %ctx.target,
                "Rejecting iAP2 connection from a device that is not the configured one"
            );
            rq.reject(ReqError::Rejected);
            continue;
        }

        tracing::debug!(%from, "Got connect request");
        let stream = rq.accept()?;
        tracing::debug!("Establishing iAP2 link");
        return Ok(Iap2::start(stream).await?);
    }
}

pub async fn wireless_carplay(
    host: Arc<IapHost>,
    target: Target,
    handoff: WifiOffhand,
    ready_tx: oneshot::Sender<()>,
    accessory_addr_tx: tokio::sync::watch::Sender<Option<String>>,
) -> Result<()> {
    let WifiOffhand { creds_tx, handover } = handoff;
    let adapter = &host.adapter;
    let identity = host.identity.clone();

    // A second relink cancels the first's in-flight connect.
    let connect_attempt = Arc::new(tokio::sync::Semaphore::new(1));

    // Connection requests can arrive before the device resolves.
    let (device_tx, device_rx) = tokio::sync::watch::channel::<Option<Device>>(None);
    let _resolver = AbortOnDropHandle::new(tokio::spawn({
        let adapter = adapter.clone();
        let target = target.clone();
        let connect_attempt = connect_attempt.clone();
        async move {
            match find_target_device(&adapter, &target).await {
                Ok(device) => {
                    // Early, so cached settings apply before AirPlay reports the display.
                    let _ = accessory_addr_tx.send(Some(device.address().to_string()));
                    // The accept loop cycles an existing link.
                    if !device.is_connected().await.unwrap_or(false) {
                        relink(&device, &connect_attempt).await;
                    }
                    let _ = device_tx.send(Some(device));
                }
                Err(e) => tracing::warn!(?e, "Could not resolve the configured device"),
            }
        }
    }));

    let wanted: Option<Address> = target.address().and_then(|a| a.parse().ok());

    let iap2 = ({
        |mut ctx: LinkCtx| async move {
            let res = attempt_iap2_link(&mut ctx).await;
            if let Err(LinkAttemptError::Iap2(e)) = &res {
                tracing::warn!(?e, "No channel carried the iAP2 handshake");
                let device = ctx.device.borrow().clone();
                if let Some(device) = device {
                    relink(&device, &ctx.connect_attempt).await;
                }
            }
            (ctx, res)
        }
    })
    .retry(
        ConstantBuilder::new()
            .with_delay(ACCEPT_RETRY_DELAY)
            .without_max_times(),
    )
    .context(LinkCtx {
        host: host.clone(),
        device: device_rx,
        target: target.clone(),
        wanted,
        connect_attempt,
    })
    .when(|e| !matches!(e, LinkAttemptError::ProfilesClosed))
    .await
    .1?;

    tracing::debug!("iAP2 link established");
    // Its details are only logged here.
    let (accessory_tx, _) = mpsc::channel(1);
    let result = CarplayInit::new(iap2, accessory_tx, creds_tx, ready_tx, identity, handover)
        .run()
        .await;
    tracing::debug!("iAP lifecycle ended");
    result?;
    Ok(())
}
