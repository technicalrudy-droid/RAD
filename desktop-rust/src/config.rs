//! Runtime environment configuration and writable per-user preset persistence.
//! Release binaries never read `local.properties` or embed secrets.

use crate::protocol::{SlotBook, hash_uuid};
use std::collections::HashMap;
use std::fs;
use std::path::{Path, PathBuf};

#[derive(Clone, Debug)]
pub struct RadConfig {
    pub mqtt_host: String,
    pub mqtt_port: u16,
    pub mqtt_username: String,
    pub mqtt_password: String,
    pub mqtt_topic_prefix: String,
    pub event_psk: String,
    pub local_uuid_hash: i32,
}

impl RadConfig {
    pub fn is_mqtt_configured(&self) -> bool {
        !self.mqtt_host.trim().is_empty()
            && !self.mqtt_username.trim().is_empty()
            && !self.mqtt_password.trim().is_empty()
    }

    pub fn load() -> Self {
        let local_props = load_debug_local_properties();
        let get_val = |env_key: &str, prop_key: &str, default: &str| -> String {
            if let Ok(v) = std::env::var(env_key) {
                let t = v.trim();
                if !t.is_empty() {
                    return t.to_string();
                }
            }
            if let Some(v) = local_props.get(prop_key) {
                let t = v.trim();
                if !t.is_empty() {
                    return t.to_string();
                }
            }
            default.to_string()
        };

        let uuid = load_or_create_uuid();
        Self {
            mqtt_host: get_val("RAD_MQTT_HOST", "MQTT_HOST", ""),
            mqtt_port: get_val("RAD_MQTT_PORT", "MQTT_PORT", "8883")
                .parse()
                .unwrap_or(8883),
            mqtt_username: get_val("RAD_MQTT_USERNAME", "MQTT_USERNAME", ""),
            mqtt_password: get_val("RAD_MQTT_PASSWORD", "MQTT_PASSWORD", ""),
            mqtt_topic_prefix: get_val("RAD_MQTT_TOPIC_PREFIX", "MQTT_TOPIC_PREFIX", "rad")
                .trim_matches('/')
                .to_string(),
            event_psk: get_val("RAD_EVENT_PSK", "EVENT_PSK", ""),
            local_uuid_hash: hash_uuid(&uuid),
        }
    }
}

/// Optional `../local.properties` fallback enabled strictly in debug builds.
#[cfg(debug_assertions)]
fn load_debug_local_properties() -> HashMap<String, String> {
    let candidates = [Path::new("local.properties"), Path::new("../local.properties")];
    let mut map = HashMap::new();
    for path in candidates {
        if let Ok(contents) = fs::read_to_string(path) {
            for line in contents.lines() {
                let trimmed = line.trim();
                if trimmed.is_empty() || trimmed.starts_with('#') {
                    continue;
                }
                if let Some((k, v)) = trimmed.split_once('=') {
                    map.insert(k.trim().to_string(), v.trim().to_string());
                }
            }
            break;
        }
    }
    map
}

#[cfg(not(debug_assertions))]
fn load_debug_local_properties() -> HashMap<String, String> {
    HashMap::new()
}

pub fn config_dir() -> PathBuf {
    #[cfg(target_os = "windows")]
    {
        if let Some(dir) = dirs::config_dir() {
            return dir.join("RAD");
        }
        return PathBuf::from(".").join("RAD");
    }
    #[cfg(not(target_os = "windows"))]
    {
        if let Some(dir) = dirs::config_dir() {
            return dir.join("rad");
        }
        return PathBuf::from(".").join(".rad");
    }
}

pub fn default_presets_path() -> PathBuf {
    config_dir().join("presets.properties")
}

fn load_or_create_uuid() -> String {
    let uuid_file = config_dir().join("device.uuid");
    if let Ok(existing) = fs::read_to_string(&uuid_file) {
        let t = existing.trim();
        if !t.is_empty() {
            return t.to_string();
        }
    }
    let mut bytes = [0u8; 16];
    let _ = getrandom::fill(&mut bytes);
    let generated = format!(
        "radd-{:02x}{:02x}{:02x}{:02x}{:02x}{:02x}{:02x}{:02x}",
        bytes[0], bytes[1], bytes[2], bytes[3], bytes[4], bytes[5], bytes[6], bytes[7]
    );
    if let Some(parent) = uuid_file.parent() {
        let _ = fs::create_dir_all(parent);
    }
    let _ = fs::write(&uuid_file, &generated);
    generated
}

pub struct PresetsStore {
    pub path: PathBuf,
}

impl PresetsStore {
    pub fn new(path: PathBuf) -> Self {
        Self { path }
    }

    pub fn load(&self) -> SlotBook {
        let text = match fs::read_to_string(&self.path) {
            Ok(t) => t,
            Err(_) => return SlotBook::default_desktop(),
        };
        SlotBook::from_properties(&text)
    }

    pub fn save(&self, book: &SlotBook) -> std::io::Result<()> {
        if let Some(parent) = self.path.parent() {
            fs::create_dir_all(parent)?;
        }
        fs::write(&self.path, book.to_properties())
    }
}
