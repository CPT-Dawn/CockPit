//! Commands up the Link (ADR 0002): the test plays the app, sending Command lines on the link
//! the Host dialed and reading the files the Host writes and the Snapshot it sends at once.

mod support;

use std::sync::atomic::Ordering;
use std::time::{Duration, Instant};

use serde_json::Value;

use support::*;

/// A cadence long enough that a Snapshot within a second of a Command was sent for it.
const SLOW: &str = "cadence_ms = 60000\n";

fn rig_with_fans() -> Rig {
    let rig = Rig::new();
    rig.write_config(&(rig.base_config() + SLOW));
    rig.write_fan_speed("0,0");
    rig.write_acer_fans(2650, 2900);
    rig
}

/// The Snapshot the Host sends within a second of now, well before its beat.
fn sent_at_once(app: &mut App) -> Value {
    let line = app
        .next_line(Duration::from_secs(1))
        .expect("no Snapshot within a second of the Command");
    check_snapshot(&line)
}

#[test]
fn a_fan_mode_command_writes_fan_speed_and_the_snapshot_sent_at_once_shows_it() {
    let rig = rig_with_fans();
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    let first = app.next_snapshot();
    assert_eq!(
        first["fans"],
        serde_json::json!({ "mode": "auto", "cpu_rpm": 2650, "gpu_rpm": 2900 })
    );
    assert!(first.get("answer").is_none(), "{first}");
    app.catch_up();

    let sent = Instant::now();
    app.send(r#"{"version":1,"id":"c1","command":"fan_mode","mode":"max"}"#);
    let answered = sent_at_once(&mut app);

    assert_eq!(rig.fan_speed(), "100,100");
    assert_eq!(answered["fans"]["mode"], "max");
    assert_eq!(answered["fans"]["cpu_rpm"], 2650);
    assert_eq!(
        answered["answer"],
        serde_json::json!({ "id": "c1", "ok": true })
    );
    assert!(sent.elapsed() < Duration::from_secs(1));

    app.send(r#"{"version":1,"id":"c2","command":"fan_mode","mode":"auto"}"#);
    let back = sent_at_once(&mut app);
    assert_eq!(rig.fan_speed(), "0,0");
    assert_eq!(back["fans"]["mode"], "auto");
    assert_eq!(
        back["answer"],
        serde_json::json!({ "id": "c2", "ok": true })
    );
}

#[test]
fn a_refused_command_gets_an_answer_that_is_not_ok_and_writes_nothing() {
    let rig = rig_with_fans();
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    app.next_snapshot();
    app.catch_up();

    let dir = contract_dir().join("examples/command-refused");
    let mut refused: Vec<(String, Option<String>)> = std::fs::read_dir(&dir)
        .unwrap()
        .map(|entry| entry.unwrap().path())
        .filter(|path| path.extension().is_some_and(|e| e == "json"))
        .map(|path| {
            let doc: Value =
                serde_json::from_str(&std::fs::read_to_string(&path).unwrap()).unwrap();
            let id = doc["id"].as_str().map(str::to_string);
            (serde_json::to_string(&doc).unwrap(), id)
        })
        .collect();
    refused.sort();
    assert!(refused.len() >= 4, "{refused:?}");
    // No JSON, a JSON value that is no object, and a line longer than a Command may be.
    refused.push(("max please".into(), None));
    refused.push((r#"["fan_mode","max"]"#.into(), None));
    let long = format!(
        r#"{{"version":1,"id":"c9","command":"fan_mode","mode":"max","pad":"{}"}}"#,
        "x".repeat(2000)
    );
    refused.push((long, None));

    for (line, id) in refused {
        app.send(&line);
        let answered = sent_at_once(&mut app);
        let answer = &answered["answer"];
        assert_eq!(answer["ok"], false, "{line} got {answer}");
        assert!(answer["error"].is_string(), "{line} got {answer}");
        assert_eq!(
            answer["id"].as_str().map(str::to_string),
            id,
            "{line} got {answer}"
        );
        assert_eq!(rig.fan_speed(), "0,0", "{line} changed the fans");
        assert_eq!(answered["fans"]["mode"], "auto");
    }

    // The link still takes a good Command after them.
    app.send(r#"{"version":1,"id":"c10","command":"fan_mode","mode":"max"}"#);
    assert_eq!(sent_at_once(&mut app)["answer"]["ok"], true);
    assert_eq!(rig.fan_speed(), "100,100");
}

#[test]
fn a_pc_without_fan_control_sends_no_fans_and_refuses_a_fan_mode() {
    let rig = Rig::new();
    rig.write_config(&(rig.base_config() + SLOW));
    rig.write_acer_fans(2650, 2900);
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    let first = app.next_snapshot();
    assert!(first.get("fans").is_none(), "{first}");
    app.catch_up();

    app.send(r#"{"version":1,"id":"c1","command":"fan_mode","mode":"max"}"#);
    let answered = sent_at_once(&mut app);

    assert_eq!(
        answered["answer"],
        serde_json::json!({ "id": "c1", "ok": false, "error": "no fan control" })
    );
    assert!(answered.get("fans").is_none(), "{answered}");
    assert!(!rig.fan_speed_file().exists());
}

#[test]
fn the_fan_mode_follows_a_change_made_elsewhere() {
    let rig = Rig::new();
    rig.write_fan_speed("0,0");
    rig.write_acer_fans(2650, 2900);
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    assert_eq!(app.next_snapshot()["fans"]["mode"], "auto");

    // Arch-Sense, say, pins the fans.
    rig.write_fan_speed("100,100");
    let max = app.snapshot_where(Duration::from_secs(5), |s| s["fans"]["mode"] == "max");
    assert!(max.get("answer").is_none(), "{max}");

    // A custom speed is neither mode.
    rig.write_fan_speed("60,70");
    let custom = app.snapshot_where(Duration::from_secs(5), |s| s["fans"].get("mode").is_none());
    assert_eq!(custom["fans"]["cpu_rpm"], 2650);
}

#[test]
fn in_standby_a_fan_mode_set_elsewhere_is_news() {
    let rig = Rig::new();
    rig.write_fan_speed("0,0");
    let logind = Logind::start_locked(&rig, true);
    let host = rig.start_on_logind(&logind);
    let mut app = host.app();
    rig.tablet_present();
    let first = app.snapshot_where(Duration::from_secs(10), |s| s["presence"] == "locked");
    assert_eq!(first["fans"]["mode"], "auto");
    app.catch_up();

    rig.write_fan_speed("100,100");
    let line = app
        .next_line(Duration::from_secs(8))
        .expect("no Snapshot for the fans' change in Standby");
    assert_eq!(check_snapshot(&line)["fans"]["mode"], "max");
}

#[test]
fn commands_sent_together_each_get_their_own_snapshot_in_turn() {
    let rig = rig_with_fans();
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    app.next_snapshot();
    app.catch_up();

    // Three lines in one write, so the Host has them all before it sends a Snapshot.
    app.send(concat!(
        r#"{"version":1,"id":"c1","command":"fan_mode","mode":"max"}"#,
        "\n",
        r#"{"version":1,"id":"c2","command":"volume","level":2}"#,
        "\n",
        r#"{"version":1,"id":"c3","command":"fan_mode","mode":"auto"}"#,
    ));

    let first = sent_at_once(&mut app);
    assert_eq!(
        first["answer"],
        serde_json::json!({ "id": "c1", "ok": true })
    );
    assert_eq!(first["fans"]["mode"], "max");
    let second = sent_at_once(&mut app);
    assert_eq!(second["answer"]["id"], "c2");
    assert_eq!(second["answer"]["ok"], false);
    assert_eq!(second["fans"]["mode"], "max");
    let third = sent_at_once(&mut app);
    assert_eq!(
        third["answer"],
        serde_json::json!({ "id": "c3", "ok": true })
    );
    assert_eq!(third["fans"]["mode"], "auto");
    assert_eq!(rig.fan_speed(), "0,0");
}

#[test]
fn a_version_written_as_1_0_is_version_1() {
    let rig = rig_with_fans();
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    app.next_snapshot();
    app.catch_up();

    app.send(r#"{"version":1.0,"id":"c1","command":"fan_mode","mode":"max"}"#);

    assert_eq!(
        sent_at_once(&mut app)["answer"],
        serde_json::json!({ "id": "c1", "ok": true })
    );
    assert_eq!(rig.fan_speed(), "100,100");
}

#[test]
fn numbers_are_read_exactly_as_the_schema_compares_them() {
    let rig = rig_with_fans();
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    app.next_snapshot();
    app.catch_up();
    let mut answer = |line: String| {
        app.send(&line);
        sent_at_once(&mut app)["answer"].clone()
    };

    // A version equal to 1 however it is written is version 1; one a hair off it is not, though a
    // double would round it to 1.
    for (version, wanted) in [
        ("1e0", Value::Null),
        ("10e-1", Value::Null),
        ("0.1E+1", Value::Null),
        ("1.0000000000000001", "unknown version".into()),
        ("0.99999999999999999", "unknown version".into()),
        ("1e400", "unknown version".into()),
    ] {
        let line = format!(r#"{{"version":{version},"id":"v","command":"fan_mode","mode":"max"}}"#);
        assert_eq!(answer(line)["error"], wanted, "version {version}");
    }
    // The same for a value's range: the volume goes up to 1 and not a hair past it. A level taken
    // is carried out, and fails only on this PC without a default output.
    for (level, wanted) in [
        ("1", "cannot set the volume"),
        ("1.000", "cannot set the volume"),
        ("-0", "cannot set the volume"),
        ("1.0000000000000001", "value out of range"),
        ("-1e-400", "value out of range"),
    ] {
        let line = format!(r#"{{"version":1,"id":"l","command":"volume","level":{level}}}"#);
        assert_eq!(answer(line)["error"], wanted, "level {level}");
    }
}

#[test]
fn a_flood_heard_while_the_host_measures_waits_64_deep_and_each_of_those_is_answered_in_turn() {
    let rig = Rig::new();
    rig.write_config(&format!(
        "{}{SLOW}fake_gpu = \"{}\"\n",
        rig.base_config(),
        rig.gpu_file().display()
    ));
    rig.write_fan_speed("0,0");
    let slow = rig.serve_gpu_slowly();
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    app.next_snapshot();
    app.catch_up();

    // The Host takes 5 s to measure the Snapshot that answers c0, and the flood comes meanwhile:
    // 30 000 Commands of 1000 bytes each, 30 MB were the Host to keep them all.
    slow.store(5000, Ordering::SeqCst);
    app.send(r#"{"version":1,"id":"c0","command":"fan_mode","mode":"max"}"#);
    let deadline = Instant::now() + Duration::from_secs(5);
    while slow.load(Ordering::SeqCst) != 0 {
        assert!(Instant::now() < deadline, "the Host never measured for c0");
        std::thread::sleep(Duration::from_millis(5));
    }
    let before = host.peak_memory_kb();
    let flood: Vec<String> = (0..30_000)
        .map(|n| {
            format!(
                "{:<1000}",
                format!(r#"{{"version":1,"id":"f{n}","command":"next"}}"#)
            )
        })
        .collect();
    app.send(&flood.join("\n"));
    let grown = host.peak_memory_kb().saturating_sub(before);
    assert!(
        grown < 10_000,
        "the Host grew by {grown} kB while the flood waited"
    );

    // c0, then the first 64 of the flood, each in a Snapshot of its own, in turn; the rest went
    // past the waiting room and are never answered.
    let mut answered = Vec::new();
    // The first once the Host has measured, then each within a second of the one before.
    let mut within = Duration::from_secs(8);
    while let Some(line) = app.next_line(within) {
        answered.push(
            check_snapshot(&line)["answer"]["id"]
                .as_str()
                .unwrap()
                .to_string(),
        );
        within = Duration::from_secs(1);
    }
    let wanted: Vec<String> = std::iter::once("c0".to_string())
        .chain((0..64).map(|n| format!("f{n}")))
        .collect();
    assert_eq!(answered, wanted);
    assert_eq!(rig.fan_speed(), "100,100");

    // The link lives on, and takes the next Command.
    app.send(r#"{"version":1,"id":"after","command":"fan_mode","mode":"auto"}"#);
    assert_eq!(sent_at_once(&mut app)["answer"]["id"], "after");
}

#[test]
fn over_a_slow_link_answers_wait_their_turn_in_the_host_not_in_its_memory() {
    let rig = rig_with_fans();
    rig.use_fake_factory();
    // A bar feed of 1 MB, so each answer goes out in a Snapshot of more than that.
    let padding = "x".repeat(1 << 20);
    std::fs::write(
        rig.factory_dir().join("feed.json"),
        format!(r#"{{"version":1,"glance":[],"sections":[],"padding":"{padding}"}}"#),
    )
    .unwrap();
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    app.snapshot_where(Duration::from_secs(10), |s| s.get("bar_feed").is_some());
    app.catch_up();
    let before = host.peak_memory_kb();

    // 64 Commands at once, whose 64 MB of answers the app reads at about 2 MB/s for 2 s: a link
    // that keeps moving, but far slower than the Host answers.
    let flood: Vec<String> = (0..64)
        .map(|n| format!(r#"{{"version":1,"id":"f{n}","command":"next"}}"#))
        .collect();
    app.send(&flood.join("\n"));
    let mut answered = Vec::new();
    let slowly = Instant::now() + Duration::from_secs(2);
    while Instant::now() < slowly {
        let line = app
            .next_line(Duration::from_secs(5))
            .expect("the link stalled");
        answered.push(answer_id(&line));
        std::thread::sleep(Duration::from_millis(500));
    }
    let grown = host.peak_memory_kb().saturating_sub(before);
    assert!(
        grown < 16_000,
        "the Host grew by {grown} kB for answers the link had yet to take"
    );

    // Read at full speed from here, every answer comes, each once and in turn, the newest last.
    while let Some(line) = app.next_line(Duration::from_secs(2)) {
        answered.push(answer_id(&line));
    }
    let wanted: Vec<String> = (0..64).map(|n| format!("f{n}")).collect();
    assert_eq!(answered, wanted);
}

/// The id of the answer a Snapshot line carries, read without checking the rest of the line.
fn answer_id(line: &str) -> String {
    let snapshot: Value = serde_json::from_str(line).expect("a Snapshot line is JSON");
    snapshot["answer"]["id"].as_str().unwrap().to_string()
}
