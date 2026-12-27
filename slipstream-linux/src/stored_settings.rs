//! The portal's settings, layered over `config.toml` so saving never rewrites the hand-edited file.

use std::path::PathBuf;

use eyre::{Result, eyre};
use serde::{Deserialize, Serialize};

pub const FILE: &str = "settings.toml";

/// Absent sections defer to `config.toml`; empty strings would override it.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct StoredSettings {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub bluetooth: Option<StoredBluetooth>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub portal: Option<StoredPortal>,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct StoredBluetooth {
    /// As `[bluetooth] device`.
    pub device: String,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct StoredPortal {
    pub ap_passphrase: String,
}

/// The portal blocks everything else until it's changed.
pub const DEFAULT_AP_PASSPHRASE: &str = "slipstream1";

impl StoredSettings {
    pub fn path() -> Option<PathBuf> {
        crate::paths::state_file(FILE).ok()
    }

    /// Empty if missing or unreadable.
    pub fn load() -> Self {
        let Some(path) = Self::path() else {
            return Self::default();
        };
        match std::fs::read_to_string(&path) {
            Ok(text) => toml::from_str(&text).unwrap_or_else(|e| {
                tracing::warn!(path = %path.display(), "Ignoring unparseable settings: {e}");
                Self::default()
            }),
            Err(_) => Self::default(),
        }
    }

    pub fn save(&self) -> Result<()> {
        let path = Self::path().ok_or_else(|| eyre!("no state directory to save settings in"))?;
        if let Some(parent) = path.parent() {
            std::fs::create_dir_all(parent)?;
        }
        std::fs::write(&path, toml::to_string_pretty(self)?)?;
        tracing::info!(path = %path.display(), "Saved settings");
        Ok(())
    }

    pub fn set_bluetooth_device(device: &str) -> Result<()> {
        let mut settings = Self::load();
        settings.bluetooth = Some(StoredBluetooth {
            device: device.trim().to_owned(),
        });
        settings.save()
    }

    pub fn ap_passphrase(&self) -> &str {
        self.portal
            .as_ref()
            .map(|p| p.ap_passphrase.as_str())
            .filter(|p| !p.is_empty())
            .unwrap_or(DEFAULT_AP_PASSPHRASE)
    }

    pub fn ap_passphrase_is_default(&self) -> bool {
        self.ap_passphrase() == DEFAULT_AP_PASSPHRASE
    }

    pub fn set_ap_passphrase(passphrase: &str) -> Result<()> {
        let passphrase = passphrase.trim();
        if passphrase.len() < 8 || passphrase.len() > 63 {
            return Err(eyre!("a WPA2 password must be 8 to 63 characters"));
        }
        if passphrase == DEFAULT_AP_PASSPHRASE {
            return Err(eyre!("that is the default password - pick a different one"));
        }
        let mut settings = Self::load();
        settings.portal = Some(StoredPortal {
            ap_passphrase: passphrase.to_owned(),
        });
        settings.save()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn an_unset_section_serializes_to_nothing() {
        assert_eq!(toml::to_string(&StoredSettings::default()).unwrap(), "");
    }

    #[test]
    fn round_trips_a_device() {
        let settings = StoredSettings {
            bluetooth: Some(StoredBluetooth {
                device: "auto".into(),
            }),
            portal: None,
        };
        let text = toml::to_string_pretty(&settings).unwrap();
        assert_eq!(toml::from_str::<StoredSettings>(&text).unwrap(), settings);
        assert!(text.contains("[bluetooth]"));
        assert!(text.contains("device = \"auto\""));
    }

    #[test]
    fn an_empty_file_is_all_absent() {
        assert_eq!(
            toml::from_str::<StoredSettings>("").unwrap(),
            StoredSettings::default()
        );
    }

    #[test]
    fn an_unset_passphrase_reads_as_the_shipped_default() {
        let fresh = StoredSettings::default();
        assert_eq!(fresh.ap_passphrase(), DEFAULT_AP_PASSPHRASE);
        assert!(fresh.ap_passphrase_is_default());

        // WPA2 minimum.
        assert!(DEFAULT_AP_PASSPHRASE.len() >= 8);

        let changed = StoredSettings {
            bluetooth: None,
            portal: Some(StoredPortal {
                ap_passphrase: "a better secret".into(),
            }),
        };
        assert_eq!(changed.ap_passphrase(), "a better secret");
        assert!(!changed.ap_passphrase_is_default());
    }

    #[test]
    fn an_empty_stored_passphrase_falls_back_to_the_default() {
        let blank = StoredSettings {
            bluetooth: None,
            portal: Some(StoredPortal {
                ap_passphrase: String::new(),
            }),
        };
        assert_eq!(blank.ap_passphrase(), DEFAULT_AP_PASSPHRASE);
        assert!(blank.ap_passphrase_is_default());
    }
}
