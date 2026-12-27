//! The config portal for picking a device and an uplink network. Plain forms, since it's often
//! opened in iOS's captive-portal sheet.

mod pages;
mod scan;

use std::net::{Ipv4Addr, SocketAddr};
use std::sync::Arc;

use bluer::Adapter;
use tokio::net::TcpListener;
use tokio_util::sync::CancellationToken;
use topcoat::router::{Router, RouterBuilderDiscoverExt};

use slipstream::config::{Config, Wifi};
use slipstream::stored_settings::StoredSettings;

use crate::wifi_connect::setup_ap::{SetupAp, UplinkState};

pub struct PortalState {
    pub wifi: Wifi,
    pub adapter: Adapter,
    /// Must come down before joining a network: same radio.
    pub ap: tokio::sync::Mutex<Option<SetupAp>>,
}

/// Runs while held.
pub struct Portal {
    shutdown: CancellationToken,
    _server: tokio_util::task::AbortOnDropHandle<()>,
    _uplink: tokio_util::task::AbortOnDropHandle<()>,
}

impl Portal {
    /// Raises the setup AP if the uplink adapter is idle. The AP decision is spawned so the
    /// CarPlay session doesn't wait on NetworkManager.
    pub async fn start(config: &Config, adapter: Adapter) -> Option<Self> {
        if !config.portal.enabled {
            tracing::info!("Config portal disabled by [portal] enabled = false");
            return None;
        }
        let state = Arc::new(PortalState {
            wifi: config.wifi.clone(),
            adapter,
            ap: tokio::sync::Mutex::new(None),
        });

        let uplink = tokio::spawn({
            let state = state.clone();
            async move {
                match SetupAp::uplink_state(&state.wifi).await {
                    UplinkState::Idle => *state.ap.lock().await = raise_ap(&state.wifi).await,
                    UplinkState::Busy => tracing::info!(
                        "Uplink adapter is already on a network; not raising the setup one"
                    ),
                    UplinkState::Absent => tracing::info!(
                        "No adapter holds the uplink role, so there is no radio free for the \
                         setup network; serving the portal on whatever this board is already on"
                    ),
                }
            }
        });

        let shutdown = CancellationToken::new();
        let server = tokio::spawn(serve(state, shutdown.clone()));
        Some(Portal {
            shutdown,
            _server: tokio_util::task::AbortOnDropHandle::new(server),
            _uplink: tokio_util::task::AbortOnDropHandle::new(uplink),
        })
    }

    pub fn stop(&self) {
        self.shutdown.cancel();
    }
}

pub async fn raise_ap(wifi: &Wifi) -> Option<SetupAp> {
    let settings = StoredSettings::load();
    let ssid = ap_ssid();
    let passphrase = settings.ap_passphrase().to_owned();
    match SetupAp::raise(wifi, &ssid, &passphrase).await {
        Ok(ap) => {
            if settings.ap_passphrase_is_default() {
                tracing::warn!(
                    %ssid, %passphrase,
                    "Setup network is up on the password it shipped with - the portal will ask \
                     for a new one before it does anything else"
                );
            } else {
                tracing::info!(%ssid, "Setup network is up");
            }
            Some(ap)
        }
        Err(e) => {
            tracing::warn!("Could not raise the setup network: {e}");
            None
        }
    }
}

/// Named by the packaged DHCP option 114 URL; `slipstream-sysctl.conf` lets a user service bind it.
pub const PORT: u16 = 80;

/// Without the sysctl.
pub const FALLBACK_PORT: u16 = 8080;

/// All interfaces, so it stays reachable on the uplink network after the AP goes.
pub async fn serve(state: Arc<PortalState>, shutdown: tokio_util::sync::CancellationToken) {
    let address = crate::wifi_connect::setup_ap::AP_ADDRESS;
    let listener = match TcpListener::bind(SocketAddr::from((Ipv4Addr::UNSPECIFIED, PORT))).await {
        Ok(listener) => {
            tracing::info!("Config portal on http://{address}/");
            listener
        }
        Err(e) => {
            match TcpListener::bind(SocketAddr::from((Ipv4Addr::UNSPECIFIED, FALLBACK_PORT))).await
            {
                Ok(listener) => {
                    // The option 114 URL still names port 80.
                    tracing::warn!(
                        "Port {PORT} refused ({e}); serving the config portal on \
                         http://{address}:{FALLBACK_PORT}/ instead. Phones will not find it on \
                         their own - install slipstream's sysctl drop-in to get port {PORT}"
                    );
                    listener
                }
                Err(fallback) => {
                    tracing::warn!(
                        "Config portal could not bind port {PORT} ({e}) or {FALLBACK_PORT} \
                         ({fallback})"
                    );
                    return;
                }
            }
        }
    };

    let router = Router::builder().discover().app_context(state).build();
    tokio::select! {
        _ = shutdown.cancelled() => tracing::info!("Config portal stopped"),
        result = topcoat::serve(listener, router) => {
            if let Err(e) = result {
                tracing::warn!("Config portal stopped: {e}");
            }
        }
    }
}

pub fn ap_ssid() -> String {
    String::from("slipstream-setup")
}

#[cfg(test)]
mod tests {
    use super::*;

    async fn get(router: &topcoat::router::Router, path: &str) -> (u16, String) {
        let request = topcoat::router::request::Request::builder()
            .uri(path)
            .body(topcoat::router::Body::empty())
            .expect("building a request");
        let response = router.handle(request).await;
        let status = response.status().as_u16();
        let body = topcoat::router::to_bytes(response.into_body(), 1 << 20)
            .await
            .expect("reading the body");
        (status, String::from_utf8_lossy(&body).into_owned())
    }

    /// The pages that read no hardware. One test because they share `STATE_DIRECTORY`.
    #[tokio::test]
    async fn the_shipped_password_gates_every_page_until_it_is_changed() {
        let state_dir =
            std::env::temp_dir().join(format!("slipstream-portal-test-{}", std::process::id()));
        std::fs::create_dir_all(&state_dir).expect("making a state dir");
        // SAFETY: no other test reads STATE_DIRECTORY, and none of this spawns threads.
        unsafe { std::env::set_var("STATE_DIRECTORY", &state_dir) };

        let router = Router::builder().discover().build();

        assert!(StoredSettings::load().ap_passphrase_is_default());
        let (status, _) = get(&router, "/").await;
        assert_eq!(status, 307, "/ should redirect to the password page");

        let (status, html) = get(&router, "/password").await;
        assert_eq!(status, 200);
        assert!(html.contains("<title>slipstream setup</title>"), "{html}");
        assert!(html.contains("name=\"password\""), "{html}");
        assert!(
            html.contains("still on the password slipstream ships with"),
            "{html}"
        );

        StoredSettings::set_ap_passphrase("a better secret").expect("saving a password");

        let (status, html) = get(&router, "/").await;
        assert_eq!(status, 200);
        assert!(html.contains("href=\"/device\""), "{html}");
        assert!(html.contains("href=\"/wifi\""), "{html}");
        assert!(html.contains("<h2>Device</h2>"), "{html}");

        std::fs::remove_dir_all(&state_dir).ok();
    }

    #[test]
    fn the_advertised_port_is_the_privileged_one() {
        assert_eq!(PORT, 80);
        assert_ne!(FALLBACK_PORT, PORT);
    }
}
