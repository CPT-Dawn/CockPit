//! The Pulse (ADR 0005): while music plays and the tablet can show it, the Host listens to the
//! default output's monitor with `parec` and sends its seventeen numbers beside the Snapshots; at
//! any other time no `parec` runs. A fake `parec` on PATH plays the music.

mod support;

use std::collections::HashMap;
use std::process::Command;
use std::time::{Duration, Instant};

use serde_json::Value;
use zbus::{Connection, Variant};

use support::*;

const PLAYER_PATH: &str = "/org/mpris/MediaPlayer2";
const SOON: Duration = Duration::from_secs(5);
const MONITOR: &str = "alsa_output.fake.HiFi__sink.monitor";
const ZEROS: &str =
    "{\"pulse\":{\"bands\":[0,0,0,0,0,0,0,0],\"kick\":0,\"pan\":[0,0,0,0,0,0,0,0]}}\n";

struct Player {
    status: &'static str,
}

#[zbus::interface(name = "org.mpris.MediaPlayer2.Player")]
impl Player {
    #[zbus(property)]
    fn playback_status(&self) -> String {
        self.status.to_string()
    }

    #[zbus(property)]
    fn metadata(&self) -> HashMap<String, Variant<'static>> {
        HashMap::from([("xesam:title".to_string(), Variant::from("Song A"))])
    }
}

fn player(bus: &Bus, status: &'static str) -> Connection {
    bus.connect(move |builder| {
        builder
            .name("org.mpris.MediaPlayer2.fake")
            .serve_at(PLAYER_PATH, Player { status })
    })
}

/// Plays or pauses the player, which tells the bus.
fn set_status(connection: &Connection, status: &'static str) {
    zbus::block_on(async {
        let iface = connection
            .object_server()
            .interface::<_, Player>(PLAYER_PATH)
            .await
            .unwrap();
        iface.get_mut().await.status = status;
        let player = iface.get().await;
        player
            .playback_status_changed(iface.signal_emitter())
            .await
            .unwrap();
    });
}

/// A PC with an output, its monitor, a mic and music: a 440 Hz tone in the left channel only, whole
/// waves in each piece.
fn rig_with_music() -> Rig {
    let rig = Rig::new();
    rig.write_output("Headphones", "0.40", false);
    rig.write_sources(&[
        (50, "alsa_input.fake.analog-stereo", false),
        (52, MONITOR, false),
        (53, "alsa_output.usb-fake.monitor", false),
    ]);
    let tone: Vec<u8> = (0..4800)
        .flat_map(|i| {
            let turn = std::f32::consts::TAU * 440.0 * i as f32 / 48000.0;
            let [low, high] = ((turn.sin() * 16000.0) as i16).to_le_bytes();
            [low, high, 0, 0]
        })
        .collect();
    rig.write_music(&tone);
    rig
}

fn is_pulse(line: &str) -> bool {
    line.starts_with("{\"pulse\":")
}

/// The next Pulse's line within `within`; the Snapshots before it are checked and passed over.
fn next_pulse(app: &mut App, within: Duration) -> Option<String> {
    let deadline = Instant::now() + within;
    loop {
        let line = app.next_line(deadline.saturating_duration_since(Instant::now()))?;
        if is_pulse(&line) {
            check_pulse(&line);
            return Some(line);
        }
        check_snapshot(&line);
    }
}

/// Checks a Pulse's line against its schema and its exact form.
fn check_pulse(line: &str) -> Value {
    let doc: Value = serde_json::from_str(line).unwrap_or_else(|e| panic!("{e}: {line}"));
    assert!(pulse_schema().is_valid(&doc), "{line}");
    let eight = |member: &str| -> String {
        let numbers = doc["pulse"][member].as_array();
        let numbers = numbers.unwrap_or_else(|| panic!("no {member}: {line}"));
        let texts: Vec<String> = numbers.iter().map(Value::to_string).collect();
        texts.join(",")
    };
    let (bands, kick, pan) = (eight("bands"), &doc["pulse"]["kick"], eight("pan"));
    assert_eq!(
        line,
        format!("{{\"pulse\":{{\"bands\":[{bands}],\"kick\":{kick},\"pan\":[{pan}]}}}}\n")
    );
    doc
}

/// Reads on to the line of zeros that ends the music, then expects no other Pulse and no `parec`.
fn assert_rests(rig: &Rig, app: &mut App) {
    let deadline = Instant::now() + SOON;
    while next_pulse(app, SOON).expect("no line of zeros") != ZEROS {
        assert!(Instant::now() < deadline, "the Pulse never came to rest");
    }
    wait_parecs(rig, 0);
    assert_eq!(next_pulse(app, Duration::from_millis(700)), None);
}

fn wait_parecs(rig: &Rig, count: usize) {
    let deadline = Instant::now() + SOON;
    while rig.parecs().len() != count {
        assert!(Instant::now() < deadline, "{:?} run", rig.parecs());
        std::thread::sleep(Duration::from_millis(10));
    }
}

#[test]
fn music_sends_about_thirty_pulses_a_second_beside_whole_snapshots_and_a_pause_ends_them() {
    let rig = rig_with_music();
    let bus = Bus::start(&rig);
    let music = player(&bus, "Playing");
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();
    let first = app.next_line(SOON).expect("nothing sent");
    check_snapshot(&first);
    next_pulse(&mut app, SOON).expect("no Pulse while music plays");

    let (mut pulses, mut snapshots) = (Vec::new(), 0);
    let end = Instant::now() + Duration::from_secs(3);
    while Instant::now() < end {
        let line = app.next_line(SOON).expect("the Host fell silent");
        if is_pulse(&line) {
            pulses.push(check_pulse(&line));
        } else {
            check_snapshot(&line);
            snapshots += 1;
        }
    }
    // The fake plays a little slower than time.
    assert!((60..=100).contains(&pulses.len()), "{}", pulses.len());
    assert!(snapshots >= 1, "no Snapshot among the Pulses");
    let last = pulses.last().unwrap();
    assert_eq!(last["pulse"]["bands"][3], 255, "{last}");
    assert_eq!(last["pulse"]["bands"][7], 0, "{last}");
    assert_eq!(last["pulse"]["pan"][3], -100, "{last}");

    set_status(&music, "Paused");
    assert_rests(&rig, &mut app);

    set_status(&music, "Playing");
    assert_ne!(next_pulse(&mut app, SOON).expect("no Pulse again"), ZEROS);
    assert_eq!(rig.parecs().len(), 1);
    for call in rig.parec_calls() {
        assert!(call.starts_with(&format!("--device={MONITOR} ")), "{call}");
        assert!(call.contains(" --channels=2 "), "{call}");
    }
}

#[test]
fn nothing_listens_while_the_track_is_paused_or_the_tablet_is_away() {
    let rig = rig_with_music();
    let bus = Bus::start(&rig);
    let music = player(&bus, "Paused");
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();
    app.snapshot_where(SOON, |s| s.get("track").is_some());
    assert_eq!(next_pulse(&mut app, Duration::from_secs(1)), None);

    rig.tablet_absent();
    app.assert_closed(SOON);
    set_status(&music, "Playing");
    std::thread::sleep(Duration::from_secs(1));
    assert_eq!(rig.parec_calls(), Vec::<String>::new());

    rig.tablet_present();
    next_pulse(&mut app, SOON).expect("no Pulse once the tablet is back");
    rig.tablet_absent();
    wait_parecs(&rig, 0);
}

#[test]
fn an_idle_pc_stops_listening_though_the_music_plays_on() {
    let rig = rig_with_music();
    let bus = Bus::start(&rig);
    let _music = player(&bus, "Playing");
    let compositor = rig.compositor();
    let mut cmd = rig.command();
    cmd.env("DBUS_SESSION_BUS_ADDRESS", &bus.address)
        .env("XDG_RUNTIME_DIR", rig.runtime_dir())
        .env("WAYLAND_DISPLAY", WAYLAND_DISPLAY);
    let host = rig.spawn(cmd);
    compositor.wait_notifications(1);
    let mut app = host.app();
    rig.tablet_present();
    next_pulse(&mut app, SOON).expect("no Pulse in use");

    compositor.idle();
    assert_rests(&rig, &mut app);
    compositor.resume();
    next_pulse(&mut app, SOON).expect("no Pulse once back in use");
}

#[test]
fn another_default_output_is_listened_to_in_place_of_the_last() {
    let rig = rig_with_music();
    let bus = Bus::start(&rig);
    let _music = player(&bus, "Playing");
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();
    next_pulse(&mut app, SOON).expect("no Pulse");
    let before = rig.parecs();

    rig.choose_output("alsa_output.usb-fake");
    let deadline = Instant::now() + SOON;
    while rig.parecs().is_empty() || rig.parecs() == before {
        assert!(Instant::now() < deadline, "{:?}", rig.parec_calls());
        std::thread::sleep(Duration::from_millis(10));
    }
    wait_parecs(&rig, 1);
    let calls = rig.parec_calls();
    assert_eq!(calls.len(), 2, "{calls:?}");
    assert!(
        calls[1].starts_with("--device=alsa_output.usb-fake.monitor "),
        "{calls:?}"
    );
}

#[test]
fn listening_to_the_monitor_is_no_recording_and_reads_the_sound_only_when_it_starts() {
    let rig = rig_with_music();
    let bus = Bus::start(&rig);
    let _music = player(&bus, "Playing");
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();
    next_pulse(&mut app, SOON).expect("no Pulse");
    // The stream's start is heard and read, a few times at most.
    std::thread::sleep(Duration::from_secs(1));
    let calls = || rig.wpctl_calls().len() + rig.pactl_calls().len();
    let settled = calls();
    // One read is two wpctl calls and three pactl ones.
    assert!(settled <= 5 * 5, "{settled} calls");

    let end = Instant::now() + Duration::from_secs(2);
    while Instant::now() < end {
        let line = app.next_line(SOON).expect("the Host fell silent");
        if !is_pulse(&line) {
            let mic = &check_snapshot(&line)["sound"]["mic"];
            assert_eq!(mic["recording"], false, "{line}");
        }
    }
    assert_eq!(calls(), settled);
    assert_eq!(rig.parec_calls().len(), 1);
}

/// The Host while music plays and `parec` cannot run: Snapshots come as ever, and it says so once.
fn assert_goes_without(rig: &Rig, mut cmd: Command) {
    let bus = Bus::start(rig);
    let _music = player(&bus, "Playing");
    cmd.env("DBUS_SESSION_BUS_ADDRESS", &bus.address);
    let mut host = rig.spawn(cmd);
    let mut app = host.app();
    rig.tablet_present();
    host.wait_log("no pulse from the music");
    for _ in 0..5 {
        app.next_snapshot();
    }
    let said = host
        .logged()
        .iter()
        .filter(|line| line.contains("pulse"))
        .count();
    assert_eq!(said, 1, "{:?}", host.seen);
}

#[test]
fn a_parec_that_fails_is_tried_again_ever_later_and_logged_once() {
    let rig = rig_with_music();
    rig.set_sound_flag("parec-fail", true);
    assert_goes_without(&rig, rig.command());
    let tries = rig.parec_calls().len();
    assert!((2..=5).contains(&tries), "{tries} tries");
}

#[test]
fn a_parec_that_cannot_start_leaves_the_snapshots_as_they_were() {
    let rig = rig_with_music();
    // The PC's own tools but its parec, which must never be found here.
    std::fs::remove_file(rig.bin().join("parec")).unwrap();
    let tools = rig.dir.path().join("tools");
    std::fs::create_dir(&tools).unwrap();
    for tool in std::fs::read_dir("/usr/bin").unwrap() {
        let tool = tool.unwrap();
        if tool.file_name() != "parec" {
            std::os::unix::fs::symlink(tool.path(), tools.join(tool.file_name())).unwrap();
        }
    }
    let mut cmd = rig.command();
    cmd.env(
        "PATH",
        format!("{}:{}", rig.bin().display(), tools.display()),
    );
    assert_goes_without(&rig, cmd);
}
