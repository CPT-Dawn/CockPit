//! The Host's TOML config, read from `~/.config/cockpit/host.toml` unless `--config` names another file.

use std::path::{Path, PathBuf};

use serde::Deserialize;

use crate::alerts::Thresholds;
use crate::gpu::GpuSource;

/// The port the app listens on, on the tablet's loopback. The Host dials it through adb.
pub const TABLET_PORT: u16 = 47800;

#[derive(Debug, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Config {
    /// The tablet's adb serial. Only this device is ever watched or sent commands.
    pub serial: String,
    /// No longer used: the Host dials the app and listens on no port. An older config still
    /// names it, so it is read and ignored, with a note.
    #[serde(default)]
    port: Option<u16>,
    /// The directory that holds `proc/` and `sys/`; `/` on a real PC.
    #[serde(default = "default_root")]
    pub root: PathBuf,
    /// NVIDIA's management library, when the system's own (`libnvidia-ml.so`) is not wanted.
    #[serde(default)]
    pub nvml_library: Option<PathBuf>,
    /// For tests: read GPU readings from this JSON file instead of NVML.
    #[serde(default)]
    pub fake_gpu: Option<PathBuf>,
    /// How long one `factory cockpit --json` may take before the Host ends it and marks the feed stale.
    #[serde(default = "default_feed_timeout")]
    pub feed_timeout_seconds: u64,
    /// How often the Host measures and sends a Snapshot while the PC is in use, in milliseconds.
    #[serde(default = "default_cadence_ms")]
    pub cadence_ms: u64,
    /// How many minutes without input make the PC idle, which puts the CockPit in Standby.
    #[serde(default = "default_idle_minutes")]
    pub idle_minutes: u64,
    /// When the Host calls out a reading; see `Thresholds` for the defaults.
    #[serde(default)]
    pub alerts: Thresholds,
}

fn default_cadence_ms() -> u64 {
    2000
}

/// The cadence's bounds: no faster than ten Snapshots a second, no slower than one a minute.
const CADENCE_MS: std::ops::RangeInclusive<u64> = 100..=60_000;

fn default_idle_minutes() -> u64 {
    5
}

/// The longest idle threshold Wayland can take: its timeout is a 32-bit count of milliseconds.
const MAX_IDLE_MINUTES: u64 = u32::MAX as u64 / 60_000;

fn default_feed_timeout() -> u64 {
    30
}

fn default_root() -> PathBuf {
    PathBuf::from("/")
}

impl Config {
    pub fn load(path: &Path) -> Result<Config, String> {
        let text = std::fs::read_to_string(path)
            .map_err(|e| format!("cannot read {}: {e}", path.display()))?;
        // Not the error's own Display: it quotes the offending line, which may hold the serial.
        let config: Config = toml::from_str(&text).map_err(|e| {
            let line = e
                .span()
                .map(|span| format!(" on line {}", text[..span.start].matches('\n').count() + 1))
                .unwrap_or_default();
            format!("{}{line}: {}", path.display(), e.message())
        })?;
        if config.port.is_some() {
            eprintln!(
                "cockpit-host: {}: port is no longer used: the Host dials the tablet and listens on no port",
                path.display()
            );
        }
        if config.serial.trim().is_empty() {
            return Err(format!("{}: serial is empty", path.display()));
        }
        if !(1..=MAX_IDLE_MINUTES).contains(&config.idle_minutes) {
            return Err(format!(
                "{}: idle_minutes must be from 1 to {MAX_IDLE_MINUTES}",
                path.display()
            ));
        }
        if !CADENCE_MS.contains(&config.cadence_ms) {
            return Err(format!(
                "{}: cadence_ms must be from {} to {}",
                path.display(),
                CADENCE_MS.start(),
                CADENCE_MS.end()
            ));
        }
        config
            .alerts
            .check()
            .map_err(|e| format!("{}: [alerts] {e}", path.display()))?;
        Ok(config)
    }

    pub fn idle_after(&self) -> std::time::Duration {
        std::time::Duration::from_secs(self.idle_minutes * 60)
    }

    pub fn cadence(&self) -> std::time::Duration {
        std::time::Duration::from_millis(self.cadence_ms)
    }

    pub fn gpu(&self) -> GpuSource {
        match &self.fake_gpu {
            Some(path) => GpuSource::Fake(path.clone()),
            None => GpuSource::Nvml(self.nvml_library.clone()),
        }
    }

    /// `$XDG_CONFIG_HOME/cockpit/host.toml`, falling back to `$HOME/.config/cockpit/host.toml`.
    pub fn default_path() -> Result<PathBuf, String> {
        let base = match std::env::var_os("XDG_CONFIG_HOME").filter(|v| !v.is_empty()) {
            Some(dir) => PathBuf::from(dir),
            None => {
                let home = std::env::var_os("HOME")
                    .filter(|v| !v.is_empty())
                    .ok_or("neither XDG_CONFIG_HOME nor HOME is set")?;
                PathBuf::from(home).join(".config")
            }
        };
        Ok(base.join("cockpit").join("host.toml"))
    }
}
