//! The playing track: the Host follows MPRIS players on the session bus.

mod support;

use std::collections::HashMap;
use std::time::Duration;

use serde_json::{Value, json};
use zbus::blocking::Connection;
use zbus::zvariant::Value as Variant;

use support::*;

const PLAYER_PATH: &str = "/org/mpris/MediaPlayer2";

/// A media player as MPRIS shows it: only the Player interface's status and metadata.
struct Player {
    status: &'static str,
    title: &'static str,
    artists: Vec<&'static str>,
    album: Option<&'static str>,
    /// Answers every question late, as a hung player does.
    slow: bool,
}

impl Player {
    fn answer(&self) {
        if self.slow {
            std::thread::sleep(Duration::from_secs(3));
        }
    }
}

#[zbus::interface(name = "org.mpris.MediaPlayer2.Player")]
impl Player {
    #[zbus(property)]
    fn playback_status(&self) -> String {
        self.answer();
        self.status.to_string()
    }

    #[zbus(property)]
    fn metadata(&self) -> HashMap<String, Variant<'static>> {
        self.answer();
        let mut metadata = HashMap::new();
        metadata.insert("xesam:title".to_string(), Variant::from(self.title));
        metadata.insert(
            "xesam:artist".to_string(),
            Variant::from(self.artists.clone()),
        );
        if let Some(album) = self.album {
            metadata.insert("xesam:album".to_string(), Variant::from(album));
        }
        metadata.insert("mpris:length".to_string(), Variant::from(215_000_000i64));
        metadata
    }
}

/// A plain connection to the test bus.
trait SessionAt {
    fn session_at(bus: &Bus) -> Connection;
}

impl SessionAt for Connection {
    fn session_at(bus: &Bus) -> Connection {
        zbus::blocking::connection::Builder::address(bus.address.as_str())
            .unwrap()
            .build()
            .unwrap()
    }
}

fn player(bus: &Bus, name: &str, player: Player) -> Connection {
    zbus::blocking::connection::Builder::address(bus.address.as_str())
        .unwrap()
        .name(format!("org.mpris.MediaPlayer2.{name}"))
        .unwrap()
        .serve_at(PLAYER_PATH, player)
        .unwrap()
        .build()
        .unwrap()
}

/// Changes the player as `change` says and tells the bus, as a player does on a new track.
fn change(connection: &Connection, change: impl FnOnce(&mut Player)) {
    let iface = connection
        .object_server()
        .interface::<_, Player>(PLAYER_PATH)
        .unwrap();
    change(&mut iface.get_mut());
    let player = iface.get();
    zbus::block_on(async {
        player
            .metadata_changed(iface.signal_emitter())
            .await
            .unwrap();
        player
            .playback_status_changed(iface.signal_emitter())
            .await
            .unwrap();
    });
}

fn song_a() -> Player {
    Player {
        status: "Playing",
        title: "Song A",
        artists: vec!["Artist One", "Artist Two"],
        album: Some("Album A"),
        slow: false,
    }
}

fn title(snapshot: &Value) -> Option<&str> {
    snapshot.get("track")?["title"].as_str()
}

const SOON: Duration = Duration::from_secs(5);

#[test]
fn sends_the_playing_track_and_each_change_to_it() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    let music = player(&bus, "fake", song_a());
    let host = rig.start_on(&bus);
    let mut app = host.connect();
    rig.tablet_present();

    let snapshot = app.snapshot_where(SOON, |s| s.get("track").is_some());
    assert_eq!(
        snapshot["track"],
        json!({"title": "Song A", "artists": ["Artist One", "Artist Two"], "album": "Album A", "playing": true})
    );

    change(&music, |p| {
        p.title = "Song B";
        p.artists = vec!["Artist Three"];
        p.album = None;
    });
    let snapshot = app.snapshot_where(SOON, |s| title(s) == Some("Song B"));
    assert_eq!(
        snapshot["track"],
        json!({"title": "Song B", "artists": ["Artist Three"], "playing": true})
    );

    change(&music, |p| p.status = "Paused");
    let snapshot = app.snapshot_where(SOON, |s| s["track"]["playing"] == false);
    assert_eq!(title(&snapshot), Some("Song B"));
}

#[test]
fn a_track_change_reaches_the_next_snapshot() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    let music = player(&bus, "fake", song_a());
    let host = rig.start_on(&bus);
    let mut app = host.connect();
    rig.tablet_present();
    app.snapshot_where(SOON, |s| title(s) == Some("Song A"));

    change(&music, |p| p.title = "Song B");
    std::thread::sleep(Duration::from_millis(300));
    app.drain(Duration::from_millis(50));

    assert_eq!(title(&app.next_snapshot()), Some("Song B"));
}

#[test]
fn a_slow_player_does_not_hold_back_another_players_change() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    let music = player(&bus, "fake", song_a());
    let hung = player(
        &bus,
        "hung",
        Player {
            status: "Paused",
            title: "Hung Song",
            ..song_a()
        },
    );
    let host = rig.start_on(&bus);
    let mut app = host.connect();
    rig.tablet_present();
    app.snapshot_where(SOON, |s| title(s) == Some("Song A"));
    hung.object_server()
        .interface::<_, Player>(PLAYER_PATH)
        .unwrap()
        .get_mut()
        .slow = true;

    // A player that says its track changed without saying to what must be asked, slowly.
    hung.emit_signal(
        None::<()>,
        PLAYER_PATH,
        "org.freedesktop.DBus.Properties",
        "PropertiesChanged",
        &(
            "org.mpris.MediaPlayer2.Player",
            HashMap::<String, Variant>::new(),
            vec!["Metadata"],
        ),
    )
    .unwrap();
    change(&music, |p| p.title = "Song B");
    assert_next_title(&mut app, "Song B");

    // So must a player that appears.
    let _late = player(
        &bus,
        "late",
        Player {
            status: "Paused",
            slow: true,
            ..song_a()
        },
    );
    change(&music, |p| p.title = "Song C");
    assert_next_title(&mut app, "Song C");
}

/// Asserts that the Snapshot after a change, given a moment to arrive, shows `expected`.
fn assert_next_title(app: &mut Client, expected: &str) {
    std::thread::sleep(Duration::from_millis(300));
    app.drain(Duration::from_millis(50));
    assert_eq!(title(&app.next_snapshot()), Some(expected));
}

#[test]
fn takes_word_of_a_player_quitting_only_from_the_bus() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    let music = player(&bus, "fake", song_a());
    let host = rig.start_on(&bus);
    let mut app = host.connect();
    rig.tablet_present();
    app.snapshot_where(SOON, |s| title(s) == Some("Song A"));

    let impostor = Connection::session_at(&bus);
    let owner = music.unique_name().unwrap().to_string();
    impostor
        .emit_signal(
            None::<()>,
            "/org/freedesktop/DBus",
            "org.freedesktop.DBus",
            "NameOwnerChanged",
            &("org.mpris.MediaPlayer2.fake", owner.as_str(), ""),
        )
        .unwrap();
    std::thread::sleep(Duration::from_millis(300));
    app.drain(Duration::from_millis(50));

    for _ in 0..2 {
        assert_eq!(title(&app.next_snapshot()), Some("Song A"));
    }
}

#[test]
fn sends_no_track_without_a_player_or_once_it_quits() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    let host = rig.start_on(&bus);
    let mut app = host.connect();
    rig.tablet_present();

    for _ in 0..2 {
        let snapshot = app.next_snapshot();
        assert!(snapshot.get("track").is_none(), "{snapshot}");
    }

    let music = player(&bus, "fake", song_a());
    app.snapshot_where(SOON, |s| title(s) == Some("Song A"));
    drop(music);
    app.snapshot_where(SOON, |s| s.get("track").is_none());
}

#[test]
fn prefers_a_playing_player_to_a_paused_one_and_ignores_a_stopped_one() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    let _stopped = player(
        &bus,
        "aaa_stopped",
        Player {
            status: "Stopped",
            ..song_a()
        },
    );
    let paused = player(
        &bus,
        "bbb_paused",
        Player {
            status: "Paused",
            title: "Paused Song",
            ..song_a()
        },
    );
    let host = rig.start_on(&bus);
    let mut app = host.connect();
    rig.tablet_present();
    let snapshot = app.snapshot_where(SOON, |s| s.get("track").is_some());
    assert_eq!(title(&snapshot), Some("Paused Song"));
    assert_eq!(snapshot["track"]["playing"], false);

    let _playing = player(
        &bus,
        "ccc_playing",
        Player {
            title: "Playing Song",
            ..song_a()
        },
    );
    app.snapshot_where(SOON, |s| title(s) == Some("Playing Song"));

    change(&paused, |p| p.status = "Stopped");
    let snapshot = app.next_snapshot();
    assert_eq!(title(&snapshot), Some("Playing Song"));
}
