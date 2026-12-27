//! NetworkManager is the only backend.

pub(crate) mod networkmanager;
pub mod setup_ap;

use std::future::Future;
use std::time::Duration;

use async_trait::async_trait;
use backon::{ConstantBuilder, Retryable};
use eyre::Result;

use crate::accessory_settings::AccessoryStore;

pub struct AccessoryWifi {
    pub iface: String,
}

// async_trait adds its own #[must_use] to the boxed futures.
#[allow(clippy::double_must_use)]
#[async_trait]
pub trait WifiBackend: Send + Sync {
    /// Announced over iAP2 and used to associate.
    async fn get_wifi_mac(&self) -> Result<String>;

    async fn check_ready(&self) -> Result<()> {
        Ok(())
    }

    /// Reuses a live connection; applies [`crate::accessory_settings`].
    async fn connect_to_accessory_wifi(
        &self,
        ssid: &str,
        passphrase: &str,
        accessory_mac: Option<&str>,
    ) -> Result<AccessoryWifi>;
}

pub(crate) fn build(wifi: slipstream::config::Wifi) -> Box<dyn WifiBackend> {
    Box::new(networkmanager::NetworkManagerBackend { wifi })
}

fn reuse_if_live(
    ssid: impl std::fmt::Display,
    checked: Result<Option<AccessoryWifi>>,
) -> Option<AccessoryWifi> {
    match checked {
        Ok(Some(accessory_wifi)) => {
            tracing::info!("Already connected to {ssid}; reusing the live connection");
            Some(accessory_wifi)
        }
        Ok(None) => None,
        Err(e) => {
            tracing::warn!("Couldn't inspect the current connection ({e}); connecting anyway");
            None
        }
    }
}

async fn connect_with_known_settings<F, Fut>(
    accessory_mac: Option<&str>,
    attempt: F,
) -> Result<AccessoryWifi>
where
    F: Fn(bool) -> Fut,
    Fut: Future<Output = Result<AccessoryWifi>>,
{
    let disable_he = accessory_mac.is_some_and(|mac| AccessoryStore::load().get(mac).disable_he);

    (|| attempt(disable_he))
        .retry(ConstantBuilder::new().with_delay(Duration::from_secs(2)))
        .notify(|e, _| tracing::warn!("Bringing up the accessory's WiFi failed ({e}); retrying"))
        .await
}

/// Stable per machine but locally administered: devices ignore a WiFi MAC that nearly matches
/// our Bluetooth address, as the hardware one often does. `SLIPSTREAM_WIFI_MAC` overrides it.
fn announced_wifi_mac(permanent: &str) -> String {
    if let Ok(mac) = std::env::var("SLIPSTREAM_WIFI_MAC") {
        tracing::warn!(%mac, "Announcing an overridden WiFi MAC");
        return mac;
    }
    // FNV-1a.
    let mut h: u64 = 0xcbf2_9ce4_8422_2325;
    for b in permanent.to_ascii_lowercase().as_bytes() {
        h ^= u64::from(*b);
        h = h.wrapping_mul(0x0000_0100_0000_01b3);
    }
    let d = h.to_be_bytes();
    // Unicast, locally administered.
    format!(
        "FE:{:02X}:{:02X}:{:02X}:{:02X}:{:02X}",
        d[0], d[1], d[2], d[3], d[4]
    )
}
