//! The bar feed: the Host runs `factory cockpit --json` and relays its document in each Snapshot.

mod support;

use std::time::Duration;

use serde_json::Value;

use support::*;

/// `bar-feed.json` as it must reach the app: the same document, the same key order and the
/// same numbers as written, with only the whitespace between tokens gone.
const RELAYED: &str = concat!(
    r#"{"version":1,"generated":"2026-12-06T18:04:19.894Z","glance":["#,
    r#"{"id":"claude","label":"󰚩","text":"32%","tone":"ok","tooltip":"Claude: 5h 3%, weekly 32%"},"#,
    r#"{"id":"lab","label":"󰄜","text":"3/3 󰦉 0 󰆼 4","tone":"busy"}],"#,
    r#""sections":[{"id":"claude","title":"Claude","rows":["#,
    r#"{"kind":"meter","label":"5h","value":0.030,"text":"3%","tone":"ok","until":"2026-12-06T22:40:00.000Z"},"#,
    r#"{"kind":"sparkline","label":"a row kind from the future","points":[1e2,-0.5]}],"#,
    r#""note":"tab\there, \"quoted\", \u00e9"}],"#,
    r#""from_a_later_factory":{"nested":[true,false,null]}}"#,
);

/// Long enough for the feed's second run, 30 s after the first, to end on a busy PC.
const SECOND_RUN: Duration = Duration::from_secs(60);

fn fixture() -> Value {
    serde_json::from_str(RELAYED).unwrap()
}

fn stale(snapshot: &Value) -> bool {
    snapshot["bar_feed"]["stale"] == true
}

#[test]
fn relays_the_bar_feed_unchanged_inside_each_snapshot() {
    let rig = Rig::new();
    rig.use_fake_factory();
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();

    let snapshot = app.snapshot_where(Duration::from_secs(10), |s| s.get("bar_feed").is_some());
    let (_, line) = app.next_snapshot_line();

    assert_eq!(snapshot["bar_feed"]["stale"], false);
    assert_eq!(snapshot["bar_feed"]["feed"], fixture());
    assert!(
        line.contains(&format!(r#""feed":{RELAYED}"#)),
        "the feed was not relayed as written: {line}"
    );
    assert_eq!(rig.factory_runs()[0].1, "cockpit --json");
}

/// The contract's own v2 example, as `factory cockpit --json` prints it: relayed as it came (in a
/// Snapshot the rig checks against v1), with each critical row an alert and no critical chip whose section
/// already has one.
#[test]
fn relays_the_cockpit_feed_v2_and_alerts_its_critical_rows() {
    let rig = Rig::new();
    rig.use_fake_factory();
    let example = contract_dir().join("examples/cockpit-feed-v2/full.json");
    std::fs::copy(&example, rig.factory_dir().join("feed.json")).unwrap();
    let expected: Value =
        serde_json::from_str(&std::fs::read_to_string(&example).unwrap()).unwrap();
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();

    let snapshot = app.snapshot_where(Duration::from_secs(10), |s| s.get("bar_feed").is_some());

    assert_eq!(snapshot["bar_feed"]["stale"], false);
    assert_eq!(snapshot["bar_feed"]["feed"], expected);
    let feed_alerts: Vec<&Value> = snapshot["alerts"]
        .as_array()
        .unwrap()
        .iter()
        .filter(|a| {
            a["source"]
                .as_str()
                .is_some_and(|s| s.starts_with("feed:") || s.starts_with("glance:"))
        })
        .collect();
    assert_eq!(
        feed_alerts,
        vec![
            &serde_json::json!({"source": "feed:systems:docker", "tone": "critical", "text": "Systems docker down"}),
            &serde_json::json!({"source": "feed:ci:OWNER/REPO", "tone": "critical", "text": "CI OWNER/REPO red"}),
        ]
    );
}

/// The contract's v3 and v4 examples, as `factory cockpit --json` prints them: each relayed as it
/// came, the Docket raising no Alert however long it is, and the critical CI and Systems rows alerting
/// as in v2.
#[test]
fn relays_the_cockpit_feed_v3_and_v4_unchanged_and_the_docket_raises_no_alert() {
    for (folder, name) in [
        ("cockpit-feed-v3", "full.json"),
        ("cockpit-feed-v3", "docket-longest.json"),
        ("cockpit-feed-v4", "full.json"),
        ("cockpit-feed-v4", "docket-longest.json"),
    ] {
        let name = format!("{folder}/{name}");
        let rig = Rig::new();
        rig.use_fake_factory();
        let example = contract_dir().join("examples").join(&name);
        std::fs::copy(&example, rig.factory_dir().join("feed.json")).unwrap();
        let expected: Value =
            serde_json::from_str(&std::fs::read_to_string(&example).unwrap()).unwrap();
        let host = rig.start();
        let mut app = host.app();
        rig.tablet_present();

        let snapshot = app.snapshot_where(Duration::from_secs(10), |s| s.get("bar_feed").is_some());

        assert_eq!(snapshot["bar_feed"]["stale"], false, "{name}");
        assert_eq!(snapshot["bar_feed"]["feed"], expected, "{name}");
        let feed_alerts: Vec<&str> = snapshot["alerts"]
            .as_array()
            .unwrap()
            .iter()
            .filter_map(|a| a["source"].as_str())
            .filter(|s| s.starts_with("feed:") || s.starts_with("glance:"))
            .collect();
        assert!(
            feed_alerts.iter().all(|s| !s.contains("docket")),
            "{name}: {feed_alerts:?}"
        );
        if name.ends_with("/full.json") {
            assert_eq!(
                feed_alerts,
                vec!["feed:systems:docker", "feed:ci:OWNER/REPO"],
                "{name}"
            );
        }
    }
}

#[test]
fn runs_no_factory_while_the_tablet_is_absent() {
    let rig = Rig::new();
    rig.use_fake_factory();
    let _host = rig.start();

    std::thread::sleep(Duration::from_millis(2500));

    assert_eq!(rig.factory_runs(), vec![]);
}

#[test]
fn sends_no_feed_before_a_run_has_succeeded() {
    let rig = Rig::new();
    rig.use_fake_factory();
    rig.set_factory_mode("fail");
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    rig.wait_factory_runs(1, Duration::from_secs(10));

    for _ in 0..3 {
        let snapshot = app.next_snapshot();
        assert!(snapshot.get("bar_feed").is_none(), "{snapshot}");
    }
}

#[test]
fn does_not_run_factory_again_when_the_tablet_returns_within_30_seconds() {
    let rig = Rig::new();
    rig.use_fake_factory();
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    app.snapshot_where(Duration::from_secs(10), |s| s.get("bar_feed").is_some());

    rig.tablet_absent();
    app.drain(Duration::from_millis(300));
    rig.tablet_present();
    let snapshot = app.snapshot_where(Duration::from_secs(10), |s| s.get("bar_feed").is_some());
    std::thread::sleep(Duration::from_secs(5));

    assert_eq!(snapshot["bar_feed"]["feed"], fixture());
    assert_eq!(rig.factory_runs().len(), 1, "{:?}", rig.factory_runs());
}

/// Runs the feed once, breaks the factory with `mode`, and returns the first stale Snapshot
/// with the rig and the Host, which still runs.
fn stale_after(mode: &str, config: &str) -> (Rig, Host, Value) {
    let rig = Rig::new();
    rig.use_fake_factory();
    rig.write_config(&format!("{}{config}", rig.base_config()));
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    app.snapshot_where(Duration::from_secs(10), |s| s.get("bar_feed").is_some());

    rig.set_factory_mode(mode);
    let snapshot = app.snapshot_where(SECOND_RUN, stale);
    (rig, host, snapshot)
}

#[test]
fn keeps_the_last_good_feed_and_marks_it_stale_when_factory_fails() {
    let (rig, _host, snapshot) = stale_after("fail", "");

    assert_eq!(snapshot["bar_feed"]["feed"], fixture());
    let runs = rig.factory_runs();
    assert_eq!(runs.len(), 2, "{runs:?}");
    // The fake factory stamps each run when its process starts, after the Host has taken its
    // own start time, so spawn latency can shave a few milliseconds off the gap it records.
    assert!(
        runs[1].0 - runs[0].0 >= 29.9,
        "factory ran twice within 30 s: {runs:?}"
    );
}

#[test]
fn keeps_the_last_good_feed_and_marks_it_stale_when_factory_prints_no_json() {
    let (_rig, _host, snapshot) = stale_after("garbage", "");

    assert_eq!(snapshot["bar_feed"]["feed"], fixture());
}

#[test]
fn keeps_the_last_good_feed_and_marks_it_stale_when_factory_times_out() {
    let (rig, _host, snapshot) = stale_after("hang", "feed_timeout_seconds = 2\n");

    assert_eq!(snapshot["bar_feed"]["feed"], fixture());
    assert_no_run_left(&rig);
}

#[test]
fn times_out_a_run_that_leaves_its_output_open_after_it_exits() {
    let (rig, _host, snapshot) = stale_after("linger", "feed_timeout_seconds = 2\n");

    assert_eq!(snapshot["bar_feed"]["feed"], fixture());
    assert_no_run_left(&rig);
}

#[test]
fn marks_the_last_good_feed_stale_when_its_run_cannot_start() {
    // SAFETY: geteuid only reads the process's user id.
    if unsafe { libc::geteuid() } == 0 {
        eprintln!("skipped: root starts threads past any RLIMIT_NPROC");
        return;
    }
    let rig = Rig::new();
    rig.use_fake_factory();
    let mut host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    app.snapshot_where(Duration::from_secs(10), |s| s.get("bar_feed").is_some());

    // From here the Host may start no thread, so the feed's second run cannot start.
    let pid = libc::pid_t::try_from(host.child.id()).unwrap();
    let none = libc::rlimit {
        rlim_cur: 0,
        rlim_max: 0,
    };
    // SAFETY: prlimit reads `none` and writes nothing back, the old limit being null.
    let set = unsafe { libc::prlimit(pid, libc::RLIMIT_NPROC, &none, std::ptr::null_mut()) };
    assert_eq!(set, 0, "{}", std::io::Error::last_os_error());
    let snapshot = app.snapshot_where(SECOND_RUN, stale);

    assert_eq!(snapshot["bar_feed"]["feed"], fixture());
    assert_eq!(rig.factory_runs().len(), 1, "{:?}", rig.factory_runs());
    host.wait_log("cannot start factory cockpit");
}

/// No `sleep 1000` the fake factory started outlives a timeout.
fn assert_no_run_left(rig: &Rig) {
    let marker = format!("FAKE_FACTORY_DIR={}", rig.factory_dir().display());
    let left: Vec<String> = std::fs::read_dir("/proc")
        .unwrap()
        .flatten()
        .filter(|p| {
            let environ = std::fs::read(p.path().join("environ")).unwrap_or_default();
            String::from_utf8_lossy(&environ)
                .split('\0')
                .any(|v| v == marker)
        })
        .filter_map(|p| std::fs::read_to_string(p.path().join("cmdline")).ok())
        .filter(|cmdline| cmdline == "sleep\x001000\x00")
        .collect();
    assert!(left.is_empty(), "the timed-out run still runs: {left:?}");
}

#[test]
fn relays_a_number_no_double_holds_as_written() {
    let rig = Rig::new();
    rig.use_fake_factory();
    let feed = r#"{"version":1,"glance":[],"sections":[],"future":1e400,"exact":0.10000000000000000000001}"#;
    std::fs::write(rig.factory_dir().join("feed.json"), feed).unwrap();
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();

    // Every line is checked against the schema, 1e400 and all; the feed is then read as text.
    let deadline = std::time::Instant::now() + Duration::from_secs(10);
    let line = loop {
        let (snapshot, line) = app.next_snapshot_line();
        if snapshot.get("bar_feed").is_some() {
            break line;
        }
        assert!(
            std::time::Instant::now() < deadline,
            "no Snapshot with the feed within 10 s"
        );
    };

    assert!(
        line.contains(&format!(r#""bar_feed":{{"stale":false,"feed":{feed}}}"#)),
        "{line}"
    );
}
