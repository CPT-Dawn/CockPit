//! Now Playing as a Control: `play_pause`, `next` and `previous` Commands call the matching
//! MPRIS method on the player whose track the Snapshots carry.

mod support;

use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use serde_json::Value;
use zbus::blocking::Connection;
use zbus::zvariant::Value as Variant;

use support::*;

const PLAYER_PATH: &str = "/org/mpris/MediaPlayer2";

/// A cadence long enough that a Snapshot within a second of a Command was sent for it.
const SLOW: &str = "cadence_ms = 60000\n";

/// A media player that notes each PlayPause, Next and Previous it is asked for, and refuses
/// each with an error reply while `refuses` is set, as a player that cannot skip does.
struct Player {
    status: &'static str,
    title: &'static str,
    calls: Arc<Mutex<Vec<&'static str>>>,
    refuses: bool,
}

impl Player {
    fn take(&self, method: &'static str) -> zbus::fdo::Result<()> {
        self.calls.lock().unwrap().push(method);
        if self.refuses {
            return Err(zbus::fdo::Error::NotSupported(format!(
                "{method} is not supported"
            )));
        }
        Ok(())
    }
}

#[zbus::interface(name = "org.mpris.MediaPlayer2.Player")]
impl Player {
    #[zbus(property)]
    fn playback_status(&self) -> String {
        self.status.to_string()
    }

    #[zbus(property)]
    fn metadata(&self) -> HashMap<String, Variant<'static>> {
        HashMap::from([("xesam:title".to_string(), Variant::from(self.title))])
    }

    fn play_pause(&self) -> zbus::fdo::Result<()> {
        self.take("PlayPause")
    }

    fn next(&self) -> zbus::fdo::Result<()> {
        self.take("Next")
    }

    fn previous(&self) -> zbus::fdo::Result<()> {
        self.take("Previous")
    }
}

/// A player named `name` on `bus`, and the calls it has been asked for.
fn player(
    bus: &Bus,
    name: &str,
    status: &'static str,
    title: &'static str,
) -> (Connection, Arc<Mutex<Vec<&'static str>>>) {
    serve_player(bus, name, status, title, false)
}

/// A player as `player` makes one, which refuses every call with an error reply when `refuses`.
fn serve_player(
    bus: &Bus,
    name: &str,
    status: &'static str,
    title: &'static str,
    refuses: bool,
) -> (Connection, Arc<Mutex<Vec<&'static str>>>) {
    let calls = Arc::new(Mutex::new(Vec::new()));
    let connection = zbus::blocking::connection::Builder::address(bus.address.as_str())
        .unwrap()
        .name(format!("org.mpris.MediaPlayer2.{name}"))
        .unwrap()
        .serve_at(
            PLAYER_PATH,
            Player {
                status,
                title,
                calls: calls.clone(),
                refuses,
            },
        )
        .unwrap()
        .build()
        .unwrap();
    (connection, calls)
}

/// The Snapshot the Host sends within a second of now, well before its beat.
fn sent_at_once(app: &mut App) -> Value {
    let line = app
        .next_line(Duration::from_secs(1))
        .expect("no Snapshot within a second of the Command");
    check_snapshot(&line)
}

fn command(id: &str, name: &str) -> String {
    format!(r#"{{"version":1,"id":"{id}","command":"{name}"}}"#)
}

#[test]
fn each_command_calls_its_method_on_the_followed_player_and_is_answered_at_once() {
    let rig = Rig::new();
    rig.write_config(&(rig.base_config() + SLOW));
    let bus = Bus::start(&rig);
    // The paused player sorts first, but the playing one is followed.
    let (_paused, paused_calls) = player(&bus, "aaa", "Paused", "Other Song");
    let (_playing, calls) = player(&bus, "zzz", "Playing", "Song A");
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();
    app.snapshot_where(Duration::from_secs(5), |s| {
        s.get("track").is_some_and(|t| t["title"] == "Song A")
    });
    app.catch_up();

    for (id, name, method) in [
        ("p1", "play_pause", "PlayPause"),
        ("n1", "next", "Next"),
        ("b1", "previous", "Previous"),
    ] {
        app.send(&command(id, name));
        let answered = sent_at_once(&mut app);
        assert_eq!(
            answered["answer"],
            serde_json::json!({ "id": id, "ok": true }),
            "{name}"
        );
        assert_eq!(
            calls.lock().unwrap().last().copied(),
            Some(method),
            "{name}"
        );
    }
    assert_eq!(*calls.lock().unwrap(), ["PlayPause", "Next", "Previous"]);
    assert!(paused_calls.lock().unwrap().is_empty());
}

#[test]
fn a_paused_player_is_followed_and_play_pause_reaches_it() {
    let rig = Rig::new();
    rig.write_config(&(rig.base_config() + SLOW));
    let bus = Bus::start(&rig);
    let (_paused, calls) = player(&bus, "fake", "Paused", "Song A");
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();
    app.snapshot_where(Duration::from_secs(5), |s| s.get("track").is_some());
    app.catch_up();

    app.send(&command("p1", "play_pause"));
    assert_eq!(sent_at_once(&mut app)["answer"]["ok"], true);
    assert_eq!(*calls.lock().unwrap(), ["PlayPause"]);
}

#[test]
fn with_no_player_followed_the_answer_is_not_ok_and_nothing_is_called() {
    let rig = Rig::new();
    rig.write_config(&(rig.base_config() + SLOW));
    let bus = Bus::start(&rig);
    // A stopped player shows no track, so none is followed.
    let (_stopped, calls) = player(&bus, "fake", "Stopped", "Song A");
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();
    let first = app.next_snapshot();
    assert!(first.get("track").is_none(), "{first}");
    app.catch_up();

    for (id, name) in [("p1", "play_pause"), ("n1", "next"), ("b1", "previous")] {
        app.send(&command(id, name));
        let answer = &sent_at_once(&mut app)["answer"];
        assert_eq!(answer["id"], id, "{name} got {answer}");
        assert_eq!(answer["ok"], false, "{name} got {answer}");
        assert_eq!(answer["error"], "nothing playing", "{name} got {answer}");
    }
    // Nothing to wait for: a while with no call proves none comes, late or not.
    std::thread::sleep(Duration::from_millis(200));
    assert!(calls.lock().unwrap().is_empty());
}

#[test]
fn a_player_that_answers_with_an_error_is_said_to_refuse_not_to_be_silent() {
    let rig = Rig::new();
    rig.write_config(&(rig.base_config() + SLOW));
    let bus = Bus::start(&rig);
    let (_playing, calls) = serve_player(&bus, "fake", "Playing", "Song A", true);
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();
    app.snapshot_where(Duration::from_secs(5), |s| s.get("track").is_some());
    app.catch_up();

    app.send(&command("n1", "next"));
    assert_eq!(
        sent_at_once(&mut app)["answer"],
        serde_json::json!({ "id": "n1", "ok": false, "error": "the player refused" })
    );
    assert_eq!(*calls.lock().unwrap(), ["Next"]);
}

#[test]
fn without_a_session_bus_the_answer_is_not_ok() {
    let rig = Rig::new();
    rig.write_config(&(rig.base_config() + SLOW));
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    app.next_snapshot();
    app.catch_up();

    app.send(&command("n1", "next"));
    assert_eq!(
        sent_at_once(&mut app)["answer"],
        serde_json::json!({ "id": "n1", "ok": false, "error": "nothing playing" })
    );
}
