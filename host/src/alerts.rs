//! Alerts: the readings the CockPit calls out, judged against the thresholds in the config,
//! and every critical item of the bar feed.

use std::collections::HashMap;

use serde::{Deserialize, Serialize};
use serde_json::value::RawValue;

use crate::measure::System;

const GIB: f64 = (1u64 << 30) as f64;

/// How far a temperature must fall below a threshold before its alert eases, as the panel's
/// own tones do: a reading that hovers at the line never flickers.
const TEMPERATURE_BAND: f64 = 2.0;

/// The config's `[alerts]` table; each one left out keeps its default. Each Snapshot carries
/// them, so the app's gauges colour by the same lines as the alerts.
#[derive(Debug, Deserialize, Serialize)]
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
        // RAM and disks clear as soon as they are back within their threshold: the spec draws
        // their lines exactly, and neither swings across it from one second to the next.
        if let Some(ram) = &system.ram {
            let available = ram.available_bytes as f64;
            if available < t.ram_available_below_gb * GIB {
                let gb = available / GIB;
                now.push(alert("ram", Tone::Warn, format!("RAM {gb:.1} GB free")));
            }
        }
        let mut names = Names::default();
        for disk in system.disks.iter().flatten() {
            // Named whether it alerts or not, so a disk's name never hangs on another's fill.
            let source = names.name("disk", &[&disk.mount_point]);
            let room = disk.used_bytes + disk.available_bytes;
            if room == 0 {
                continue;
            }
            let percent = 100.0 * disk.used_bytes as f64 / room as f64;
            if percent > t.disk_full_above_percent {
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

    /// The thresholds it judges with.
    pub fn thresholds(&self) -> &Thresholds {
        &self.thresholds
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

/// The section whose glance and rows never alert, whatever their tone: harness usage is the
/// owner's to watch on its gauges, and a week near its cap would hold an alert up for days.
const QUIET_SECTION: &str = "harnesses";

/// Every glance and row of the bar feed with the critical tone, in the feed's order, but for
/// QUIET_SECTION's: one alert per item. Every critical row alerts on its own; a critical glance alerts only while no row
/// of its section (the one with its id) is critical, since such a row already calls the item
/// out, and a glance cannot say which of its rows it shows.
///
/// The feed is the factory's to shape, and JSON holds values no Rust type does (a number such
/// as 1e400 no f64 holds), so it is walked as raw JSON, one level at a time, and only the
/// strings an alert needs are read: a value that cannot be read costs only what it stands for,
/// never the rest of the feed.
fn feed_alerts(feed: &RawValue) -> Vec<Alert> {
    let feed = Item::read(feed);
    let sections: Vec<_> = feed
        .list("sections")
        .iter()
        .map(|raw| Item::read(raw))
        .collect();
    fn rows<'a>(section: &Item<'a>) -> Vec<Item<'a>> {
        section
            .list("rows")
            .iter()
            .map(|raw| Item::read(raw))
            .collect()
    }
    let shouting: Vec<String> = sections
        .iter()
        .filter(|section| rows(section).iter().any(|row| row.critical()))
        .map(|section| section.text("id"))
        .collect();
    let mut names = Names::default();
    let mut alerts = Vec::new();
    for glance in feed.list("glance").iter().map(|raw| Item::read(raw)) {
        let id = glance.text("id");
        if id == QUIET_SECTION {
            continue;
        }
        // Every glance takes its name, critical or not, so the names stay put as tones change.
        let source = names.name("glance", &[&id]);
        if glance.critical() && !shouting.contains(&id) {
            let shown = join(&[&id, &glance.text("text")]);
            alerts.push(alert(&source, Tone::Critical, shown));
        }
    }
    for section in &sections {
        let (id, title) = (section.text("id"), section.text("title"));
        if id == QUIET_SECTION {
            continue;
        }
        for row in rows(section) {
            let label = row.text("label");
            let source = names.name("feed", &[&id, &label]);
            if row.critical() {
                let shown = join(&[&title, &label, &row.text("text")]);
                alerts.push(alert(&source, Tone::Critical, shown));
            }
        }
    }
    alerts
}

/// One JSON object of the feed, its members left unread; anything else reads as an empty one.
struct Item<'a> {
    members: HashMap<String, &'a RawValue>,
}

impl<'a> Item<'a> {
    fn read(raw: &'a RawValue) -> Item<'a> {
        Item {
            members: serde_json::from_str(raw.get()).unwrap_or_default(),
        }
    }

    /// The member `key` if it is a string, else nothing.
    fn text(&self, key: &str) -> String {
        self.members
            .get(key)
            .and_then(|raw| serde_json::from_str(raw.get()).ok())
            .unwrap_or_default()
    }

    /// The items of the member `key` if it is an array, else none.
    fn list(&self, key: &str) -> Vec<&'a RawValue> {
        self.members
            .get(key)
            .and_then(|raw| serde_json::from_str(raw.get()).ok())
            .unwrap_or_default()
    }

    fn critical(&self) -> bool {
        self.text("tone") == "critical"
    }
}

/// Gives each item an alert source of its own: `<kind>:<part>:<part>`, each part with `%` and
/// `:` escaped as `%25` and `%3A`, so no two parts can run together. An item that shares its
/// parts with an earlier one (two rows labelled weekly) gets `:2`, `:3` after them, counted
/// over every item of the kind, alerting or not. Items that share a name have nothing else to
/// tell them apart by, so when an earlier one leaves, a later one takes its name (see the
/// contract's README).
#[derive(Default)]
struct Names {
    seen: HashMap<String, usize>,
}

impl Names {
    fn name(&mut self, kind: &str, parts: &[&str]) -> String {
        let mut name = kind.to_string();
        for part in parts {
            name.push(':');
            name.push_str(&part.replace('%', "%25").replace(':', "%3A"));
        }
        let count = self.seen.entry(name.clone()).or_default();
        *count += 1;
        if *count > 1 {
            name = format!("{name}:{count}");
        }
        name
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
