//! Alerts: the Host judges its readings and the bar feed against the thresholds in its config
//! and sends what it calls out in each Snapshot, critical first.

mod support;

use std::collections::BTreeMap;
use std::path::{Path, PathBuf};
use std::time::Duration;

use serde_json::Value;

use support::*;

const SOON: Duration = Duration::from_secs(5);

/// The alerts of a Snapshot as (source, tone, text).
fn alerts(snapshot: &Value) -> Vec<(String, String, String)> {
    snapshot["alerts"]
        .as_array()
        .unwrap_or_else(|| panic!("no alerts list in {snapshot}"))
        .iter()
        .map(|a| {
            (
                a["source"].as_str().unwrap().to_string(),
                a["tone"].as_str().unwrap().to_string(),
                a["text"].as_str().unwrap().to_string(),
            )
        })
        .collect()
}

/// The alert from `source` as (tone, text), if there is one.
fn alert(snapshot: &Value, source: &str) -> Option<(String, String)> {
    alerts(snapshot)
        .into_iter()
        .find(|(s, _, _)| s == source)
        .map(|(_, tone, text)| (tone, text))
}

fn some(tone: &str, text: &str) -> Option<(String, String)> {
    Some((tone.to_string(), text.to_string()))
}

/// Waits for a Snapshot whose alert from `source` is `wanted`.
fn until(app: &mut App, source: &str, wanted: Option<(String, String)>) -> Value {
    app.snapshot_where(SOON, |s| alert(s, source) == wanted)
}

fn cpu_at(rig: &Rig, celsius: f64) {
    rig.write_hwmon("hwmon1", "name", "coretemp\n");
    rig.write_hwmon("hwmon1", "temp1_label", "Package id 0\n");
    rig.write_hwmon(
        "hwmon1",
        "temp1_input",
        &format!("{}\n", (celsius * 1000.0) as i64),
    );
}

fn gpu_at(rig: &Rig, celsius: f64) {
    rig.write_gpu(&format!(
        r#"{{"load_percent": 10, "temperature_celsius": {celsius}}}"#
    ));
}

/// `MEMINFO` with `available_kb` available.
fn meminfo(available_kb: u64) -> String {
    format!(
        "MemTotal:       32565920 kB\nMemFree:         1048576 kB\nMemAvailable:   {available_kb} kB\n"
    )
}

/// The fill of the filesystem that holds `path`, as df counts it (used over used and available).
fn fill(path: &Path) -> f64 {
    let (total, free, available) = statvfs(path);
    let used = total - free;
    100.0 * used as f64 / (used + available) as f64
}

#[test]
fn every_snapshot_carries_an_alerts_list_that_passes_the_contract() {
    let rig = Rig::new();
    rig.write_config(&format!(
        "{}[alerts]\ndisk_full_above_percent = 100\n",
        rig.base_config()
    ));
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();

    let snapshot = app.next_snapshot();

    assert_eq!(alerts(&snapshot), vec![], "{snapshot}");
}

#[test]
fn a_hot_cpu_warns_at_90_turns_critical_at_95_and_clears_2_degrees_below() {
    let rig = Rig::new();
    cpu_at(&rig, 70.0);
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    assert_eq!(alert(&app.next_snapshot(), "cpu"), None);

    cpu_at(&rig, 90.0);
    until(&mut app, "cpu", some("warn", "CPU 90 °C"));
    cpu_at(&rig, 95.4);
    until(&mut app, "cpu", some("critical", "CPU 95 °C"));
    // Hovering just under a threshold keeps the tone: no flicker.
    cpu_at(&rig, 93.5);
    until(&mut app, "cpu", some("critical", "CPU 94 °C"));
    cpu_at(&rig, 92.5);
    until(&mut app, "cpu", some("warn", "CPU 93 °C"));
    cpu_at(&rig, 88.5);
    until(&mut app, "cpu", some("warn", "CPU 89 °C"));
    cpu_at(&rig, 87.5);
    until(&mut app, "cpu", None);
}

#[test]
fn a_hot_gpu_warns_at_80_and_turns_critical_at_90() {
    let rig = Rig::new();
    rig.use_fake_gpu();
    gpu_at(&rig, 60.0);
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    assert_eq!(alert(&app.next_snapshot(), "gpu"), None);

    gpu_at(&rig, 81.0);
    until(&mut app, "gpu", some("warn", "GPU 81 °C"));
    gpu_at(&rig, 90.0);
    until(&mut app, "gpu", some("critical", "GPU 90 °C"));
    gpu_at(&rig, 85.0);
    until(&mut app, "gpu", some("warn", "GPU 85 °C"));
    gpu_at(&rig, 70.0);
    until(&mut app, "gpu", None);
}

#[test]
fn ram_warns_under_2_gb_available() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    assert_eq!(alert(&app.next_snapshot(), "ram"), None);

    // 1.5 GiB available.
    rig.write_proc("meminfo", &meminfo(1_572_864));
    until(&mut app, "ram", some("warn", "RAM 1.5 GB free"));
    // Back over 2 GiB, if only just: RAM clears at its line.
    rig.write_proc("meminfo", &meminfo(2_202_010));
    until(&mut app, "ram", None);
}

#[test]
fn a_disk_warns_while_fuller_than_the_threshold_and_clears_once_it_is_not() {
    // The fake tree's mount points are folders; a link to another filesystem gives one the
    // other's fill. Of the filesystems at hand, take the fullest and the emptiest.
    let rig = Rig::new();
    let candidates = [
        rig.dir.path().to_path_buf(),
        PathBuf::from(env!("CARGO_MANIFEST_DIR")),
        PathBuf::from("/dev/shm"),
        PathBuf::from("/"),
    ];
    let mut fills: Vec<(f64, PathBuf)> = candidates
        .into_iter()
        .filter(|p| p.is_dir())
        .map(|p| (fill(&p), p))
        .collect();
    fills.sort_by(|a, b| a.0.total_cmp(&b.0));
    let ((low, empty), (high, full)) = (fills[0].clone(), fills[fills.len() - 1].clone());
    assert!(
        high - low > 0.5,
        "no two filesystems here differ in fill: {fills:?}"
    );
    let disk = rig.root().join("mnt/My Disk");
    std::fs::remove_dir(&disk).unwrap();
    std::os::unix::fs::symlink(&full, &disk).unwrap();
    // The other mounts sit on the emptiest filesystem too, so only this one alerts.
    for other in ["boot", "home"] {
        std::fs::remove_dir(rig.root().join(other)).unwrap();
        std::os::unix::fs::symlink(&empty, rig.root().join(other)).unwrap();
    }
    std::os::unix::fs::symlink(&empty, rig.dir.path().join("empty")).unwrap();
    let threshold = (low + high) / 2.0;
    rig.write_config(&format!(
        "{}root = \"{}\"\n[alerts]\ndisk_full_above_percent = {threshold}\n",
        rig.base_config()
            .replace(&format!("root = \"{}\"\n", rig.root().display()), ""),
        rig.root().display(),
    ));
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();

    let (tone, text) = until_some(&mut app, "disk:/mnt/My Disk");
    assert_eq!(tone, "warn");
    assert_eq!(text, format!("Disk /mnt/My Disk {:.0} % full", fill(&full)));

    // The disk empties below the threshold: the same Host clears its alert.
    std::fs::remove_file(&disk).unwrap();
    std::os::unix::fs::symlink(&empty, &disk).unwrap();
    until(&mut app, "disk:/mnt/My Disk", None);
}

/// Waits for a Snapshot with an alert from `source` and returns it as (tone, text).
fn until_some(app: &mut App, source: &str) -> (String, String) {
    let snapshot = app.snapshot_where(SOON, |s| alert(s, source).is_some());
    alert(&snapshot, source).unwrap()
}

#[test]
fn thresholds_from_the_config_override_the_defaults() {
    let rig = Rig::new();
    rig.use_fake_gpu();
    rig.write_config(&format!(
        "{}fake_gpu = \"{}\"\n[alerts]\ncpu_warn_celsius = 60\ncpu_critical_celsius = 70\ngpu_warn_celsius = 50\ngpu_critical_celsius = 55\nram_available_below_gb = 16\ndisk_full_above_percent = 100\n",
        rig.base_config(),
        rig.gpu_file().display()
    ));
    cpu_at(&rig, 65.0);
    gpu_at(&rig, 56.0);
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();

    let snapshot = app.next_snapshot();

    // MEMINFO has about 11.7 GiB available, under the 16 the config sets.
    assert_eq!(
        alerts(&snapshot),
        vec![
            ("gpu".into(), "critical".into(), "GPU 56 °C".into()),
            ("cpu".into(), "warn".into(), "CPU 65 °C".into()),
            ("ram".into(), "warn".into(), "RAM 11.7 GB free".into()),
        ]
    );
}

#[test]
fn every_snapshot_carries_the_thresholds_the_host_judges_with() {
    let rig = Rig::new();
    rig.write_config(&format!(
        "{}[alerts]\ncpu_warn_celsius = 60\ncpu_critical_celsius = 70.5\ngpu_warn_celsius = 50\ngpu_critical_celsius = 55\nram_available_below_gb = 16\ndisk_full_above_percent = 99.5\n",
        rig.base_config()
    ));
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();

    let snapshot = app.next_snapshot();

    let thresholds: BTreeMap<String, Option<f64>> = snapshot["thresholds"]
        .as_object()
        .unwrap_or_else(|| panic!("no thresholds in {snapshot}"))
        .iter()
        .map(|(name, value)| (name.clone(), value.as_f64()))
        .collect();
    let wanted = [
        ("cpu_warn_celsius", 60.0),
        ("cpu_critical_celsius", 70.5),
        ("gpu_warn_celsius", 50.0),
        ("gpu_critical_celsius", 55.0),
        ("ram_available_below_gb", 16.0),
        ("disk_full_above_percent", 99.5),
    ];
    assert_eq!(
        thresholds,
        wanted
            .map(|(name, value)| (name.to_string(), Some(value)))
            .into(),
        "{snapshot}"
    );
    // Each Snapshot after the first carries them too.
    assert_eq!(app.next_snapshot()["thresholds"], snapshot["thresholds"]);
}

#[test]
fn refuses_a_warning_above_its_critical_threshold() {
    let rig = Rig::new();
    rig.write_config(&format!(
        "{}[alerts]\ncpu_warn_celsius = 96\n",
        rig.base_config()
    ));
    let out = rig.command().output().unwrap();
    assert!(!out.status.success());
    let stderr = String::from_utf8_lossy(&out.stderr);
    assert!(stderr.contains("cpu_warn_celsius"), "{stderr}");
}

#[test]
fn a_critical_bar_feed_glance_or_row_is_a_critical_alert() {
    let rig = Rig::new();
    rig.use_fake_factory();
    std::fs::write(
        rig.factory_dir().join("feed.json"),
        r#"{"version":1,"glance":[
            {"id":"claude","label":"x","text":"32%","tone":"ok"},
            {"id":"agy","label":"y","text":"99%","tone":"critical"}],
          "sections":[{"id":"ci","title":"CI","rows":[
            {"kind":"meter","label":"runners","value":0.9,"text":"9/10 busy","tone":"critical"},
            {"kind":"text","label":"main","text":"failing","tone":"warn"}]}]}"#,
    )
    .unwrap();
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();

    let snapshot = app.snapshot_where(Duration::from_secs(10), |s| s.get("bar_feed").is_some());

    let feed: Vec<_> = alerts(&snapshot)
        .into_iter()
        .filter(|(s, _, _)| s.starts_with("feed:") || s.starts_with("glance:"))
        .collect();
    assert_eq!(
        feed,
        vec![
            ("glance:agy".into(), "critical".into(), "agy 99%".into()),
            (
                "feed:ci:runners".into(),
                "critical".into(),
                "CI runners 9/10 busy".into()
            ),
        ]
    );
}

/// The sources of the bar feed's alerts in `snapshot`, in order.
fn feed_sources(snapshot: &Value) -> Vec<String> {
    alerts(snapshot)
        .into_iter()
        .filter(|(s, _, _)| s.starts_with("feed:") || s.starts_with("glance:"))
        .map(|(source, _, _)| source)
        .collect()
}

#[test]
fn a_critical_item_that_is_both_a_glance_and_a_row_raises_one_alert() {
    let rig = Rig::new();
    rig.use_fake_factory();
    std::fs::write(
        rig.factory_dir().join("feed.json"),
        r#"{"version":1,"glance":[
            {"id":"agy","label":"y","text":"99%","tone":"critical"},
            {"id":"ci","label":"z","text":"1 failing","tone":"warn"}],
          "sections":[
            {"id":"agy","title":"agy","rows":[
              {"kind":"meter","label":"weekly","value":0.99,"text":"99%","tone":"critical"}]},
            {"id":"ci","title":"CI","rows":[
              {"kind":"meter","label":"runners","value":0.9,"text":"9/10 busy","tone":"critical"}]}]}"#,
    )
    .unwrap();
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();

    let snapshot = app.snapshot_where(Duration::from_secs(10), |s| s.get("bar_feed").is_some());

    let feed: Vec<_> = alerts(&snapshot)
        .into_iter()
        .filter(|(s, _, _)| s.starts_with("feed:") || s.starts_with("glance:"))
        .collect();
    // The row calls the item out; its glance raises nothing of its own.
    assert_eq!(
        feed,
        vec![
            (
                "feed:agy:weekly".into(),
                "critical".into(),
                "agy weekly 99%".into()
            ),
            (
                "feed:ci:runners".into(),
                "critical".into(),
                "CI runners 9/10 busy".into()
            ),
        ]
    );
}

#[test]
fn harness_usage_never_alerts_while_every_other_section_still_does() {
    let rig = Rig::new();
    rig.use_fake_factory();
    // Harness usage turns its gauges red but raises no alert: neither its glance nor any row. A critical glance and row of any other section still do.
    std::fs::write(
        rig.factory_dir().join("feed.json"),
        r#"{"version":1,"glance":[
            {"id":"harnesses","label":"x","text":"99%","tone":"critical"},
            {"id":"lab","label":"y","text":"4/4","tone":"critical"}],
          "sections":[
            {"id":"harnesses","title":"Harnesses","rows":[
              {"kind":"meter","label":"codex weekly","value":0.99,"text":"99%","tone":"critical"},
              {"kind":"meter","label":"claude 5h","value":0.97,"text":"97%","tone":"critical"}]},
            {"id":"ci","title":"CI","rows":[
              {"kind":"meter","label":"runners","value":0.9,"text":"9/10 busy","tone":"critical"}]}]}"#,
    )
    .unwrap();
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();

    let snapshot = app.snapshot_where(Duration::from_secs(10), |s| s.get("bar_feed").is_some());

    assert_eq!(feed_sources(&snapshot), ["glance:lab", "feed:ci:runners"]);
}

#[test]
fn every_critical_row_alerts_on_its_own_and_a_critical_glance_only_over_a_calm_section() {
    let rig = Rig::new();
    rig.use_fake_factory();
    // Two usage windows at the same 99%, whichever one the glance shows; and a glance whose
    // section has no critical row, only a warning.
    std::fs::write(
        rig.factory_dir().join("feed.json"),
        r#"{"version":1,"glance":[
            {"id":"agy","label":"y","text":"99%","tone":"critical"},
            {"id":"claude","label":"x","text":"97%","tone":"critical"}],
          "sections":[
            {"id":"agy","title":"agy","rows":[
              {"kind":"meter","label":"5h","value":0.99,"text":"99%","tone":"critical"},
              {"kind":"meter","label":"weekly","value":0.99,"text":"99%","tone":"critical"}]},
            {"id":"claude","title":"claude","rows":[
              {"kind":"meter","label":"weekly","value":0.97,"text":"97%","tone":"warn"}]}]}"#,
    )
    .unwrap();
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();

    let snapshot = app.snapshot_where(Duration::from_secs(10), |s| s.get("bar_feed").is_some());

    assert_eq!(
        feed_sources(&snapshot),
        ["glance:claude", "feed:agy:5h", "feed:agy:weekly"]
    );
}

#[test]
fn an_unreadable_value_in_the_feed_costs_at_most_its_own_item() {
    let rig = Rig::new();
    rig.use_fake_factory();
    // A number no f64 holds at the top, in a glance and in a critical row; a glance whose text
    // is a number; items that are no objects; rows that are no list.
    std::fs::write(
        rig.factory_dir().join("feed.json"),
        r#"{"version":1,"from_a_later_factory":1e400,"glance":[
            {"id":"odd","label":"x","text":42,"tone":"critical"},
            "not a glance",
            {"id":"agy","label":"y","text":"99%","tone":"critical","weight":-1e400}],
          "sections":[
            {"id":"broken","title":"Broken","rows":{"kind":"text"}},
            7,
            {"id":"ci","title":"CI","rows":[
              {"kind":"meter","label":"huge","value":1e400,"text":"off the scale","tone":"critical"},
              ["not","a","row"],
              {"kind":"meter","label":"runners","value":0.9,"text":"9/10 busy","tone":"critical"}]}]}"#,
    )
    .unwrap();
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();

    let snapshot = app.snapshot_where(Duration::from_secs(10), |s| s.get("bar_feed").is_some());

    let feed: Vec<_> = alerts(&snapshot)
        .into_iter()
        .filter(|(s, _, _)| s.starts_with("feed:") || s.starts_with("glance:"))
        .collect();
    for wanted in [
        ("glance:agy", "agy 99%"),
        ("feed:ci:huge", "CI huge off the scale"),
        ("feed:ci:runners", "CI runners 9/10 busy"),
    ] {
        assert!(
            feed.iter()
                .any(|(s, tone, text)| (s.as_str(), text.as_str()) == wanted && tone == "critical"),
            "no critical alert {wanted:?} in {feed:?}"
        );
    }
}

#[test]
fn in_standby_sends_an_alert_as_it_arises_and_as_it_clears() {
    let rig = Rig::new();
    cpu_at(&rig, 70.0);
    rig.tablet_present();
    let compositor = rig.compositor();
    let host = rig.start_on_wayland();
    let mut app = host.app();
    compositor.wait_notifications(1);
    compositor.idle();
    app.snapshot_where(SOON, |s| s["presence"] == "idle");

    cpu_at(&rig, 96.0);
    let hot = app.snapshot_where(Duration::from_secs(10), |s| alert(s, "cpu").is_some());
    assert_eq!(hot["presence"], "idle");
    assert_eq!(alert(&hot, "cpu"), some("critical", "CPU 96 °C"));
    // A reading that moves within the same alert is no news in Standby.
    cpu_at(&rig, 97.0);
    app.assert_silent(Duration::from_secs(7));

    cpu_at(&rig, 60.0);
    app.snapshot_where(Duration::from_secs(10), |s| alert(s, "cpu").is_none());
}

#[test]
fn every_feed_alert_has_a_source_of_its_own_that_stays_while_it_lasts() {
    let rig = Rig::new();
    rig.use_fake_factory();
    let feed = |first_tone: &str| {
        format!(
            r#"{{"version":1,"sections":[{{"id":"agy","title":"agy","rows":[
            {{"kind":"meter","label":"weekly","value":0.99,"text":"99%","tone":"{first_tone}"}},
            {{"kind":"meter","label":"weekly","value":0.98,"text":"98%","tone":"critical"}},
            {{"kind":"meter","label":"weekly:2","value":0.97,"text":"97%","tone":"critical"}}]}},
            {{"id":"agy:weekly","title":"odd","rows":[
            {{"kind":"text","label":"2","text":"x","tone":"critical"}}]}}]}}"#
        )
    };
    std::fs::write(rig.factory_dir().join("feed.json"), feed("critical")).unwrap();
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();

    let snapshot = app.snapshot_where(Duration::from_secs(10), |s| s.get("bar_feed").is_some());
    let sources = |s: &Value| -> Vec<String> {
        alerts(s)
            .into_iter()
            .map(|(source, _, _)| source)
            .filter(|s| s.starts_with("feed:"))
            .collect()
    };
    // Two rows of one label, a label that looks like a suffix, and a section id with a colon:
    // four alerts, four sources.
    assert_eq!(
        sources(&snapshot),
        [
            "feed:agy:weekly",
            "feed:agy:weekly:2",
            "feed:agy:weekly%3A2",
            "feed:agy%3Aweekly:2"
        ]
    );

    // The first row calms down; the second keeps its source.
    std::fs::write(rig.factory_dir().join("feed.json"), feed("warn")).unwrap();
    let calmer = app.snapshot_where(Duration::from_secs(60), |s| {
        alert(s, "feed:agy:weekly").is_none() && s.get("bar_feed").is_some()
    });
    assert_eq!(
        sources(&calmer),
        [
            "feed:agy:weekly:2",
            "feed:agy:weekly%3A2",
            "feed:agy%3Aweekly:2"
        ]
    );
}
