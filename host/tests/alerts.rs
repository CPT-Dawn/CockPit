//! Alerts: the Host judges its readings and the bar feed against the thresholds in its config
//! and sends what it calls out in each Snapshot, critical first.

mod support;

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
fn until(app: &mut Client, source: &str, wanted: Option<(String, String)>) -> Value {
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

/// The fake disks' fill as df counts it (used over used and available): they all sit on the
/// test's own filesystem.
fn disk_percent(rig: &Rig) -> f64 {
    let (total, free, available) = statvfs(&rig.root());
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
    let mut app = host.connect();
    rig.tablet_present();

    let snapshot = app.next_snapshot();

    assert_eq!(alerts(&snapshot), vec![], "{snapshot}");
}

#[test]
fn a_hot_cpu_warns_at_90_turns_critical_at_95_and_clears_2_degrees_below() {
    let rig = Rig::new();
    cpu_at(&rig, 70.0);
    let host = rig.start();
    let mut app = host.connect();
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
    let mut app = host.connect();
    rig.tablet_present();
    assert_eq!(alert(&app.next_snapshot(), "gpu"), None);

    gpu_at(&rig, 81.0);
    until(&mut app, "gpu", some("warn", "GPU 81 °C"));
    gpu_at(&rig, 90.0);
    until(&mut app, "gpu", some("critical", "GPU 90 °C"));
    gpu_at(&rig, 70.0);
    until(&mut app, "gpu", None);
}

#[test]
fn ram_warns_under_2_gb_available() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.connect();
    rig.tablet_present();
    assert_eq!(alert(&app.next_snapshot(), "ram"), None);

    // 1.5 GiB available.
    rig.write_proc("meminfo", &meminfo(1_572_864));
    until(&mut app, "ram", some("warn", "RAM 1.5 GB free"));
    // 4 GiB again.
    rig.write_proc("meminfo", &meminfo(4_194_304));
    until(&mut app, "ram", None);
}

#[test]
fn a_disk_fuller_than_the_threshold_warns_and_one_below_it_does_not() {
    let rig = Rig::new();
    let percent = disk_percent(&rig);
    // The fake disks are folders on the test's own filesystem: set the threshold around its fill.
    rig.write_config(&format!(
        "{}[alerts]\ndisk_full_above_percent = {}\n",
        rig.base_config(),
        (percent - 1.0).max(0.0)
    ));
    let host = rig.start();
    let mut app = host.connect();
    rig.tablet_present();

    let snapshot = app.next_snapshot();
    let (tone, text) = alert(&snapshot, "disk:/")
        .unwrap_or_else(|| panic!("no alert for / at {percent} % in {snapshot}"));
    assert_eq!(tone, "warn");
    assert_eq!(text, format!("Disk / {:.0} % full", percent));
    assert!(
        alert(&snapshot, "disk:/mnt/My Disk").is_some(),
        "{snapshot}"
    );
    drop(host);

    let rig = Rig::new();
    rig.write_config(&format!(
        "{}[alerts]\ndisk_full_above_percent = {}\n",
        rig.base_config(),
        (percent + 1.0).min(100.0)
    ));
    let host = rig.start();
    let mut app = host.connect();
    rig.tablet_present();
    let snapshot = app.next_snapshot();
    assert_eq!(
        alerts(&snapshot)
            .iter()
            .filter(|(s, _, _)| s.starts_with("disk:"))
            .count(),
        0,
        "{snapshot}"
    );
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
    let mut app = host.connect();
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
    let mut app = host.connect();
    rig.tablet_present();

    let snapshot = app.snapshot_where(Duration::from_secs(10), |s| s.get("bar_feed").is_some());

    let feed: Vec<_> = alerts(&snapshot)
        .into_iter()
        .filter(|(s, _, _)| s.starts_with("feed:"))
        .collect();
    assert_eq!(
        feed,
        vec![
            (
                "feed:glance:agy".into(),
                "critical".into(),
                "agy 99%".into()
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
fn in_standby_sends_an_alert_as_it_arises_and_as_it_clears() {
    let rig = Rig::new();
    cpu_at(&rig, 70.0);
    rig.tablet_present();
    let compositor = rig.compositor();
    let host = rig.start_on_wayland();
    let mut app = host.connect();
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
fn two_critical_rows_of_one_label_are_two_alerts_with_their_own_sources() {
    let rig = Rig::new();
    rig.use_fake_factory();
    std::fs::write(
        rig.factory_dir().join("feed.json"),
        r#"{"version":1,"sections":[{"id":"agy","title":"agy","rows":[
            {"kind":"meter","label":"weekly","value":0.99,"text":"99%","tone":"critical"},
            {"kind":"meter","label":"weekly","value":0.98,"text":"98%","tone":"critical"}]}]}"#,
    )
    .unwrap();
    let host = rig.start();
    let mut app = host.connect();
    rig.tablet_present();

    let snapshot = app.snapshot_where(Duration::from_secs(10), |s| s.get("bar_feed").is_some());

    let feed: Vec<_> = alerts(&snapshot)
        .into_iter()
        .filter(|(s, _, _)| s.starts_with("feed:"))
        .collect();
    assert_eq!(
        feed,
        vec![
            (
                "feed:agy:weekly".into(),
                "critical".into(),
                "agy weekly 99%".into()
            ),
            (
                "feed:agy:weekly#2".into(),
                "critical".into(),
                "agy weekly 98%".into()
            ),
        ]
    );
}
