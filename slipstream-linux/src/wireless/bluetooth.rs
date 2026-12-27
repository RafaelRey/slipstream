//! BlueZ profiles, pairing, and paging a device into opening its iAP channel.

use std::{sync::Arc, time::Duration};

use tap::TapFallible;

use backon::{ConstantBuilder, Retryable};
use bluer::AdapterEvent::DeviceAdded;
use bluer::agent::Agent;
use bluer::rfcomm::{self, ProfileHandle, ReqError, Role};
use bluer::{Adapter, Address, Device, DiscoveryFilter, Session};
use eyre::Result;
use tokio::sync::{Mutex, Semaphore};
use tokio_stream::StreamExt;

use libslipstream::uuid::{CARPLAY_DEVICE_UUID, IAP_ACCESSORY_UUID, IAP_DEVICE_UUID};
use libslipstream::{carplay_init::DeviceIdentity, sdp::iap::iap_service_record};

use slipstream::config::{Hfp, Target};

use crate::wireless::hfp;

const IAP_CHANNEL: u16 = 1;

/// Leaves a window between inquiries for the device to page us.
const DISCOVERY_RESTART_DELAY: Duration = Duration::from_secs(5);

const DEVICE_LIST_POLL: Duration = Duration::from_secs(2);

/// Nothing orders this user unit after bluetoothd.
const ADAPTER_RETRY_DELAY: Duration = Duration::from_secs(1);
const ADAPTER_ATTEMPTS: usize = 30;

/// Page timeouts are often transient.
const PAGE_ATTEMPTS: usize = 3;
const PAGE_RETRY_DELAY: Duration = Duration::from_secs(2);

/// Dropping it deregisters the profiles.
pub struct IapHost {
    pub(crate) adapter: Adapter,
    pub(crate) identity: DeviceIdentity,
    _session: Session,
    /// Held exclusively by a session.
    pub(crate) iap_profile: Mutex<ProfileHandle>,
    _agent: bluer::agent::AgentHandle,
}

fn device_profile() -> rfcomm::Profile {
    rfcomm::Profile {
        uuid: IAP_DEVICE_UUID,
        name: Some(String::from("Wireless iAP")),
        role: Some(Role::Server),
        channel: Some(IAP_CHANNEL),
        require_authentication: Some(true),
        require_authorization: Some(false),
        service_record: Some(iap_service_record(IAP_CHANNEL as u8).to_xml()),
        ..Default::default()
    }
}

/// Registered only so its UUID appears in EIR, which devices check while bonding.
fn carplay_profile() -> rfcomm::Profile {
    advertised_profile(CARPLAY_DEVICE_UUID, "CarPlay")
}

fn advertised_profile(uuid: uuid::Uuid, name: &str) -> rfcomm::Profile {
    rfcomm::Profile {
        uuid,
        name: Some(String::from(name)),
        role: Some(Role::Server),
        // 0 is auto; bluer sends no channel for None.
        channel: Some(0),
        require_authentication: Some(true),
        require_authorization: Some(false),
        ..Default::default()
    }
}

fn colon_address(addr: bluer::Address) -> String {
    addr.iter()
        .map(|b| format!("{b:02X}"))
        .collect::<Vec<_>>()
        .join(":")
}

/// Waits for BlueZ to publish one.
async fn default_adapter(session: &Session) -> Result<Adapter> {
    Ok((|| async { session.default_adapter().await })
        .retry(
            ConstantBuilder::new()
                .with_delay(ADAPTER_RETRY_DELAY)
                .with_max_times(ADAPTER_ATTEMPTS),
        )
        .notify(|e, _| tracing::debug!(%e, "No Bluetooth adapter yet; asking again"))
        .await?)
}

impl IapHost {
    pub async fn bluetooth_address(&self) -> Result<String> {
        Ok(colon_address(self.adapter.address().await?))
    }

    pub async fn start(hfp_identity: Hfp) -> Result<Self> {
        let session = Session::new().await?;
        let agent = session.register_agent(Agent::default()).await?;
        let adapter = default_adapter(&session).await?;
        adapter.set_alias(String::from("slipstream")).await?;
        // Timeout 0 means never.
        adapter.set_pairable(true).await?;
        adapter.set_discoverable_timeout(0).await?;
        adapter.set_discoverable(true).await?;
        let identity = DeviceIdentity {
            name: String::from("slipstream"),
            bluetooth_address: colon_address(adapter.address().await?).to_lowercase(),
        };

        let iap_profile = Mutex::new(session.register_profile(device_profile()).await?);
        // Connects are rejected so they can't pin an fd. A collision means another daemon already
        // advertises the UUID.
        for profile in [carplay_profile()] {
            let name = profile.name.clone().unwrap_or_default();
            let handle = session.register_profile(profile).await;
            let mut handle = match handle {
                Ok(handle) => handle,
                Err(e) => {
                    tracing::warn!(
                        ?e,
                        "Another process holds the {name} profile; leaving it to it"
                    );
                    continue;
                }
            };
            tokio::spawn(async move {
                while let Some(rq) = handle.next().await {
                    tracing::debug!(from = %rq.device(), "Rejecting connection on the {name} profile");
                    rq.reject(ReqError::Rejected);
                }
            });
        }

        match session.register_profile(hfp::profile()).await {
            Ok(handle) => {
                tracing::info!(
                    manufacturer = %hfp_identity.manufacturer,
                    model = %hfp_identity.model,
                    "Serving the hands-free gateway"
                );
                hfp::serve(handle, hfp_identity)
            }
            Err(e) => tracing::warn!(
                ?e,
                "Could not register the hands-free gateway; another process holds it, so the device's \
                 identity probe will go unanswered"
            ),
        }

        tracing::info!("Registered iAP and CarPlay profiles");

        Ok(Self {
            adapter,
            identity,
            _session: session,
            iap_profile,
            _agent: agent,
        })
    }
}

fn page_timed_out(res: &Result<(), bluer::Error>) -> bool {
    res.as_ref()
        .is_err_and(|e| e.message.contains("page-timeout"))
}

/// Cycles the link so the device opens a fresh iAP channel. `Connect()` blocks until every
/// profile has been tried.
pub(crate) async fn relink(device: &Device, gate: &Arc<Semaphore>) {
    // A second disconnect cancels an in-flight connect.
    let Ok(permit) = gate.clone().try_acquire_owned() else {
        tracing::debug!("Relink already in flight; skipping this one");
        return;
    };
    if device.is_connected().await.unwrap_or(false) {
        let dis = device.disconnect().await;
        tracing::debug!(?dis, "Disconnected stale link");
    }
    let device = device.clone();
    tokio::spawn(async move {
        let _permit = permit;
        let res = (|| async { device.connect().await })
            .retry(
                ConstantBuilder::new()
                    .with_delay(PAGE_RETRY_DELAY)
                    .with_max_times(PAGE_ATTEMPTS),
            )
            .await;
        if page_timed_out(&res) {
            tracing::warn!(
                address = %device.address(),
                "Device did not answer {PAGE_ATTEMPTS} pages; it is off, asleep or out of range"
            );
        } else {
            tracing::debug!(?res, "Connection result")
        }
    });
}

pub(crate) async fn request_is_target(
    adapter: &Adapter,
    from: Address,
    target: &Target,
    wanted: Option<Address>,
) -> bool {
    match target {
        Target::Auto => match adapter.device(from) {
            // Only CarPlay devices dial our iAP profile, so unresolved SDP is fine.
            Ok(device) => match device.uuids().await {
                Ok(Some(uuids)) => uuids.contains(&IAP_ACCESSORY_UUID),
                Ok(None) | Err(_) => true,
            },
            Err(_) => false,
        },
        Target::Selector(selector) => match wanted {
            Some(addr) => from == addr,
            None => match adapter.device(from) {
                Ok(device) => device_matches(&device, selector, None).await,
                Err(_) => false,
            },
        },
    }
}

async fn offers_iap(device: &Device) -> bool {
    device
        .uuids()
        .await
        .ok()
        .flatten()
        .is_some_and(|uuids| uuids.contains(&IAP_ACCESSORY_UUID))
}

/// `auto` requires presence, to skip the backlog discovery replays.
async fn matches_target(device: &Device, target: &Target) -> bool {
    match target {
        Target::Auto => is_present(device).await && offers_iap(device).await,
        Target::Selector(selector) => device_matches(device, selector, selector.parse().ok()).await,
    }
}

/// BlueZ sets RSSI during discovery, and connected once linked.
async fn is_present(device: &Device) -> bool {
    matches!(device.rssi().await, Ok(Some(_))) || device.is_connected().await.unwrap_or(false)
}

/// `None` if BlueZ ends the discovery session first.
async fn scan_for_target(adapter: &Adapter, target: &Target) -> Result<Option<Address>> {
    // Set per attempt: bluer refuses while the previous session is still tearing down.
    //
    // No UUID filter: during inquiry BlueZ only has EIR UUIDs, which many devices leave empty.
    adapter
        .set_discovery_filter(DiscoveryFilter {
            discoverable: true,
            transport: bluer::DiscoveryTransport::BrEdr,
            rssi: Some(-100),
            ..DiscoveryFilter::default()
        })
        .await?;

    // bluer re-emits `DeviceAdded` on property changes. The stream must be drained: it's a
    // one-slot channel, and an unread one wedges bluer's forwarding task.
    let mut events = adapter.discover_devices_with_changes().await?;

    while let Some(event) = events.next().await {
        let DeviceAdded(addr) = event else { continue };
        let Ok(device) = adapter.device(addr) else {
            continue;
        };
        if matches_target(&device, target).await {
            tracing::info!(?target, ?addr, "Discovered device");
            return Ok(Some(addr));
        }
    }
    Ok(None)
}

async fn known_target(adapter: &Adapter, target: &Target) -> Result<Option<Device>> {
    for addr in adapter.device_addresses().await? {
        let device = adapter.device(addr)?;
        let matched = match target {
            Target::Auto => {
                device.is_connected().await.unwrap_or(false) && offers_iap(&device).await
            }
            Target::Selector(selector) => {
                device_matches(&device, selector, selector.parse().ok()).await
            }
        };
        if matched {
            tracing::info!(?target, ?addr, "Found the device in BlueZ's device list");
            return Ok(Some(device));
        }
    }
    Ok(None)
}

async fn await_known_target(adapter: &Adapter, target: &Target) -> Device {
    loop {
        match known_target(adapter, target).await {
            Ok(Some(device)) => return device,
            Ok(None) => {}
            Err(e) => tracing::debug!(?e, "Could not read BlueZ's device list; asking again"),
        }
        tokio::time::sleep(DEVICE_LIST_POLL).await;
    }
}

pub(crate) async fn find_target_device(adapter: &Adapter, target: &Target) -> Result<Device> {
    // Connecting is more reliable with no inquiry running.
    if let Some(device) = known_target(adapter, target).await? {
        return prepare_device(device).await;
    }

    tracing::info!(?target, "Looking for the device");

    let found = loop {
        // A device dialling in mid-scan emits no DeviceAdded.
        tokio::select! {
            device = await_known_target(adapter, target) => return prepare_device(device).await,
            res = scan_for_target(adapter, target) => match res {
                Ok(Some(addr)) => break addr,
                // The device may not be powered yet.
                Ok(None) => tracing::debug!(
                    ?target,
                    "Discovery ended without the device; scanning again"
                ),
                Err(e) => tracing::warn!(?e, ?target, "Bluetooth discovery failed; scanning again"),
            },
        }
        tokio::time::sleep(DISCOVERY_RESTART_DELAY).await;
    };

    prepare_device(adapter.device(found)?).await
}

async fn device_matches(device: &Device, target: &str, wanted: Option<Address>) -> bool {
    match wanted {
        Some(addr) => device.address() == addr,
        None => device.alias().await.map(|a| a == target).unwrap_or(false),
    }
}

async fn prepare_device(device: Device) -> Result<Device> {
    let alias = device.alias().await.unwrap_or_default();
    let rssi = device.rssi().await.ok().flatten();
    let class = device.class().await.ok().flatten();
    let was_paired = device.is_paired().await.unwrap_or(false);
    tracing::info!(
        name = alias,
        address = ?device.address(),
        rssi,
        class = class.map(|c| format!("{c:#08x}")),
        was_paired,
        "Preparing configured device"
    );

    if !was_paired {
        // BlueZ often pairs during the profile connect anyway.
        let _ = device.pair().await.tap_err(|e| {
            tracing::warn!(?e, "Pairing failed, continuing to the connection attempt")
        });
    }
    let _ = device.set_trusted(true).await;
    Ok(device)
}

#[cfg(test)]
mod tests {}
