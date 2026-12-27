use std::str::FromStr;

use async_trait::async_trait;
use enclose::enclose;
use eyre::{Result, eyre};

use futures::StreamExt;
use nm_automata::{
    ActivationStateFlags, ActiveConnectionState, ActiveProxy, AssignedMacAddress,
    ConnectionProfile, ConnectionSetting, DeviceProxy, DeviceState, DeviceType, Ipv4Method,
    Ipv4Setting, Ipv6Method, Ipv6Setting, MacAddress, NetworkManagerProxy, NonEmpty, ProxyExt,
    SettingsConnectionProxy, SettingsProxy, Ssid, UserSetting, WirelessProxy,
    WirelessSecurityKeyMgmt, WirelessSecuritySetting, WirelessSetting,
};
use std::collections::HashMap;
use std::time::Duration;
use tap::TapFallible;
use tokio::sync::OnceCell;

use slipstream::config::{Wifi, WifiRole};

use super::{AccessoryWifi, WifiBackend};

const ACTIVATION_TIMEOUT: Duration = Duration::from_secs(30);

const PROFILE_NAMESPACE: uuid::Uuid = uuid::uuid!("4c989952-3611-420d-8a26-91c9c035ad10");

/// `user.data` key for the accessory's Bluetooth address, marking our profiles.
const ACCESSORY_TAG: &str = "slipstream.accessory";

static NETWORK_MANAGER: OnceCell<NetworkManagerProxy<'static>> = OnceCell::const_new();

/// Its D-Bus connection owns the profile's activation, so it lives for the process.
pub(crate) async fn get_network_manager() -> &'static NetworkManagerProxy<'static> {
    NETWORK_MANAGER
        .get_or_init(async || {
            let connection = zbus::Connection::system()
                .await
                .expect("Unable to reach the system bus");
            NetworkManagerProxy::new(&connection)
                .await
                .expect("Unable to get networkmanager")
        })
        .await
}

pub(crate) struct NetworkManagerBackend {
    pub(crate) wifi: Wifi,
}

#[async_trait]
impl WifiBackend for NetworkManagerBackend {
    async fn get_wifi_mac(&self) -> Result<String> {
        get_wifi_mac(&self.wifi).await
    }

    async fn connect_to_accessory_wifi(
        &self,
        ssid: &str,
        passphrase: &str,
        accessory_mac: Option<&str>,
    ) -> Result<AccessoryWifi> {
        connect_to_accessory_wifi(&self.wifi, ssid, passphrase, accessory_mac).await
    }
}

async fn connect_to_accessory_wifi(
    wifi: &Wifi,
    ssid: &str,
    passphrase: &str,
    accessory_mac: Option<&str>,
) -> Result<AccessoryWifi> {
    if let Some(accessory_wifi) = super::reuse_if_live(ssid, live_connection(wifi, ssid).await) {
        return Ok(accessory_wifi);
    }

    // The accessory waits for the station we announced over iAP2.
    let announced = get_wifi_mac(wifi).await?;
    let announced_mac = match MacAddress::from_str(&announced) {
        Ok(mac) => AssignedMacAddress::Address(mac),
        Err(e) => {
            tracing::warn!(%announced, ?e, "Announced MAC unparseable; letting NetworkManager pick");
            AssignedMacAddress::Preserve
        }
    };

    // Once, so retries can't land on another adapter.
    let device = wifi_device(wifi).await?;
    let iface = device.interface().await?;
    tracing::info!(%iface, "Joining the accessory on the CarPlay adapter");

    let owned_accessory_mac = accessory_mac.map(str::to_owned);
    super::connect_with_known_settings(
        accessory_mac,
        enclose!((announced_mac, announced, owned_accessory_mac, device, iface) |disable_he| { async move {
            let accessory_mac = owned_accessory_mac.as_deref();
            let profile = accessory_profile(ssid, passphrase, announced_mac, disable_he, accessory_mac, &iface);
            let nm = get_network_manager().await;
            let (conn, active) = match accessory_connection(nm, &profile).await {
                Some(existing) => {
                    tracing::info!(path = ?existing.object_path(), "Reusing this accessory's wifi profile");
                    // The device may have renamed its network.
                    existing.update(&profile).await?;
                    let active = nm
                        .activate_connection(
                            &existing,
                            &device,
                            None,
                        )
                        .await?;
                    (existing, active)
                }
                None => {
                    let (conn, active) = nm
                        .add_and_activate_connection(&profile, &device, None)
                        .await?;
                    tracing::info!(path = ?conn.object_path(), "Connection created");
                    (conn, active)
                }
            };

            if let Err(e) = tokio::time::timeout(ACTIVATION_TIMEOUT, wait_for_activation(&active))
                .await
                .map_err(|_| eyre!("Timed out bringing up the accessory's WiFi connection"))
                .and_then(|r| r)
            {
                conn.delete()
                    .await
                    .tap_err(
                        |e| tracing::debug!(?e, "Could not delete the profile of a failed attempt"),
                    )
                    .ok();
                return Err(e);
            }
            // A wrong MAC only shows up much later, as AirPlay never starting.
            match device.hw_address().await {
                Ok(actual) if actual.eq_ignore_ascii_case(&announced) => {
                    tracing::debug!(%actual, "Associated as the announced address")
                }
                Ok(actual) => tracing::warn!(
                    %actual,
                    %announced,
                    "Associated address is not the one announced over iAP2; the accessory is \
                     watching for a station that will not appear"
                ),
                Err(e) => tracing::debug!(?e, "Could not read back the associated address"),
            }
            accessory_wifi(&device, &active).await
        } }),
    )
    .await
}

pub(crate) async fn connection_by_uuid(
    nm: &NetworkManagerProxy<'_>,
    uuid: &str,
) -> Option<SettingsConnectionProxy<'static>> {
    let settings = SettingsProxy::new(nm.inner().connection()).await.ok()?;
    for conn in settings.connections().await.ok()? {
        let Ok(stored) = conn.get_settings().await else {
            continue;
        };
        if profile_uuid(&stored) == Some(uuid) {
            return Some(conn);
        }
    }
    None
}

/// Deletes stale profiles along the way. Keyed by UUID since some devices pick a new SSID each
/// boot.
async fn accessory_connection(
    nm: &NetworkManagerProxy<'_>,
    profile: &ConnectionProfile,
) -> Option<SettingsConnectionProxy<'static>> {
    let settings = SettingsProxy::new(nm.inner().connection()).await.ok()?;
    let mut keep: Option<SettingsConnectionProxy<'static>> = None;
    for conn in settings.connections().await.ok()? {
        let Ok(stored) = conn.get_settings().await else {
            continue;
        };
        if profile_uuid(&stored).is_some() && profile_uuid(&stored) == profile_uuid(profile) {
            keep = Some(conn);
        } else if superseded_by(&stored, profile) {
            tracing::info!(path = ?conn.object_path(), "Deleting a stale profile for this accessory");
            let _ = conn
                .delete()
                .await
                .tap_err(|e| tracing::warn!(?e, ?conn, "Error deleting connection"));
        }
    }
    keep
}

/// Errs towards deleting: the accessory re-sends its credentials every session.
fn superseded_by(stored: &ConnectionProfile, want: &ConnectionProfile) -> bool {
    let (Some(stored_wireless), Some(want_wireless)) = (&stored.wireless, &want.wireless) else {
        return false;
    };
    if profile_uuid(stored).is_some() && profile_uuid(stored) == profile_uuid(want) {
        return false;
    }
    match (accessory_tag(stored), accessory_tag(want)) {
        (Some(stored_mac), Some(want_mac)) if stored_mac == want_mac => return true,
        (Some(_), _) => {}
        // Untagged but pinned to our invented MAC.
        (None, _) => {
            if matches!(
                want_wireless.assigned_mac_address,
                Some(AssignedMacAddress::Address(_))
            ) && stored_wireless.assigned_mac_address == want_wireless.assigned_mac_address
            {
                return true;
            }
        }
    }
    // Would compete for the AP.
    stored_wireless.ssid.is_some() && stored_wireless.ssid == want_wireless.ssid
}

fn accessory_tag(profile: &ConnectionProfile) -> Option<&str> {
    profile
        .user
        .as_ref()?
        .data
        .as_ref()?
        .get(ACCESSORY_TAG)
        .map(String::as_str)
}

fn profile_uuid(profile: &ConnectionProfile) -> Option<&str> {
    profile.connection.as_ref()?.uuid.as_deref()
}

/// From the Bluetooth address when known, so renames keep the profile.
fn accessory_uuid(ssid: &str, accessory_mac: Option<&str>) -> uuid::Uuid {
    let name = match accessory_mac {
        Some(mac) => format!("bluetooth:{}", mac.to_ascii_lowercase()),
        None => format!("ssid:{ssid}"),
    };
    uuid::Uuid::new_v5(&PROFILE_NAMESPACE, name.as_bytes())
}

/// `disable_he` needs wpa_supplicant with config_disable_he and a patched NetworkManager.
fn accessory_profile(
    ssid: &str,
    passphrase: &str,
    announced_mac: AssignedMacAddress,
    disable_he: bool,
    accessory_mac: Option<&str>,
    iface: &str,
) -> ConnectionProfile {
    let mut wireless = WirelessSetting::default()
        .ssid(ssid)
        .hidden(true)
        .assigned_mac_address(announced_mac);
    // Stock NetworkManager drops the whole wireless setting over an unknown property.
    if disable_he {
        wireless = wireless.disable_he(true);
    }
    // `.connection()` replaces the whole setting, id included.
    let connection = ConnectionSetting::default()
        .id(ssid)
        .uuid(accessory_uuid(ssid, accessory_mac).to_string())
        .interface_name(iface)
        .autoconnect(false);
    let mut profile = ConnectionProfile::new(ssid)
        .connection(connection)
        .wireless(wireless)
        .wireless_security(
            WirelessSecuritySetting::default()
                .key_mgmt(WirelessSecurityKeyMgmt::WpaPsk)
                .psk(passphrase),
        )
        // The device offers a default route with no internet behind it.
        .ipv4(
            Ipv4Setting::default()
                .method(Ipv4Method::Auto)
                .never_default(true),
        )
        .ipv6(
            Ipv6Setting::default()
                .method(Ipv6Method::LinkLocal)
                .never_default(true),
        );
    if let Some(accessory_mac) = accessory_mac {
        profile = profile.user(UserSetting::default().data(HashMap::from([(
            ACCESSORY_TAG.to_owned(),
            accessory_mac.to_owned(),
        )])));
    }
    profile
}

async fn wait_for_activation(active: &ActiveProxy<'_>) -> Result<()> {
    let configured = ActivationStateFlags::IP4_READY | ActivationStateFlags::IP6_READY;
    let mut flag_changes = active.receive_state_flags_changed().await;
    let mut state_changes = active.receive_state_changed().await;
    loop {
        let state = active.state().await?;
        let flags = active.state_flags().await?;
        if state == ActiveConnectionState::Activated && flags.contains(configured) {
            return Ok(());
        }
        if matches!(
            state,
            ActiveConnectionState::Deactivating | ActiveConnectionState::Deactivated
        ) {
            return Err(eyre!(
                "The accessory's WiFi connection went down while activating"
            ));
        }
        tokio::select! {
            Some(_) = flag_changes.next() => {}
            Some(_) = state_changes.next() => {}
            else => return Err(eyre!("NetworkManager stopped reporting on the activation")),
        }
    }
}

/// The current connection if it's on `ssid` and has an address.
async fn live_connection(wifi: &Wifi, ssid: &str) -> Result<Option<AccessoryWifi>> {
    let device = wifi_device(wifi).await?;
    // SSIDs are bytes.
    if device.state().await? != DeviceState::Activated
        || current_ssid(&device).await? != Some(Ssid::from(ssid))
    {
        return Ok(None);
    }
    let Some(active) = device.active_connection().await? else {
        return Ok(None);
    };
    match accessory_wifi(&device, &active).await {
        Ok(accessory_wifi) => Ok(Some(accessory_wifi)),
        Err(e) => {
            tracing::debug!("On {ssid} already, but it isn't usable yet ({e})");
            Ok(None)
        }
    }
}

async fn current_ssid(device: &DeviceProxy<'_>) -> Result<Option<Ssid>> {
    let ssid = match device
        .cast::<WirelessProxy>()
        .await?
        .active_access_point()
        .await?
    {
        Some(access_point) => Some(access_point.ssid().await?),
        None => None,
    };
    Ok(ssid)
}

async fn accessory_wifi(
    device: &DeviceProxy<'_>,
    active: &ActiveProxy<'_>,
) -> Result<AccessoryWifi> {
    // Absent until the IPv4 stage finishes.
    active.ip4_config().await?.ok_or(eyre!(
        "The accessory's connection has no IPv4 configuration yet"
    ))?;
    Ok(AccessoryWifi {
        iface: device.interface().await?,
    })
}

/// Sorted by name so roles are stable across reboots.
async fn wifi_devices() -> Result<Vec<DeviceProxy<'static>>> {
    let mut wifi = Vec::new();
    for device in get_network_manager().await.get_devices().await? {
        if device.device_type().await? == DeviceType::Wifi {
            let iface = device.interface().await.unwrap_or_default();
            wifi.push((iface, device));
        }
    }
    wifi.sort_by(|(a, _), (b, _)| a.cmp(b));
    Ok(wifi.into_iter().map(|(_, device)| device).collect())
}

/// Resolves the link: `device` is relative and names no bus.
fn is_usb(iface: &str) -> bool {
    std::fs::canonicalize(format!("/sys/class/net/{iface}/device"))
        .map(|p| p.to_string_lossy().contains("usb"))
        .unwrap_or(false)
}

/// Walks up to the first `removable`, since drivers point `device` at different levels.
fn is_removable(iface: &str) -> bool {
    let Ok(mut path) = std::fs::canonicalize(format!("/sys/class/net/{iface}/device")) else {
        return false;
    };
    while path.starts_with("/sys/devices") {
        if let Ok(state) = std::fs::read_to_string(path.join("removable")) {
            return state.trim() == "removable";
        }
        let Some(parent) = path.parent() else { break };
        path = parent.to_path_buf();
    }
    false
}

/// Lowest takes the CarPlay role.
fn plugged_in(iface: &str) -> u8 {
    2 * u8::from(is_removable(iface)) + u8::from(is_usb(iface))
}

/// By interface name or either MAC.
async fn device_is(device: &DeviceProxy<'_>, selector: &str) -> bool {
    if device
        .interface()
        .await
        .is_ok_and(|i| i.eq_ignore_ascii_case(selector))
    {
        return true;
    }
    let permanent = match device.cast::<WirelessProxy>().await {
        Ok(wifi) => wifi
            .perm_hw_address()
            .await
            .ok()
            .and_then(|a| a.non_empty()),
        Err(_) => None,
    };
    let current = device.hw_address().await.ok();
    [permanent, current]
        .into_iter()
        .flatten()
        .any(|mac| mac.eq_ignore_ascii_case(selector))
}

/// Unconfigured, CarPlay gets the built-in-looking adapter (fixed, then non-USB) and the uplink
/// the next. Never chosen by state, which would change the announced MAC.
pub(crate) async fn role_device(
    role: WifiRole,
    selector: Option<&str>,
) -> Result<DeviceProxy<'static>> {
    let devices = wifi_devices().await?;
    if devices.is_empty() {
        return Err(eyre!("No wifi devices on system"));
    }

    if let Some(selector) = selector {
        for device in &devices {
            if device_is(device, selector).await {
                return Ok(device.clone());
            }
        }
        return Err(eyre!(
            "No wifi adapter matching '{selector}' for the {role:?} role"
        ));
    }

    let mut carplay = None;
    let mut best = u8::MAX;
    for device in &devices {
        let iface = device.interface().await.unwrap_or_default();
        let score = plugged_in(&iface);
        if score < best {
            best = score;
            carplay = Some(device.clone());
        }
    }
    let carplay = carplay.unwrap_or_else(|| devices[0].clone());

    match role {
        WifiRole::Carplay => Ok(carplay),
        WifiRole::Uplink => {
            let carplay_path = carplay.inner().path().to_owned();
            devices
                .into_iter()
                .find(|d| d.inner().path() != &carplay_path)
                .ok_or(eyre!(
                    "Only one wifi adapter, and CarPlay has it - the uplink needs a second one"
                ))
        }
    }
}

async fn wifi_device(wifi: &Wifi) -> Result<DeviceProxy<'static>> {
    role_device(WifiRole::Carplay, wifi.selector(WifiRole::Carplay)).await
}

async fn get_wifi_mac(wifi: &Wifi) -> Result<String> {
    let device = wifi_device(wifi).await?;
    let wifi: WirelessProxy = device.cast().await?;
    let permanent = match wifi.perm_hw_address().await?.non_empty() {
        Some(permanent) => permanent,
        None => device.hw_address().await?,
    };
    Ok(super::announced_wifi_mac(&permanent))
}

#[cfg(test)]
mod tests {
    use nm_automata::{
        AssignedMacAddress, Ipv4Method, Ipv6Method, Ssid, WirelessBand, WirelessMode,
        WirelessSecurityKeyMgmt,
    };

    /// Shared: the cached D-Bus connection's driver dies with the runtime that made it.
    fn runtime() -> &'static tokio::runtime::Runtime {
        static RUNTIME: std::sync::OnceLock<tokio::runtime::Runtime> = std::sync::OnceLock::new();
        RUNTIME.get_or_init(|| {
            tokio::runtime::Runtime::new().expect("building a runtime for the live tests")
        })
    }

    /// Live and read-only.
    #[test]
    #[ignore = "needs a live NetworkManager WiFi connection; set SLIPSTREAM_TEST_SSID"]
    fn live_connection_matches_only_the_current_ssid() {
        runtime().block_on(async {
            let ssid = std::env::var("SLIPSTREAM_TEST_SSID").expect("set SLIPSTREAM_TEST_SSID");
            let wifi = slipstream::config::Wifi::default();
            let found = super::live_connection(&wifi, &ssid)
                .await
                .expect("querying the current connection failed")
                .expect("the SSID we are on should match");
            assert!(!found.iface.is_empty());

            assert!(
                super::live_connection(&wifi, "slipstream-definitely-not-connected")
                    .await
                    .expect("querying an unrelated SSID failed")
                    .is_none()
            );
        });
    }

    /// Live: creates an unsaved profile, reads it back, deletes it. Never activated.
    #[test]
    #[ignore = "needs a live NetworkManager"]
    fn accessory_profile_is_accepted_by_networkmanager() {
        runtime().block_on(async {
            let nm = super::get_network_manager().await;
            let settings = nm_automata::SettingsProxy::new(nm.inner().connection())
                .await
                .expect("no settings interface");
            let profile = super::accessory_profile(
                "slipstream-profile-check",
                "hunter2hunter2",
                AssignedMacAddress::Permanent,
                false,
                Some("AA:BB:CC:DD:EE:FF"),
                "wlan0",
            );

            let stored = settings
                .add_connection_unsaved(&profile)
                .await
                .expect("NetworkManager rejected the accessory profile");
            let read_back = stored.get_settings().await.expect("couldn't read it back");
            stored.delete().await.expect("couldn't delete it");

            let connection = read_back
                .connection
                .as_ref()
                .expect("no connection setting");
            assert_eq!(connection.id.as_deref(), Some("slipstream-profile-check"));
            assert_eq!(
                connection.uuid.clone(),
                Some(
                    super::accessory_uuid("slipstream-profile-check", Some("AA:BB:CC:DD:EE:FF"))
                        .to_string()
                )
            );
            assert_eq!(super::accessory_tag(&read_back), Some("AA:BB:CC:DD:EE:FF"));

            let wireless = read_back.wireless.expect("no wireless setting");
            assert_eq!(wireless.ssid, Some(Ssid::from("slipstream-profile-check")));
            assert_eq!(
                wireless.assigned_mac_address,
                Some(AssignedMacAddress::Permanent)
            );
            assert_eq!(wireless.band, Some(WirelessBand::A));
            assert_eq!(wireless.mode, Some(WirelessMode::Infrastructure));
            assert_eq!(wireless.hidden, Some(true));
            // Secrets aren't returned.
            let security = read_back.wireless_security.expect("no security setting");
            assert_eq!(security.key_mgmt, Some(WirelessSecurityKeyMgmt::WpaPsk));
            assert_eq!(
                read_back.ipv4.and_then(|ipv4| ipv4.method),
                Some(Ipv4Method::Auto)
            );
            // Makes `IP6_READY` mean a settled link-local.
            assert_eq!(
                read_back.ipv6.and_then(|ipv6| ipv6.method),
                Some(Ipv6Method::LinkLocal)
            );
        });
    }

    #[test]
    fn accessory_profile_sets_disable_he() {
        let profile = super::accessory_profile(
            "slipstream-profile-check",
            "hunter2hunter2",
            AssignedMacAddress::Permanent,
            true,
            None,
            "wlan0",
        );
        assert_eq!(
            profile.wireless.expect("no wireless setting").disable_he,
            Some(true)
        );

        let profile = super::accessory_profile(
            "slipstream-profile-check",
            "hunter2hunter2",
            AssignedMacAddress::Permanent,
            false,
            None,
            "wlan0",
        );
        assert_eq!(
            profile.wireless.expect("no wireless setting").disable_he,
            Some(false)
        );
    }

    #[test]
    fn the_accessory_profile_is_pinned_and_never_the_default_route() {
        let profile = super::accessory_profile(
            "bench-1234",
            "hunter2hunter2",
            AssignedMacAddress::Permanent,
            false,
            Some("AA:BB:CC:DD:EE:FF"),
            "wlp2s0",
        );
        assert_eq!(
            profile
                .connection
                .as_ref()
                .expect("no connection setting")
                .interface_name
                .as_deref(),
            Some("wlp2s0")
        );
        assert_eq!(
            profile.ipv4.expect("no ipv4 setting").never_default,
            Some(true)
        );
        assert_eq!(
            profile.ipv6.expect("no ipv6 setting").never_default,
            Some(true)
        );
    }

    fn profile(ssid: &str, mac: Option<&str>) -> nm_automata::ConnectionProfile {
        super::accessory_profile(
            ssid,
            "hunter2hunter2",
            AssignedMacAddress::Address(announced()),
            false,
            mac,
            "wlan0",
        )
    }

    fn announced() -> nm_automata::MacAddress {
        nm_automata::MacAddress::new([0xFE, 0x01, 0x02, 0x03, 0x04, 0x05])
    }

    #[test]
    fn the_uuid_follows_the_accessory_not_the_ssid() {
        let first = profile("bench-1234", Some("AA:BB:CC:DD:EE:FF"));
        let renamed = profile("bench-5678", Some("aa:bb:cc:dd:ee:ff"));
        let other = profile("bench-1234", Some("11:22:33:44:55:66"));

        assert_eq!(super::profile_uuid(&first), super::profile_uuid(&renamed));
        assert_ne!(super::profile_uuid(&first), super::profile_uuid(&other));
        assert_eq!(super::accessory_tag(&first), Some("AA:BB:CC:DD:EE:FF"));
    }

    #[test]
    fn an_unknown_accessory_falls_back_to_the_ssid() {
        assert_eq!(
            super::profile_uuid(&profile("bench-1234", None)),
            super::profile_uuid(&profile("bench-1234", None))
        );
        assert_ne!(
            super::profile_uuid(&profile("bench-1234", None)),
            super::profile_uuid(&profile("bench-5678", None))
        );
        assert_eq!(super::accessory_tag(&profile("bench-1234", None)), None);
    }

    #[test]
    fn the_accessorys_own_profile_is_never_collected() {
        // Same UUID under an older SSID: rewritten, not deleted.
        let want = profile("bench-5678", Some("AA:BB:CC:DD:EE:FF"));
        assert!(!super::superseded_by(
            &profile("bench-1234", Some("AA:BB:CC:DD:EE:FF")),
            &want
        ));
    }

    #[test]
    fn other_accessories_are_left_alone_unless_they_hold_the_ssid() {
        let want = profile("bench-5678", Some("AA:BB:CC:DD:EE:FF"));
        assert!(!super::superseded_by(
            &profile("other-device", Some("11:22:33:44:55:66")),
            &want
        ));
        assert!(super::superseded_by(
            &profile("bench-5678", Some("11:22:33:44:55:66")),
            &want
        ));
    }

    #[test]
    fn a_rekeyed_profile_for_the_same_accessory_is_superseded() {
        let want = profile("bench-5678", Some("AA:BB:CC:DD:EE:FF"));
        let mut rekeyed = profile("bench-1234", Some("AA:BB:CC:DD:EE:FF"));
        rekeyed
            .connection
            .as_mut()
            .expect("no connection setting")
            .uuid = Some("2815492f-7e56-435e-b2e9-246bd7cdc664".to_owned());
        assert!(super::superseded_by(&rekeyed, &want));
    }

    #[test]
    fn untagged_profiles_pinned_to_our_address_are_superseded() {
        let want = profile("bench-5678", Some("AA:BB:CC:DD:EE:FF"));
        assert!(super::superseded_by(&profile("bench-1234", None), &want));

        let someone_elses = super::accessory_profile(
            "home wifi",
            "hunter2hunter2",
            AssignedMacAddress::Permanent,
            false,
            None,
            "wlan0",
        );
        assert!(!super::superseded_by(&someone_elses, &want));
    }

    #[test]
    fn non_wireless_profiles_are_never_superseded() {
        let wired = nm_automata::ConnectionProfile::new("wired");
        let want = profile("bench-5678", Some("AA:BB:CC:DD:EE:FF"));
        assert!(!super::superseded_by(&wired, &want));
    }
}
