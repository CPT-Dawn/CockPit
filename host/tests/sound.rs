//! The default output (spec #52's sound deck): the Host follows PipeWire's default output through
//! one long-lived subscriber, and sets its volume and mute for the app's Commands. The test plays
//! the app on the link the Host dialed, with a fake `wpctl` and `pactl subscribe` on PATH.

mod support;

use std::time::{Duration, Instant};

use serde_json::{Value, json};

use support::*;

/// A cadence long enough that a Snapshot within a second of a Command or a change was sent for it.
const SLOW: &str = "cadence_ms = 60000\n";

fn rig_with_output() -> Rig {
    let rig = Rig::new();
    rig.write_config(&(rig.base_config() + SLOW));
    rig.write_output("Headphones", "0.40", false);
    rig
}

/// The Snapshot that answers the Command `id`, sent within a second, well before the beat. A
/// change the subscriber heard may come just before it, in a Snapshot of its own.
fn answer_to(app: &mut App, id: &str) -> Value {
    app.snapshot_where(Duration::from_secs(1), |s| s["answer"]["id"] == id)
}

/// The Snapshot the Host sends within a second of now, well before its beat.
fn sent_at_once(app: &mut App) -> Value {
    let line = app
        .next_line(Duration::from_secs(1))
        .expect("no Snapshot within a second");
    check_snapshot(&line)
}

/// The Host on `rig`, its link dialled, and its first Snapshot that shows the output, which its
/// subscriber may tell it of just after the link's first Snapshot.
fn linked(rig: &Rig) -> (Host, App, Value) {
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    let first = app.snapshot_where(Duration::from_secs(5), |s| s.get("sound").is_some());
    app.catch_up();
    (host, app, first)
}

#[test]
fn a_volume_command_sets_the_default_output_and_the_snapshot_sent_at_once_shows_it() {
    let rig = rig_with_output();
    let (_host, mut app, first) = linked(&rig);
    assert_eq!(
        first["sound"]["output"],
        json!({ "name": "Headphones", "volume": 0.4, "muted": false })
    );

    app.send(r#"{"version":1,"id":"v1","command":"volume","level":0.65}"#);
    let answered = answer_to(&mut app, "v1");

    assert_eq!(answered["answer"], json!({ "id": "v1", "ok": true }));
    assert_eq!(answered["sound"]["output"]["volume"], 0.65);
    assert!(
        rig.wpctl_calls()
            .iter()
            .any(|call| call.starts_with("set-volume")
                && call.ends_with("@DEFAULT_AUDIO_SINK@ 0.65")),
        "{:?}",
        rig.wpctl_calls()
    );
}

#[test]
fn an_output_mute_command_mutes_and_unmutes_the_default_output() {
    let rig = rig_with_output();
    let (_host, mut app, _) = linked(&rig);

    app.send(r#"{"version":1,"id":"m1","command":"output_mute","muted":true}"#);
    let muted = answer_to(&mut app, "m1");
    assert_eq!(muted["answer"], json!({ "id": "m1", "ok": true }));
    assert_eq!(
        muted["sound"]["output"],
        json!({ "name": "Headphones", "volume": 0.4, "muted": true })
    );

    app.send(r#"{"version":1,"id":"m2","command":"output_mute","muted":false}"#);
    let unmuted = answer_to(&mut app, "m2");
    assert_eq!(unmuted["answer"], json!({ "id": "m2", "ok": true }));
    assert_eq!(unmuted["sound"]["output"]["muted"], false);
    assert_eq!(
        rig.wpctl_calls()
            .into_iter()
            .filter(|call| call.starts_with("set-mute"))
            .collect::<Vec<_>>(),
        [
            "set-mute @DEFAULT_AUDIO_SINK@ 1",
            "set-mute @DEFAULT_AUDIO_SINK@ 0"
        ]
    );
}

#[test]
fn a_level_above_one_is_refused_and_never_set() {
    let rig = rig_with_output();
    let (_host, mut app, _) = linked(&rig);

    for (id, level) in [
        ("v1", "1.01"),
        ("v2", "1.0000000000000001"),
        ("v3", "2"),
        ("v4", "-0.1"),
    ] {
        app.send(&format!(
            r#"{{"version":1,"id":"{id}","command":"volume","level":{level}}}"#
        ));
        let answered = answer_to(&mut app, id);
        assert_eq!(answered["answer"]["ok"], false, "{level} was taken");
        assert_eq!(answered["sound"]["output"]["volume"], 0.4);
    }
    assert!(
        rig.wpctl_calls()
            .iter()
            .all(|call| !call.starts_with("set-")),
        "{:?}",
        rig.wpctl_calls()
    );

    // 1 itself is the loudest, and is taken.
    app.send(r#"{"version":1,"id":"v5","command":"volume","level":1}"#);
    let loudest = answer_to(&mut app, "v5");
    assert_eq!(loudest["answer"], json!({ "id": "v5", "ok": true }));
    assert_eq!(loudest["sound"]["output"]["volume"], 1.0);
}

#[test]
fn a_change_made_on_the_pc_shows_in_the_next_snapshot_with_no_process_run_at_the_beat() {
    let rig = Rig::new();
    // A quick beat, so many beats pass while the test watches.
    rig.write_config(&(rig.base_config() + "cadence_ms = 100\n"));
    rig.write_output("Headphones", "0.40", false);
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    // No catching up at this beat: a Snapshot comes faster than the app could wait for the last.
    app.snapshot_where(Duration::from_secs(5), |s| s.get("sound").is_some());

    // Twenty beats and more with nothing changed: no wpctl, no pactl, and still one subscriber.
    let calls = rig.wpctl_calls().len();
    let reads = rig.pactl_calls().len();
    let probes = rig.pactl_probes();
    let watched = Instant::now() + Duration::from_secs(2);
    let mut beats = 0;
    while Instant::now() < watched {
        if let Some(line) = app.next_line(Duration::from_millis(500)) {
            assert_eq!(check_snapshot(&line)["sound"]["output"]["volume"], 0.4);
            beats += 1;
        }
    }
    assert!(beats >= 10, "only {beats} beats in 2 s");
    assert_eq!(rig.wpctl_calls().len(), calls, "{:?}", rig.wpctl_calls());
    assert_eq!(rig.pactl_calls().len(), reads, "{:?}", rig.pactl_calls());
    assert_eq!(rig.pactl_probes(), probes);
    assert_eq!(rig.subscribers(), 1);

    rig.change_output("Speakers", "0.25", true);
    let changed = app.snapshot_where(Duration::from_secs(1), |s| {
        s["sound"]["output"]["name"] == "Speakers"
    });
    assert_eq!(
        changed["sound"]["output"],
        json!({ "name": "Speakers", "volume": 0.25, "muted": true })
    );
    assert_eq!(rig.subscribers(), 1);
}

#[test]
fn a_change_made_on_the_pc_is_heard_whatever_the_pcs_language() {
    let rig = rig_with_output();
    let mut cmd = rig.command();
    cmd.env("LANG", "de_DE.UTF-8");
    let host = rig.spawn(cmd);
    let mut app = host.app();
    rig.tablet_present();
    app.snapshot_where(Duration::from_secs(5), |s| s.get("sound").is_some());
    app.catch_up();

    rig.change_output("Headphones", "0.90", false);
    let changed = app.snapshot_where(Duration::from_secs(1), |s| {
        s["sound"]["output"]["volume"] == 0.9
    });
    assert_eq!(changed["sound"]["output"]["volume"], 0.9);
}

#[test]
fn a_change_made_on_the_pc_is_sent_at_once_between_beats() {
    let rig = rig_with_output();
    let (_host, mut app, _) = linked(&rig);

    rig.change_output("Headphones", "0.90", false);
    assert_eq!(sent_at_once(&mut app)["sound"]["output"]["volume"], 0.9);
}

#[test]
fn of_volume_commands_still_waiting_only_the_latest_is_carried_out() {
    let rig = rig_with_output();
    let (_host, mut app, _) = linked(&rig);
    // The first set takes a while, so the rest arrive while it runs.
    rig.delay_sound_sets(0.3);

    app.send(concat!(
        r#"{"version":1,"id":"v1","command":"volume","level":0.1}"#,
        "\n",
        r#"{"version":1,"id":"m1","command":"output_mute","muted":true}"#,
        "\n",
        r#"{"version":1,"id":"v2","command":"volume","level":0.2}"#,
        "\n",
        r#"{"version":1,"id":"v3","command":"volume","level":0.3}"#,
    ));
    // Each answer once, in its own Snapshot; a change the subscriber hears may send one more
    // before or between them, with no answer yet or repeating the last.
    let mut answers: Vec<Value> = Vec::new();
    while answers
        .last()
        .is_none_or(|last| last["answer"]["id"] != "v3")
    {
        let snapshot = app.snapshot_where(Duration::from_secs(2), |_| true);
        let new = snapshot.get("answer").is_some()
            && answers
                .last()
                .is_none_or(|last| last["answer"] != snapshot["answer"]);
        if new {
            answers.push(snapshot);
        }
    }

    let ids: Vec<&Value> = answers.iter().map(|s| &s["answer"]["id"]).collect();
    assert_eq!(ids, ["v1", "m1", "v3"]);
    assert_eq!(answers[2]["sound"]["output"]["volume"], 0.3);
    assert!(
        answers.iter().all(|s| s["answer"]["ok"] == true),
        "{answers:?}"
    );
    let sets: Vec<String> = rig
        .wpctl_calls()
        .into_iter()
        .filter(|call| call.starts_with("set-volume"))
        .collect();
    assert_eq!(sets.len(), 2, "{sets:?}");
    assert!(
        sets[0].ends_with(" 0.1") && sets[1].ends_with(" 0.3"),
        "{sets:?}"
    );
    // v2 goes unanswered: its drag has moved on.
    app.assert_silent_or(Duration::from_millis(500), |s| s["answer"]["id"] == "v3");
}

#[test]
fn a_set_that_fails_answers_why_and_the_output_stays_as_it_was() {
    let rig = rig_with_output();
    let (_host, mut app, _) = linked(&rig);
    rig.set_sound_flag("fail", true);

    app.send(r#"{"version":1,"id":"v1","command":"volume","level":0.9}"#);
    let answered = answer_to(&mut app, "v1");
    assert_eq!(
        answered["answer"],
        json!({ "id": "v1", "ok": false, "error": "cannot set the volume" })
    );
    assert_eq!(answered["sound"]["output"]["volume"], 0.4);

    app.send(r#"{"version":1,"id":"m1","command":"output_mute","muted":true}"#);
    let answered = answer_to(&mut app, "m1");
    assert_eq!(
        answered["answer"],
        json!({ "id": "m1", "ok": false, "error": "cannot mute the output" })
    );
    assert_eq!(answered["sound"]["output"]["muted"], false);
}

#[test]
fn a_pc_without_a_default_output_sends_no_sound_and_refuses_to_set_one() {
    let rig = Rig::new();
    rig.write_config(&(rig.base_config() + SLOW));
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    let first = app.next_snapshot();
    assert!(first.get("sound").is_none(), "{first}");
    app.catch_up();

    app.send(r#"{"version":1,"id":"v1","command":"volume","level":0.5}"#);
    let answered = answer_to(&mut app, "v1");
    assert_eq!(answered["answer"]["ok"], false);
    assert!(answered.get("sound").is_none(), "{answered}");

    // An output that appears later shows at once.
    rig.change_output("USB Headset", "0.30", false);
    assert_eq!(
        sent_at_once(&mut app)["sound"]["output"]["name"],
        "USB Headset"
    );
}

#[test]
fn a_change_made_before_a_new_subscriber_hears_is_read_once_it_does_however_long_that_takes() {
    let rig = rig_with_output();
    // Longer than a second, the most any fixed grace might allow.
    rig.delay_subscribing(1.5);
    let host = rig.start();
    let deadline = Instant::now() + Duration::from_secs(5);
    while rig.subscribers() == 0 {
        assert!(Instant::now() < deadline, "the Host started no subscriber");
        std::thread::sleep(Duration::from_millis(5));
    }
    // The PC mutes the output while the subscriber cannot hear it yet.
    std::thread::sleep(Duration::from_millis(500));
    rig.change_output("Headphones", "0.40", true);

    let mut app = host.app();
    rig.tablet_present();
    let first = app.snapshot_where(Duration::from_secs(5), |s| s.get("sound").is_some());
    assert_eq!(
        first["sound"]["output"],
        json!({ "name": "Headphones", "volume": 0.4, "muted": true })
    );
    assert_eq!(rig.subscribers(), 1);
}

#[test]
fn a_set_whose_output_cannot_be_read_back_is_not_ok() {
    let rig = rig_with_output();
    let (_host, mut app, _) = linked(&rig);
    rig.set_sound_flag("unreadable", true);

    app.send(r#"{"version":1,"id":"v1","command":"volume","level":0.7}"#);
    let answered = answer_to(&mut app, "v1");
    assert_eq!(
        answered["answer"],
        json!({ "id": "v1", "ok": false, "error": "cannot read the output" })
    );
    assert!(answered.get("sound").is_none(), "{answered}");
}

#[test]
fn a_slow_set_holds_up_neither_the_redial_nor_the_beat() {
    let rig = rig_with_output();
    let (_host, mut app, _) = linked(&rig);
    // Slow, but within the 2 s the Host gives a wpctl call.
    rig.delay_sound_sets(1.8);

    app.send(r#"{"version":1,"id":"v1","command":"volume","level":0.65}"#);
    std::thread::sleep(Duration::from_millis(100));
    app.hang_up();
    let hung_up = Instant::now();
    let first = app.next_snapshot();
    assert!(
        hung_up.elapsed() < Duration::from_millis(1200),
        "the new link came {:?} after the hangup",
        hung_up.elapsed()
    );
    assert!(first.get("answer").is_none(), "{first}");

    // The set ends on its own time: its answer was for the old link, and the output shows it.
    let set = app.snapshot_where(Duration::from_secs(5), |s| {
        s["sound"]["output"]["volume"] == 0.65
    });
    assert!(set.get("answer").is_none(), "{set}");
}

/// A PC with two capture sources, the second muted, and its output's monitor, which is no mic.
fn rig_with_mics() -> Rig {
    let rig = rig_with_output();
    rig.write_sources(&[
        (50, "alsa_input.fake.analog-stereo", false),
        (51, "alsa_input.usb-fake-camera.mono", true),
        (52, "alsa_output.fake.HiFi__sink.monitor", false),
    ]);
    rig
}

#[test]
fn the_mic_reads_muted_only_when_every_capture_source_is() {
    let rig = rig_with_mics();
    let (_host, mut app, first) = linked(&rig);
    // One of two capture sources muted: the owner can still be heard.
    assert_eq!(
        first["sound"]["mic"],
        json!({ "muted": false, "recording": false })
    );

    // Muted on the PC, the last one too: the monitor, which hears no one, does not count.
    rig.change_sources(&[
        (50, "alsa_input.fake.analog-stereo", true),
        (51, "alsa_input.usb-fake-camera.mono", true),
        (52, "alsa_output.fake.HiFi__sink.monitor", false),
    ]);
    let muted = app.snapshot_where(Duration::from_secs(1), |s| {
        s["sound"]["mic"]["muted"] == true
    });
    assert_eq!(muted["sound"]["mic"]["recording"], false);
}

#[test]
fn a_mic_mute_command_mutes_every_capture_source_and_unmutes_them_all() {
    let rig = rig_with_mics();
    let (_host, mut app, _) = linked(&rig);

    app.send(r#"{"version":1,"id":"k1","command":"mic_mute","muted":true}"#);
    let muted = answer_to(&mut app, "k1");
    assert_eq!(muted["answer"], json!({ "id": "k1", "ok": true }));
    assert_eq!(muted["sound"]["mic"]["muted"], true);
    assert!(rig.source_muted("alsa_input.fake.analog-stereo"));
    assert!(rig.source_muted("alsa_input.usb-fake-camera.mono"));
    assert!(
        !rig.source_muted("alsa_output.fake.HiFi__sink.monitor"),
        "a monitor is no mic: {:?}",
        rig.pactl_calls()
    );

    app.send(r#"{"version":1,"id":"k2","command":"mic_mute","muted":false}"#);
    let live = answer_to(&mut app, "k2");
    assert_eq!(live["answer"], json!({ "id": "k2", "ok": true }));
    assert_eq!(live["sound"]["mic"]["muted"], false);
    assert!(!rig.source_muted("alsa_input.fake.analog-stereo"));
    assert!(!rig.source_muted("alsa_input.usb-fake-camera.mono"));
    assert!(
        !rig.pactl_calls()
            .iter()
            .any(|call| call.contains(".monitor") && call.starts_with("set-")),
        "{:?}",
        rig.pactl_calls()
    );
}

#[test]
fn a_capture_stream_turns_recording_true_in_the_next_snapshot() {
    let rig = rig_with_mics();
    let (_host, mut app, _) = linked(&rig);

    // An app records from the mic, whoever unmuted it: sent at once, between beats.
    rig.record_from(&[(80, 50)]);
    let recording = sent_at_once(&mut app);
    assert_eq!(
        recording["sound"]["mic"],
        json!({ "muted": false, "recording": true })
    );

    // A stream from the output's monitor (a screen recorder's) hears no one.
    rig.record_from(&[(81, 52)]);
    assert_eq!(sent_at_once(&mut app)["sound"]["mic"]["recording"], false);

    // Muted, a mic that something records from still reads recording.
    rig.record_from(&[(82, 51)]);
    let muted_source = sent_at_once(&mut app);
    assert_eq!(muted_source["sound"]["mic"]["recording"], true);
}

#[test]
fn a_pc_without_a_capture_source_sends_no_mic_and_refuses_to_mute_one() {
    let rig = rig_with_output();
    rig.write_sources(&[(52, "alsa_output.fake.HiFi__sink.monitor", false)]);
    let (_host, mut app, first) = linked(&rig);
    assert!(first["sound"].get("mic").is_none(), "{first}");

    app.send(r#"{"version":1,"id":"k1","command":"mic_mute","muted":true}"#);
    let answered = answer_to(&mut app, "k1");
    assert_eq!(answered["answer"]["ok"], false);
    assert!(answered["sound"].get("mic").is_none());
    assert!(!rig.source_muted("alsa_output.fake.HiFi__sink.monitor"));
}

#[test]
fn a_mic_mute_that_fails_answers_why_and_the_mic_stays_as_it_was() {
    let rig = rig_with_mics();
    let (_host, mut app, _) = linked(&rig);
    rig.set_sound_flag("fail", true);

    app.send(r#"{"version":1,"id":"k1","command":"mic_mute","muted":true}"#);
    let answered = answer_to(&mut app, "k1");
    assert_eq!(answered["answer"]["ok"], false);
    assert_eq!(answered["answer"]["error"], "cannot mute the mic");
    assert_eq!(answered["sound"]["mic"]["muted"], false);
}
