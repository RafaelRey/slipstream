//! TOML config, overridden by `SLIPSTREAM.*` env vars and CLI flags.
use std::path::{Path, PathBuf};

use eyre::{Result, eyre};
use serde::Deserialize;

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct Config {
    pub source: Source,
    pub graphics: Graphics,
    pub display: Display,
    pub app: App,
    pub bluetooth: Bluetooth,
    pub hfp: Hfp,
    pub wifi: Wifi,
    pub portal: Portal,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(default)]
pub struct Portal {
    /// Also the setup AP. Anyone who reaches the portal can change the head unit and network.
    pub enabled: bool,
}

impl Default for Portal {
    fn default() -> Self {
        Self { enabled: true }
    }
}

/// Interface names or MACs; unset lets the backend choose.
#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct Wifi {
    pub carplay: String,
    /// Also hosts the setup AP.
    pub uplink: String,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum WifiRole {
    Carplay,
    Uplink,
}

impl Wifi {
    pub fn selector(&self, role: WifiRole) -> Option<&str> {
        let s = match role {
            WifiRole::Carplay => self.carplay.trim(),
            WifiRole::Uplink => self.uplink.trim(),
        };
        (!s.is_empty()).then_some(s)
    }
}

/// Answers to the unit's AT identity probe; defaults are an iPhone's.
#[derive(Debug, Clone, Deserialize)]
#[serde(default)]
pub struct Hfp {
    pub manufacturer: String,
    pub model: String,
    /// Display only; omitted when unset.
    pub number: Option<String>,
    pub operator: Option<String>,
}

impl Default for Hfp {
    fn default() -> Self {
        Self {
            manufacturer: String::from("Apple Inc."),
            model: String::from("iPhone16,1"),
            number: None,
            operator: None,
        }
    }
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct Bluetooth {
    pub device: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Target {
    /// Strongest unit in range.
    Auto,
    /// MAC or advertised name.
    Selector(String),
}

impl Target {
    /// `None` when blank.
    pub fn parse(s: &str) -> Option<Self> {
        let s = s.trim();
        if s.is_empty() {
            None
        } else if s.eq_ignore_ascii_case("auto") {
            Some(Self::Auto)
        } else {
            Some(Self::Selector(s.to_owned()))
        }
    }

    pub fn address(&self) -> Option<&str> {
        match self {
            Self::Auto => None,
            Self::Selector(s) => s.contains(':').then_some(s.as_str()),
        }
    }
}

impl std::fmt::Display for Target {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::Auto => f.write_str("auto"),
            Self::Selector(s) => f.write_str(s),
        }
    }
}

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Source {
    /// `[app] command` in our headless compositor.
    #[default]
    App,
    /// The running desktop via xdg-desktop-portal. Ignores `[app]`, `[display]` and the cache.
    Desktop,
}

impl Source {
    fn parse(s: &str) -> Result<Self> {
        match s.trim().to_ascii_lowercase().as_str() {
            "app" => Ok(Self::App),
            "desktop" => Ok(Self::Desktop),
            other => Err(eyre!("invalid source '{other}' (expected app/desktop)")),
        }
    }
}

#[derive(Debug, Clone, Deserialize)]
#[serde(default)]
pub struct Graphics {
    /// Render and encode device: `auto`, a driver name, a render node path, or an index.
    pub drm_device: String,
    pub zerocopy: ZeroCopyMode,
    pub codec: CodecChoice,
    /// kbit/s ceiling. The accessory's WiFi is the bottleneck.
    pub bitrate: u32,
}

pub const DEFAULT_BITRATE_KBPS: u32 = 3000;

impl Default for Graphics {
    fn default() -> Self {
        Self {
            drm_device: "auto".into(),
            zerocopy: ZeroCopyMode::Auto,
            codec: CodecChoice::Auto,
            bitrate: DEFAULT_BITRATE_KBPS,
        }
    }
}

/// A bool or `"auto"` in TOML.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ZeroCopyMode {
    /// Falls back to software.
    Auto,
    Force,
    Off,
}

impl<'de> Deserialize<'de> for ZeroCopyMode {
    fn deserialize<D: serde::Deserializer<'de>>(d: D) -> std::result::Result<Self, D::Error> {
        #[derive(Deserialize)]
        #[serde(untagged)]
        enum Raw {
            Bool(bool),
            Str(String),
        }
        match Raw::deserialize(d)? {
            Raw::Bool(true) => Ok(Self::Force),
            Raw::Bool(false) => Ok(Self::Off),
            Raw::Str(s) => Self::parse(&s).map_err(serde::de::Error::custom),
        }
    }
}

impl ZeroCopyMode {
    fn parse(s: &str) -> Result<Self> {
        match s.trim().to_ascii_lowercase().as_str() {
            "auto" => Ok(Self::Auto),
            "true" | "yes" | "on" | "1" => Ok(Self::Force),
            "false" | "no" | "off" | "0" => Ok(Self::Off),
            other => Err(eyre!(
                "invalid zerocopy value '{other}' (expected auto/true/false)"
            )),
        }
    }
}

/// See `encode::resolve_codec` for `Auto`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum CodecChoice {
    #[default]
    Auto,
    Hevc,
    H264,
}

impl CodecChoice {
    fn parse(s: &str) -> Result<Self> {
        match s.trim().to_ascii_lowercase().as_str() {
            "auto" => Ok(Self::Auto),
            "hevc" | "h265" | "h.265" => Ok(Self::Hevc),
            "h264" | "h.264" | "avc" => Ok(Self::H264),
            other => Err(eyre!(
                "invalid codec value '{other}' (expected auto/hevc/h264)"
            )),
        }
    }
}

impl<'de> Deserialize<'de> for CodecChoice {
    fn deserialize<D: serde::Deserializer<'de>>(d: D) -> std::result::Result<Self, D::Error> {
        Self::parse(&String::deserialize(d)?).map_err(serde::de::Error::custom)
    }
}

#[derive(Debug, Clone, Deserialize)]
#[serde(default)]
pub struct Display {
    /// Until the accessory reports its display. Match it for apps that can't resize.
    pub width: u32,
    pub height: u32,
    pub fps: u32,
}

impl Default for Display {
    fn default() -> Self {
        Self {
            width: 1280,
            height: 720,
            fps: 30,
        }
    }
}

#[derive(Debug, Clone, Deserialize)]
#[serde(default)]
#[derive(Default)]
pub struct App {
    /// Via `sh -c`. Empty streams black.
    pub command: String,
    /// When false, launch waits for the accessory's resolution.
    pub resizable: bool,
    pub service: AppService,
}


/// Started before `[app] command`, stopped after. All via `sh -c`.
#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct AppService {
    /// Gets our `WAYLAND_DISPLAY`. Empty disables the section.
    pub start: String,
    /// Polled until it exits 0.
    pub ready: String,
    /// Tried before signalling.
    pub stop: String,
}

impl AppService {
    pub fn is_enabled(&self) -> bool {
        !self.start.trim().is_empty()
    }
}

/// Flags override env vars, which override the file.
#[derive(Debug, Clone, clap::Parser)]
#[command(about = "Wireless CarPlay bridge - streams a Wayland desktop to an accessory head unit")]
pub struct Cli {
    /// Config file to load (default: ~/.config/slipstream/config.toml, falling back to
    /// /etc/slipstream/config.toml under the systemd service).
    #[arg(short = 'c', long, value_name = "PATH")]
    pub config: Option<PathBuf>,

    /// Override source: app (run [app] command in our compositor) | desktop (existing desktop).
    #[arg(long, value_name = "SOURCE")]
    pub source: Option<String>,

    /// Override [graphics] drm_device: auto | <driver> | <path> | <index>.
    #[arg(long, value_name = "DEVICE")]
    pub drm_device: Option<String>,

    /// Override [graphics] zerocopy: auto | true | false.
    #[arg(long, value_name = "MODE")]
    pub zerocopy: Option<String>,

    /// Override [graphics] bitrate: target video bitrate in kbit/s (default 3000 = 3 Mbit/s).
    #[arg(long, value_name = "KBPS")]
    pub bitrate: Option<u32>,

    /// Override [display] width / height / fps.
    #[arg(long)]
    pub width: Option<u32>,
    #[arg(long)]
    pub height: Option<u32>,
    #[arg(long)]
    pub fps: Option<u32>,

    /// Override [app] command (desktop app to stream).
    #[arg(long, value_name = "CMD")]
    pub command: Option<String>,

    /// Override [app] resizable.
    #[arg(long, action = clap::ArgAction::Set, value_name = "BOOL")]
    pub resizable: Option<bool>,

    /// Override [bluetooth] device: "auto", or the head unit's MAC or advertised name.
    #[arg(long, value_name = "AUTO|MAC|NAME")]
    pub bt_device: Option<String>,
}

impl Config {
    pub fn load(cli: &Cli) -> Result<Config> {
        let path = config_file(cli)?;

        let mut builder = config::Config::builder();
        if let Some(p) = &path {
            builder = builder.add_source(config::File::from(p.clone()));
        }
        if let Some(p) = crate::stored_settings::StoredSettings::path().filter(|p| p.exists()) {
            builder = builder.add_source(config::File::from(p));
        }
        // `SLIPSTREAM.<dotted.path>`: dots for the prefix too, to match config paths.
        builder = builder.add_source(
            config::Environment::with_prefix("SLIPSTREAM")
                .prefix_separator(".")
                .try_parsing(true),
        );
        let mut cfg: Config = builder
            .build()
            .map_err(|e| eyre!("read config: {e}"))?
            .try_deserialize()
            .map_err(|e| eyre!("parse config: {e}"))?;

        apply_cli_overrides(&mut cfg, cli)?;
        Ok(cfg)
    }

    pub fn desktop_command(&self) -> &str {
        self.app.command.trim()
    }

    pub fn bluetooth_device(&self) -> Option<Target> {
        Target::parse(&self.bluetooth.device)
    }
}

/// An explicit `--config` must exist.
fn config_file(cli: &Cli) -> Result<Option<PathBuf>> {
    match &cli.config {
        Some(p) => {
            if !p.exists() {
                return Err(eyre!("config file {} does not exist", p.display()));
            }
            Ok(Some(p.clone()))
        }
        None => Ok(crate::paths::config_file("config.toml")),
    }
}

fn apply_cli_overrides(cfg: &mut Config, cli: &Cli) -> Result<()> {
    if let Some(v) = &cli.source {
        cfg.source = Source::parse(v)?;
    }
    if let Some(v) = &cli.drm_device {
        cfg.graphics.drm_device = v.clone();
    }
    if let Some(v) = &cli.zerocopy {
        cfg.graphics.zerocopy = ZeroCopyMode::parse(v)?;
    }
    if let Some(v) = cli.bitrate {
        cfg.graphics.bitrate = v;
    }
    if let Some(v) = cli.width {
        cfg.display.width = v;
    }
    if let Some(v) = cli.height {
        cfg.display.height = v;
    }
    if let Some(v) = cli.fps {
        cfg.display.fps = v;
    }
    if let Some(v) = &cli.command {
        cfg.app.command = v.clone();
    }
    if let Some(v) = cli.resizable {
        cfg.app.resizable = v;
    }
    if let Some(v) = &cli.bt_device {
        cfg.bluetooth.device = v.clone();
    }
    if cfg.graphics.bitrate == 0 {
        return Err(eyre!("[graphics] bitrate must be greater than 0 (kbit/s)"));
    }
    Ok(())
}

/// The driver of the card with a connected display, where ScreenCast dmabufs live.
pub fn desktop_render_driver() -> Option<String> {
    for entry in std::fs::read_dir("/sys/class/drm").ok()?.flatten() {
        let name = entry.file_name();
        let name = name.to_string_lossy();
        // Connectors look like "card1-eDP-1".
        let Some((card, _connector)) = name.split_once('-') else {
            continue;
        };
        if !card.starts_with("card") {
            continue;
        }
        let connected = std::fs::read_to_string(entry.path().join("status"))
            .map(|s| s.trim() == "connected")
            .unwrap_or(false);
        if !connected {
            continue;
        }
        if let Ok(link) = std::fs::read_link(format!("/sys/class/drm/{card}/device/driver"))
            && let Some(drv) = link.file_name() {
                return Some(drv.to_string_lossy().into_owned());
            }
    }
    None
}

pub fn render_node_driver(node: &str) -> Option<String> {
    let name = Path::new(node).file_name()?.to_string_lossy().into_owned();
    std::fs::read_link(format!("/sys/class/drm/{name}/device/driver"))
        .ok()?
        .file_name()
        .map(|n| n.to_string_lossy().into_owned())
}

pub fn resolve_render_node(selector: &str) -> Result<String> {
    let sel = selector.trim();

    if sel.starts_with('/') {
        return if Path::new(sel).exists() {
            Ok(sel.to_string())
        } else {
            Err(eyre!("configured drm_device '{sel}' does not exist"))
        };
    }

    let nodes = enumerate_render_nodes();
    if nodes.is_empty() {
        return Err(eyre!("no DRM render nodes found under /dev/dri"));
    }

    match sel.to_ascii_lowercase().as_str() {
        "auto" | "" => {
            let pick = pick_auto(&nodes);
            tracing::info!("drm_device=auto -> {} (driver {})", pick.0, pick.1);
            Ok(pick.0.clone())
        }
        other => {
            // 0 is renderD128.
            if let Ok(idx) = other.parse::<u32>() {
                let path = format!("/dev/dri/renderD{}", 128 + idx);
                return if Path::new(&path).exists() {
                    Ok(path)
                } else {
                    Err(eyre!("drm_device index {idx} ({path}) does not exist"))
                };
            }
            nodes
                .iter()
                .find(|(_, drv)| drv.eq_ignore_ascii_case(other))
                .map(|(p, _)| p.clone())
                .ok_or_else(|| {
                    let found = nodes
                        .iter()
                        .map(|(p, d)| format!("{p}={d}"))
                        .collect::<Vec<_>>()
                        .join(", ");
                    eyre!("no DRM render node with driver '{other}' (found: {found})")
                })
        }
    }
}

fn enumerate_render_nodes() -> Vec<(String, String)> {
    let Ok(entries) = std::fs::read_dir("/dev/dri") else {
        return Vec::new();
    };
    let mut paths: Vec<String> = entries
        .flatten()
        .map(|e| e.path())
        .filter(|p| {
            p.file_name()
                .and_then(|n| n.to_str())
                .is_some_and(|n| n.starts_with("renderD"))
        })
        .map(|p| p.to_string_lossy().into_owned())
        .collect();
    paths.sort();
    paths
        .into_iter()
        .map(|p| {
            let name = Path::new(&p)
                .file_name()
                .unwrap()
                .to_string_lossy()
                .into_owned();
            let driver = std::fs::read_link(format!("/sys/class/drm/{name}/device/driver"))
                .ok()
                .and_then(|d| d.file_name().map(|n| n.to_string_lossy().into_owned()))
                .unwrap_or_else(|| "unknown".to_string());
            (p, driver)
        })
        .collect()
}

/// Lower is better; only a tiebreak in [`pick_auto`].
fn driver_rank(driver: &str) -> u8 {
    match driver {
        "nvidia" | "nvidia-drm" => 0,
        "amdgpu" | "radeon" => 1,
        "i915" | "xe" => 2,
        "vgem" | "vkms" => 250,
        _ => 100,
    }
}

fn pick_auto(nodes: &[(String, String)]) -> &(String, String) {
    // Zero-copy capability first: nvidia has no encode path without cuda.
    nodes
        .iter()
        .min_by_key(|(_, drv)| {
            (
                !crate::encode::driver_has_zero_copy_backend(drv),
                driver_rank(drv),
            )
        })
        .unwrap()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn driver_rank_prefers_encode_capable_gpus() {
        assert!(driver_rank("nvidia") < driver_rank("amdgpu"));
        assert!(driver_rank("amdgpu") < driver_rank("i915"));
        assert!(driver_rank("i915") < driver_rank("unknown_driver"));
        assert!(driver_rank("unknown_driver") < driver_rank("vgem"));
    }

    #[test]
    fn zerocopy_mode_parses_strings() {
        assert_eq!(ZeroCopyMode::parse("auto").unwrap(), ZeroCopyMode::Auto);
        assert_eq!(ZeroCopyMode::parse("TRUE").unwrap(), ZeroCopyMode::Force);
        assert_eq!(ZeroCopyMode::parse("off").unwrap(), ZeroCopyMode::Off);
        assert!(ZeroCopyMode::parse("nonsense").is_err());
    }

    fn parse_toml(s: &str) -> Config {
        config::Config::builder()
            .add_source(config::File::from_str(s, config::FileFormat::Toml))
            .build()
            .unwrap()
            .try_deserialize()
            .unwrap()
    }

    #[test]
    fn parses_full_config() {
        let cfg = parse_toml(
            r#"
            [graphics]
            drm_device = "nvidia"
            zerocopy = true
            [display]
            width = 800
            height = 480
            fps = 60
            [app]
            command = "foo"
            resizable = true
            "#,
        );
        assert_eq!(cfg.graphics.drm_device, "nvidia");
        assert_eq!(cfg.graphics.zerocopy, ZeroCopyMode::Force);
        assert_eq!(
            (cfg.display.width, cfg.display.height, cfg.display.fps),
            (800, 480, 60)
        );
        assert_eq!(cfg.desktop_command(), "foo");
        assert!(cfg.app.resizable);
    }

    #[test]
    fn app_service_parses_and_defaults_to_disabled() {
        assert!(
            !parse_toml("[app]\ncommand = \"foo\"\n")
                .app
                .service
                .is_enabled()
        );
        let cfg = parse_toml("[app.service]\nstart = \"waydroid session start\"\n");
        assert!(cfg.app.service.is_enabled());
        assert_eq!(cfg.app.service.start, "waydroid session start");
        assert_eq!(cfg.app.service.ready, "");
        assert_eq!(cfg.app.service.stop, "");

        let cfg = parse_toml(
            r#"
            [app]
            command = "waydroid show-full-ui"
            [app.service]
            start = "waydroid session start"
            ready = "waydroid status | grep -q RUNNING"
            stop = "waydroid session stop"
            "#,
        );
        assert_eq!(cfg.desktop_command(), "waydroid show-full-ui");
        assert_eq!(cfg.app.service.stop, "waydroid session stop");
    }

    #[test]
    fn zerocopy_accepts_bool_or_string_and_fills_defaults() {
        let cfg = parse_toml("[graphics]\nzerocopy = \"auto\"\n");
        assert_eq!(cfg.graphics.zerocopy, ZeroCopyMode::Auto);
        assert_eq!(cfg.graphics.drm_device, "auto");
        assert_eq!(cfg.display.width, 1280);
        assert!(!cfg.app.resizable);
    }

    #[test]
    fn source_parses_and_defaults_app() {
        assert_eq!(Source::default(), Source::App);
        assert_eq!(Source::parse("app").unwrap(), Source::App);
        assert_eq!(Source::parse("desktop").unwrap(), Source::Desktop);
        assert!(Source::parse("internal").is_err());
        assert!(Source::parse("nonsense").is_err());
        assert_eq!(parse_toml("source = \"desktop\"\n").source, Source::Desktop);
        assert_eq!(parse_toml("source = \"app\"\n").source, Source::App);
        assert_eq!(parse_toml("").source, Source::App);
    }

    #[test]
    fn env_vars_are_dot_separated() {
        let mut env = std::collections::HashMap::new();
        env.insert("SLIPSTREAM.SOURCE".to_string(), "desktop".to_string());
        env.insert("SLIPSTREAM.GRAPHICS.ZEROCOPY".to_string(), "false".to_string());
        env.insert("SLIPSTREAM.APP.COMMAND".to_string(), "foo".to_string());
        env.insert("SLIPSTREAM.DISPLAY.WIDTH".to_string(), "800".to_string());
        env.insert("SLIPSTREAM.GRAPHICS.BITRATE".to_string(), "6000".to_string());
        env.insert(
            "SLIPSTREAM.BLUETOOTH.DEVICE".to_string(),
            "MYCAR-1234".to_string(),
        );
        let cfg: Config = config::Config::builder()
            .add_source(
                config::Environment::with_prefix("SLIPSTREAM")
                    .prefix_separator(".")
                    .try_parsing(true)
                    .source(Some(env)),
            )
            .build()
            .unwrap()
            .try_deserialize()
            .unwrap();
        assert_eq!(cfg.source, Source::Desktop);
        assert_eq!(cfg.graphics.zerocopy, ZeroCopyMode::Off);
        assert_eq!(cfg.desktop_command(), "foo");
        assert_eq!(cfg.display.width, 800);
        assert_eq!(cfg.graphics.bitrate, 6000);
        assert_eq!(
            cfg.bluetooth_device(),
            Some(Target::Selector("MYCAR-1234".into()))
        );
    }

    #[test]
    fn bt_device_flag_overrides_and_blank_is_none() {
        use clap::Parser;
        let cli = Cli::parse_from(["slipstream", "--bt-device", "AA:BB:CC:DD:EE:FF"]);
        let cfg = Config::load(&cli).unwrap();
        assert_eq!(
            cfg.bluetooth_device(),
            Some(Target::Selector("AA:BB:CC:DD:EE:FF".into()))
        );

        let blank = Config {
            bluetooth: Bluetooth {
                device: "   ".into(),
            },
            ..Config::default()
        };
        assert_eq!(blank.bluetooth_device(), None);
        assert_eq!(Config::default().bluetooth_device(), None);
    }

    #[test]
    fn target_parses_auto_and_selectors() {
        assert_eq!(Target::parse("auto"), Some(Target::Auto));
        assert_eq!(Target::parse("  AUTO  "), Some(Target::Auto));
        assert_eq!(Target::parse(""), None);
        assert_eq!(Target::parse("   "), None);
        assert_eq!(
            Target::parse("MYCAR-1234"),
            Some(Target::Selector("MYCAR-1234".into()))
        );
        assert_eq!(
            Target::parse("AA:BB:CC:DD:EE:FF").unwrap().address(),
            Some("AA:BB:CC:DD:EE:FF")
        );
        assert_eq!(Target::parse("MYCAR-1234").unwrap().address(), None);
        assert_eq!(Target::Auto.address(), None);
        assert_eq!(Target::Auto.to_string(), "auto");
    }

    #[test]
    fn auto_is_a_target_not_a_unit_name() {
        assert_eq!(
            parse_toml("[bluetooth]\ndevice = \"auto\"\n").bluetooth_device(),
            Some(Target::Auto)
        );
        use clap::Parser;
        let cli = Cli::parse_from(["slipstream", "--bt-device", "auto"]);
        assert_eq!(
            Config::load(&cli).unwrap().bluetooth_device(),
            Some(Target::Auto)
        );
    }

    #[test]
    fn wifi_roles_default_to_unset() {
        let cfg = parse_toml("");
        assert_eq!(cfg.wifi.selector(WifiRole::Carplay), None);
        assert_eq!(cfg.wifi.selector(WifiRole::Uplink), None);

        let cfg = parse_toml("[wifi]\ncarplay = \"wlan0\"\nuplink = \"  \"\n");
        assert_eq!(cfg.wifi.selector(WifiRole::Carplay), Some("wlan0"));
        assert_eq!(cfg.wifi.selector(WifiRole::Uplink), None);

        let cfg = parse_toml("[wifi]\nuplink = \"AA:BB:CC:DD:EE:FF\"\n");
        assert_eq!(
            cfg.wifi.selector(WifiRole::Uplink),
            Some("AA:BB:CC:DD:EE:FF")
        );
    }

    #[test]
    fn bitrate_defaults_and_overrides() {
        use clap::Parser;
        assert_eq!(Config::default().graphics.bitrate, 3000);
        assert_eq!(parse_toml("").graphics.bitrate, 3000);
        assert_eq!(
            parse_toml("[graphics]\nbitrate = 8000\n").graphics.bitrate,
            8000
        );
        let cli = Cli::parse_from(["slipstream", "--bitrate", "6000"]);
        assert_eq!(Config::load(&cli).unwrap().graphics.bitrate, 6000);
        assert!(Config::load(&Cli::parse_from(["slipstream", "--bitrate", "0"])).is_err());
    }

    #[test]
    fn cli_flags_override_everything() {
        use clap::Parser;
        let cli = Cli::parse_from([
            "slipstream",
            "--drm-device",
            "i915",
            "--zerocopy",
            "false",
            "--width",
            "640",
            "--resizable",
            "true",
        ]);
        let cfg = Config::load(&cli).unwrap();
        assert_eq!(cfg.graphics.drm_device, "i915");
        assert_eq!(cfg.graphics.zerocopy, ZeroCopyMode::Off);
        assert_eq!(cfg.display.width, 640);
        assert!(cfg.app.resizable);
    }

    /// Skipped without a render node.
    #[test]
    fn auto_prefers_a_gpu_this_build_can_encode_on() {
        let nodes = enumerate_render_nodes();
        if nodes.is_empty() {
            return;
        }
        let picked = resolve_render_node("auto").unwrap();
        let picked_driver = render_node_driver(&picked).unwrap_or_default();
        if nodes
            .iter()
            .any(|(_, d)| crate::encode::driver_has_zero_copy_backend(d))
        {
            assert!(
                crate::encode::driver_has_zero_copy_backend(&picked_driver),
                "auto chose {picked} (driver {picked_driver}), which has no zero-copy backend, \
                 while another node does"
            );
        }
    }
}
