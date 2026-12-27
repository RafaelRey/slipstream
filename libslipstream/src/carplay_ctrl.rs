use std::net::SocketAddr;
use std::time::{Duration, Instant};

use catplay_carplay::ctrl::CarPlayCtrlServer;
use catplay_util::EventSleeper;
use eyre::{eyre, Result};
use uuid::Uuid;

/// Waits for the accessory's `ctrl-int/1/connect` invite and returns its AirPlay address and
/// HomeKit pairing id from its `_airplay._tcp` record.
///
/// Accessories that name their receiver over iAP2 do no Bonjour, so keep `timeout` short when
/// there's an address to fall back on.
pub async fn wait_for_carplay_ctrl_probe(
    iface: &str,
    bonjour_id: &str,
    timeout: Duration,
) -> Result<(SocketAddr, Option<Uuid>)> {
    const PORT: u16 = 8082;

    let mut ctrl_server = CarPlayCtrlServer::new(bonjour_id, PORT, iface)
        .map_err(|e| eyre!("Failed to start CarPlay ctrl server: {e}"))?;
    tracing::info!("_carplay-ctrl._tcp advertised on {iface}:{PORT} (id={bonjour_id})");

    let deadline = Instant::now() + timeout;
    let mut announce_interval = tokio::time::interval(Duration::from_millis(1000));

    loop {
        if let Some(invite) = ctrl_server.pop_invite() {
            let addr =
                invite.entry.meta.addrs.first().copied().ok_or_else(|| {
                    eyre!("CarPlay invite had no AirPlay address in Bonjour record")
                })?;
            tracing::info!(
                "Got CarPlay ctrl invite; AirPlay peer at {addr}, pi={:?}",
                invite.entry.data.pi
            );
            return Ok((addr, invite.entry.data.pi));
        }

        if Instant::now() >= deadline {
            return Err(eyre!("Timeout waiting for CarPlay ctrl invite"));
        }

        // pop_invite() only sees invites once sleep() has been polled.
        tokio::select! {
            _ = announce_interval.tick() => {
                let _ = ctrl_server.force_announce();
            }
            _ = ctrl_server.sleep() => {}
        }
    }
}
