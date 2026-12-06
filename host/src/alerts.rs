//! Alerts: the readings the CockPit calls out, judged against the thresholds in the config,
//! and every critical item of the bar feed.

use std::collections::HashMap;

use serde::{Deserialize, Serialize};
use serde_json::Value;
use serde_json::value::RawValue;

use crate::measure::System;

const GIB: f64 = (1u64 << 30) as f64;

/// How far a temperature must fall below a threshold before its alert eases, as the panel's
/// own tones do: a reading that hovers at the line never flickers.
const TEMPERATURE_BAND: f64 = 2.0;
/// The same for a disk's fill, in percentage points.
const DISK_BAND: f64 = 2.0;
/// The same for available memory: it must climb this far above the threshold to clear.
const RAM_BAND: f64 = 0.25 * GIB;

/// The config's `[alerts]` table; each one left out keeps its default.
#[derive(Debug, Deserialize)]
#[serde(deny_unknown_fields, default)]
pub struct Thresholds {
    pub cpu_warn_celsius: f64,
    pub cpu_critical_celsius: f64,
    pub gpu_warn_celsius: f64,
    pub gpu_critical_celsius: f64,
    /// RAM warns when less than this many GB (2^30 bytes) are available.
    pub ram_available_below_gb: f64,
    /// A disk warns when more than this share of it is full, as df counts it.
    pub disk_full_above_percent: f64,
}

impl Default for Thresholds {
    fn default() -> Thresholds {
        Thresholds {
            cpu_warn_celsius: 90.0,
            cpu_critical_celsius: 95.0,
            gpu_warn_celsius: 80.0,
            gpu_critical_celsius: 90.0,
            ram_available_below_gb: 2.0,
            disk_full_above_percent: 90.0,
        }
    }
}

impl Thresholds {
    /// Why these thresholds cannot work, naming the setting at fault.
    pub fn check(&self) -> Result<(), String> {
        for (warn, critical, name) in [
            (self.cpu_warn_celsius, self.cpu_critical_celsius, "cpu"),
            (self.gpu_warn_celsius, self.gpu_critical_celsius, "gpu"),
        ] {
            if !warn.is_finite() || !critical.is_finite() {
                return Err(format!(
                    "{name}_warn_celsius and {name}_critical_celsius must be numbers"
                ));
            }
            if warn > critical {
                return Err(format!(
                    "{name}_warn_celsius ({warn}) is above {name}_critical_celsius ({critical})"
                ));
            }
        }
        if !(self.ram_available_below_gb >= 0.0 && self.ram_available_below_gb.is_finite()) {
            return Err("ram_available_below_gb must be 0 or more".into());
        }
        if !(0.0..=100.0).contains(&self.disk_full_above_percent) {
            return Err("disk_full_above_percent must be from 0 to 100".into());
        }
        Ok(())
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize)]
#[serde(rename_all = "lowercase")]
pub enum Tone {
    Warn,
    Critical,
}

/// One alert as the Snapshot carries it. `source` names what raised it, and stays the same
/// while the alert lasts.
#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct Alert {
    pub source: String,
    pub tone: Tone,
    pub text: String,
}

/// Judges each sample against the thresholds, minding what it called out last time.
pub struct Judge {
    thresholds: Thresholds,
    /// The alerts of the last sample as (source, tone), in the order they arose.
    active: Vec<(String, Tone)>,
}

impl Judge {
    pub fn new(thresholds: Thresholds) -> Judge {
        Judge {
            thresholds,
            active: Vec::new(),
        }
    }

    /// The alerts for this sample: critical first, and within a tone in the order they arose,
    /// so the app's pills never reshuffle.
    pub fn judge(&mut self, system: &System, feed: Option<&RawValue>) -> Vec<Alert> {
        let t = &self.thresholds;
        let mut now = Vec::new();
        let cpu = system.cpu.as_ref().and_then(|cpu| cpu.temperature_celsius);
        if let Some(celsius) = cpu {
            let was = self.was("cpu");
            if let Some(tone) = heat(was, celsius, t.cpu_warn_celsius, t.cpu_critical_celsius) {
                now.push(alert("cpu", tone, format!("CPU {:.0} °C", celsius.round())));
            }
        }
        let gpu = system.gpu.as_ref().and_then(|gpu| gpu.temperature_celsius);
        if let Some(celsius) = gpu {
            let was = self.was("gpu");
            if let Some(tone) = heat(was, celsius, t.gpu_warn_celsius, t.gpu_critical_celsius) {
                now.push(alert("gpu", tone, format!("GPU {:.0} °C", celsius.round())));
            }
        }
        if let Some(ram) = &system.ram {
            let available = ram.available_bytes as f64;
            let below = t.ram_available_below_gb * GIB;
            let band = if self.was("ram").is_some() {
                RAM_BAND
            } else {
                0.0
            };
            if available < below + band {
                let gb = available / GIB;
                now.push(alert("ram", Tone::Warn, format!("RAM {gb:.1} GB free")));
            }
        }
        for disk in system.disks.iter().flatten() {
            let room = disk.used_bytes + disk.available_bytes;
            if room == 0 {
                continue;
            }
            let percent = 100.0 * disk.used_bytes as f64 / room as f64;
            let source = format!("disk:{}", disk.mount_point);
            let band = if self.was(&source).is_some() {
                DISK_BAND
            } else {
                0.0
            };
            if percent > t.disk_full_above_percent - band {
                let text = format!("Disk {} {percent:.0} % full", disk.mount_point);
                now.push(Alert {
                    source,
                    tone: Tone::Warn,
                    text,
                });
            }
        }
        if let Some(feed) = feed {
            now.extend(feed_alerts(feed));
        }
        distinct(&mut now);

        // Keep the order they arose in: the ones still here, then the new ones.
        self.active
            .retain(|(source, _)| now.iter().any(|a| &a.source == source));
        for a in &now {
            match self
                .active
                .iter_mut()
                .find(|(source, _)| *source == a.source)
            {
                Some(entry) => entry.1 = a.tone,
                None => self.active.push((a.source.clone(), a.tone)),
            }
        }
        let rank = |a: &Alert| {
            let arose = self
                .active
                .iter()
                .position(|(source, _)| *source == a.source);
            (a.tone != Tone::Critical, arose)
        };
        now.sort_by_key(rank);
        now
    }

    fn was(&self, source: &str) -> Option<Tone> {
        self.active
            .iter()
            .find(|(s, _)| s == source)
            .map(|(_, tone)| *tone)
    }
}

/// What alerts an alert set carries for the app's Standby: its sources and tones, not its
/// texts, so a temperature that moves within its alert is no news.
pub fn called(alerts: &[Alert]) -> Vec<(String, Tone)> {
    alerts.iter().map(|a| (a.source.clone(), a.tone)).collect()
}

fn alert(source: &str, tone: Tone, text: String) -> Alert {
    Alert {
        source: source.into(),
        tone,
        text,
    }
}

/// A temperature's tone: warning from `warn`, critical from `critical`, each easing only
/// once the reading falls TEMPERATURE_BAND below its threshold.
fn heat(was: Option<Tone>, celsius: f64, warn: f64, critical: f64) -> Option<Tone> {
    if celsius >= critical || (was == Some(Tone::Critical) && celsius > critical - TEMPERATURE_BAND)
    {
        Some(Tone::Critical)
    } else if celsius >= warn || (was.is_some() && celsius > warn - TEMPERATURE_BAND) {
        Some(Tone::Warn)
    } else {
        None
    }
}

/// Every glance and row of the bar feed with the critical tone, in the feed's order.
fn feed_alerts(feed: &RawValue) -> Vec<Alert> {
    let Ok(feed) = serde_json::from_str::<Value>(feed.get()) else {
        return Vec::new();
    };
    let critical = |item: &Value| item["tone"] == "critical";
    let text = |item: &Value, key: &str| item[key].as_str().unwrap_or_default().to_string();
    let mut alerts = Vec::new();
    for glance in feed["glance"].as_array().into_iter().flatten() {
        if critical(glance) {
            let id = text(glance, "id");
            alerts.push(alert(
                &format!("feed:glance:{id}"),
                Tone::Critical,
                join(&[&id, &text(glance, "text")]),
            ));
        }
    }
    for section in feed["sections"].as_array().into_iter().flatten() {
        let (id, title) = (text(section, "id"), text(section, "title"));
        for row in section["rows"].as_array().into_iter().flatten() {
            if critical(row) {
                let label = text(row, "label");
                alerts.push(alert(
                    &format!("feed:{id}:{label}"),
                    Tone::Critical,
                    join(&[&title, &label, &text(row, "text")]),
                ));
            }
        }
    }
    alerts
}

/// Makes each source unique, as the app keys pills by it: the second of a source (two feed rows
/// of one label, say) becomes `<source>#2`, the third `#3`, in order.
fn distinct(alerts: &mut [Alert]) {
    let mut seen: HashMap<String, usize> = HashMap::new();
    for a in alerts.iter_mut() {
        let count = seen.entry(a.source.clone()).or_default();
        *count += 1;
        if *count > 1 {
            a.source = format!("{}#{count}", a.source);
        }
    }
}

/// The non-empty parts, a space between each.
fn join(parts: &[&str]) -> String {
    parts
        .iter()
        .filter(|p| !p.is_empty())
        .copied()
        .collect::<Vec<_>>()
        .join(" ")
}
