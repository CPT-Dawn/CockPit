//! The playing track: the Host follows MPRIS players on the session bus.

mod support;

use std::collections::HashMap;
use std::sync::atomic::{AtomicU32, Ordering};
use std::sync::mpsc::{self, Receiver};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use serde_json::{Value, json};
use zbus::Message;
use zbus::blocking::Connection;
use zbus::zvariant::Value as Variant;

use support::*;

const PLAYER_PATH: &str = "/org/mpris/MediaPlayer2";

/// A media player as MPRIS shows it: only the Player interface's status, metadata, position and
/// rate.
struct Player {
    status: &'static str,
    title: &'static str,
    artists: Vec<&'static str>,
    album: Option<&'static str>,
    /// How long it takes to answer each question; a hung player takes longer than the Host waits.
    delay: Duration,
    /// Where it was in its track, in µs, at `since`; None for a player that has no Position.
    position: Option<i64>,
    since: Instant,
    /// The rate it says it plays at.
    rate: f64,
    /// How fast its position really moves while playing: its rate, unless it drifts.
    pace: f64,
    /// Its track's `mpris:length` in µs; None leaves it out, as a live stream may.
    length: Option<i64>,
    /// How often it has been asked for its metadata, its position and its rate.
    metadata_reads: AtomicU32,
    position_reads: AtomicU32,
    rate_reads: AtomicU32,
}

impl Player {
    fn answer(&self) {
        std::thread::sleep(self.delay);
    }

    /// Where it is now, in µs.
    fn now_at(&self) -> Option<i64> {
        let moved = if self.status == "Playing" {
            (self.since.elapsed().as_micros() as f64 * self.pace) as i64
        } else {
            0
        };
        Some(self.position? + moved)
    }

    /// Holds its position where it is now, so a change of status or rate goes on from there.
    fn settle(&mut self) {
        self.position = self.now_at();
        self.since = Instant::now();
    }
}

/// Longer than the Host waits for an answer.
const HUNG: Duration = Duration::from_secs(3);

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
        self.metadata_reads.fetch_add(1, Ordering::SeqCst);
        let mut metadata = HashMap::new();
        metadata.insert("xesam:title".to_string(), Variant::from(self.title));
        metadata.insert(
            "xesam:artist".to_string(),
            Variant::from(self.artists.clone()),
        );
        if let Some(album) = self.album {
            metadata.insert("xesam:album".to_string(), Variant::from(album));
        }
        if let Some(length) = self.length {
            metadata.insert("mpris:length".to_string(), Variant::from(length));
        }
        metadata
    }

    #[zbus(property)]
    fn position(&self) -> zbus::fdo::Result<i64> {
        self.answer();
        self.position_reads.fetch_add(1, Ordering::SeqCst);
        self.now_at()
            .ok_or_else(|| zbus::fdo::Error::NotSupported("no position here".into()))
    }

    #[zbus(property)]
    fn rate(&self) -> f64 {
        self.answer();
        self.rate_reads.fetch_add(1, Ordering::SeqCst);
        self.rate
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
    iface.get_mut().settle();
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
        delay: Duration::ZERO,
        position: Some(30_000_000),
        since: Instant::now(),
        rate: 1.0,
        pace: 1.0,
        length: Some(215_000_000),
        metadata_reads: AtomicU32::new(0),
        position_reads: AtomicU32::new(0),
        rate_reads: AtomicU32::new(0),
    }
}

/// The track as a listing: what plays, less where it has got to and its colours (see tests/art.rs).
fn listing(track: &Value) -> Value {
    let mut track = track.clone();
    if let Some(fields) = track.as_object_mut() {
        for playback in ["position_ms", "length_ms", "rate", "colours"] {
            fields.remove(playback);
        }
    }
    track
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
    let mut app = host.app();
    rig.tablet_present();

    let snapshot = app.snapshot_where(SOON, |s| s.get("track").is_some());
    assert_eq!(
        listing(&snapshot["track"]),
        json!({"title": "Song A", "artists": ["Artist One", "Artist Two"], "album": "Album A", "playing": true})
    );

    change(&music, |p| {
        p.title = "Song B";
        p.artists = vec!["Artist Three"];
        p.album = None;
    });
    let snapshot = app.snapshot_where(SOON, |s| title(s) == Some("Song B"));
    assert_eq!(
        listing(&snapshot["track"]),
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
    let mut app = host.app();
    rig.tablet_present();
    app.snapshot_where(SOON, |s| title(s) == Some("Song A"));

    change(&music, |p| p.title = "Song B");

    app.snapshot_where(SOON, |s| title(s) == Some("Song B"));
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
    let mut app = host.app();
    rig.tablet_present();
    app.snapshot_where(SOON, |s| title(s) == Some("Song A"));
    hung.object_server()
        .interface::<_, Player>(PLAYER_PATH)
        .unwrap()
        .get_mut()
        .delay = HUNG;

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
            delay: HUNG,
            ..song_a()
        },
    );
    change(&music, |p| p.title = "Song C");
    assert_next_title(&mut app, "Song C");
}

/// Tells the bus the player's track changed without saying to what, so it must be asked.
fn invalidate(connection: &Connection) {
    connection
        .emit_signal(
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
}

/// The number of threads the process `pid` runs.
fn threads(pid: u32) -> usize {
    let status = std::fs::read_to_string(format!("/proc/{pid}/status")).unwrap();
    status
        .lines()
        .find_map(|line| line.strip_prefix("Threads:"))
        .unwrap()
        .trim()
        .parse()
        .unwrap()
}

#[test]
fn a_player_that_keeps_invalidating_is_asked_one_question_at_a_time() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    let music = player(
        &bus,
        "fake",
        Player {
            delay: Duration::from_millis(100),
            ..song_a()
        },
    );
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();
    app.snapshot_where(SOON, |s| title(s) == Some("Song A"));
    let pid = host.child.id();
    let before = threads(pid);

    let flood = std::thread::scope(|scope| {
        let flooding = scope.spawn(|| {
            for _ in 0..1000 {
                invalidate(&music);
                std::thread::sleep(Duration::from_millis(1));
            }
            // The last word: a new track, told only as another invalidation.
            music
                .object_server()
                .interface::<_, Player>(PLAYER_PATH)
                .unwrap()
                .get_mut()
                .title = "Song Z";
            invalidate(&music);
        });
        let mut most = before;
        while !flooding.is_finished() {
            most = most.max(threads(pid));
            std::thread::sleep(Duration::from_millis(10));
        }
        most
    });

    // One question in flight, with room for the Host's own short-lived threads; a thread per
    // invalidation would be hundreds.
    assert!(
        flood <= before + 4,
        "the Host went from {before} threads to {flood} under a flood of invalidations"
    );
    app.snapshot_where(SOON, |s| title(s) == Some("Song Z"));
}

/// A player's Metadata, as the Host reads it, with only a title.
fn metadata_titled(title: &str) -> Variant<'static> {
    let mut metadata = HashMap::new();
    metadata.insert("xesam:title".to_string(), Variant::from(title.to_string()));
    Variant::from(metadata)
}

const NAME: &str = "org.mpris.MediaPlayer2.fake";

/// What a hand-answered player says when asked: its status, then its title.
type Says = Arc<Mutex<(&'static str, &'static str)>>;

/// A player that answers by hand, on a plain connection that holds no name yet: it holds back
/// its first track's answer, which it hands over to be replied to, and answers every other
/// question at once with what the test has it say.
fn hand_player(bus: &Bus) -> (Connection, Says, Receiver<Message>) {
    let music = Connection::session_at(bus);
    let calls = zbus::blocking::MessageIterator::from(&music);
    let says: Says = Arc::new(Mutex::new(("Playing", "Old Song")));
    let (held_tx, held) = mpsc::channel();
    let (answering, said) = (music.clone(), says.clone());
    std::thread::spawn(move || {
        let mut held_tx = Some(held_tx);
        for call in calls.flatten() {
            let header = call.header();
            if header.member().map(|m| m.as_str()) != Some("Get") {
                continue;
            }
            let Ok((_, property)) = call.body().deserialize::<(String, String)>() else {
                continue;
            };
            let answer = match property.as_str() {
                "PlaybackStatus" => Variant::from(said.lock().unwrap().0),
                _ => match held_tx.take() {
                    Some(tx) => {
                        let _ = tx.send(call.clone());
                        continue;
                    }
                    None => metadata_titled(said.lock().unwrap().1),
                },
            };
            let _ = answering.reply(&header, &answer);
        }
    });
    (music, says, held)
}

#[test]
fn a_status_signal_before_the_first_answer_keeps_the_track_it_brings() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();
    let (music, says, held) = hand_player(&bus);
    music.request_name(NAME).unwrap();
    let first_question = held.recv_timeout(SOON).unwrap();

    // The player pauses while the Host waits on its track.
    says.lock().unwrap().0 = "Paused";
    let mut paused = HashMap::new();
    paused.insert("PlaybackStatus".to_string(), Variant::from("Paused"));
    music
        .emit_signal(
            None::<()>,
            PLAYER_PATH,
            "org.freedesktop.DBus.Properties",
            "PropertiesChanged",
            &(
                "org.mpris.MediaPlayer2.Player",
                paused,
                Vec::<String>::new(),
            ),
        )
        .unwrap();
    // Sent before the reply on the same connection, so the Host takes it first: an answer waits
    // until every message received ahead of its reply has reached the watcher.
    music
        .reply(&first_question.header(), &metadata_titled("Old Song"))
        .unwrap();

    let snapshot = app.snapshot_where(SOON, |s| s.get("track").is_some());
    let track = &snapshot["track"];
    // Its colours may be in by now or not: what counts is the track and its status.
    assert_eq!(title(&snapshot), Some("Old Song"), "{track}");
    assert_eq!(track["playing"], false, "{track}");
    assert!(track.get("position_ms").is_none(), "{track}");
}

/// Reads every Snapshot until one shows `wanted`, for at most `SOON`, and returns the title of
/// each one read, so a stale track that showed only for a moment is still seen.
fn titles_until(app: &mut App, wanted: &str) -> Vec<Option<String>> {
    let deadline = std::time::Instant::now() + SOON;
    let mut seen = Vec::new();
    loop {
        let snapshot = app.next_snapshot();
        seen.push(title(&snapshot).map(str::to_string));
        if title(&snapshot) == Some(wanted) {
            return seen;
        }
        assert!(
            std::time::Instant::now() < deadline,
            "no {wanted} within {SOON:?}; saw {seen:?}"
        );
    }
}

/// Asserts that each of the next few Snapshots shows `expected`.
fn assert_stays(app: &mut App, expected: &str) {
    for _ in 0..3 {
        assert_eq!(title(&app.next_snapshot()), Some(expected));
    }
}

#[test]
fn an_answer_from_before_a_player_took_its_name_again_does_not_overwrite_the_track() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();
    let (music, says, held) = hand_player(&bus);
    music.request_name(NAME).unwrap();
    let first_question = held.recv_timeout(SOON).unwrap();

    // While the Host waits on the old track, the player drops its name, moves on and takes it again.
    music.release_name(NAME).unwrap();
    says.lock().unwrap().1 = "New Song";
    music.request_name(NAME).unwrap();
    // The bus told the Host the name moved before it answered the request, so ahead of this
    // reply: the answer waits until all received before it has reached the watcher.
    music
        .reply(&first_question.header(), &metadata_titled("Old Song"))
        .unwrap();

    let seen = titles_until(&mut app, "New Song");
    assert!(
        !seen.contains(&Some("Old Song".to_string())),
        "the old answer showed: {seen:?}"
    );
    assert_stays(&mut app, "New Song");
}

#[test]
fn an_answer_from_before_a_newer_signalled_track_does_not_overwrite_it() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();
    let (music, says, held) = hand_player(&bus);
    music.request_name(NAME).unwrap();
    let first_question = held.recv_timeout(SOON).unwrap();

    // While the Host waits on the old track, the player takes its name again and says what it
    // now plays.
    music.release_name(NAME).unwrap();
    says.lock().unwrap().1 = "New Song";
    music.request_name(NAME).unwrap();
    let mut now = HashMap::new();
    now.insert("PlaybackStatus".to_string(), Variant::from("Playing"));
    now.insert("Metadata".to_string(), metadata_titled("New Song"));
    music
        .emit_signal(
            None::<()>,
            PLAYER_PATH,
            "org.freedesktop.DBus.Properties",
            "PropertiesChanged",
            &("org.mpris.MediaPlayer2.Player", now, Vec::<String>::new()),
        )
        .unwrap();
    titles_until(&mut app, "New Song");

    music
        .reply(&first_question.header(), &metadata_titled("Old Song"))
        .unwrap();
    assert_stays(&mut app, "New Song");
}

/// Asserts that a Snapshot shows `expected` well before a hung player would have answered.
fn assert_next_title(app: &mut App, expected: &str) {
    app.snapshot_where(HUNG / 2, |s| title(s) == Some(expected));
}

/// Waits until `done` holds, for at most `SOON`, checking what the test can see.
fn wait_until(what: &str, done: impl Fn() -> bool) {
    let deadline = Instant::now() + SOON;
    while !done() {
        assert!(Instant::now() < deadline, "{what} within {SOON:?}");
        std::thread::sleep(Duration::from_millis(10));
    }
}

#[test]
fn takes_word_of_a_player_quitting_only_from_the_bus() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    let music = player(&bus, "fake", song_a());
    let host = rig.start_on(&bus);
    let mut app = host.app();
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

    // The player then moves on: had the Host taken the forged word, it would follow no player
    // and never see Song B, whichever of the two signals it took first.
    change(&music, |p| p.title = "Song B");
    let seen = titles_until(&mut app, "Song B");
    assert!(!seen.contains(&None), "the forged quit was taken: {seen:?}");
    assert_stays(&mut app, "Song B");
}

#[test]
fn sends_no_track_without_a_player_or_once_it_quits() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    let host = rig.start_on(&bus);
    let mut app = host.app();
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
    let mut app = host.app();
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

#[test]
fn every_host_a_test_starts_has_a_private_session_bus_or_none() {
    let rig = Rig::new();
    let private = format!("unix:path={}", rig.dir.path().display());
    for command in [rig.command(), rig.bare_command()] {
        // Without an address of its own, the Host would find the PC's bus and its players.
        let address = command
            .get_envs()
            .find(|(name, _)| *name == "DBUS_SESSION_BUS_ADDRESS")
            .and_then(|(_, value)| value)
            .map(|value| value.to_string_lossy().into_owned());
        assert!(
            address.as_ref().is_some_and(|a| a.starts_with(&private)),
            "the Host's session bus is {address:?}"
        );
    }
}

/// The Host's time of `snapshot`, in ms since the epoch.
fn generated_ms(snapshot: &Value) -> i64 {
    snapshot["generated_at"]
        .as_str()
        .unwrap()
        .parse::<jiff::Timestamp>()
        .unwrap()
        .as_millisecond()
}

fn position_ms(snapshot: &Value) -> Option<i64> {
    snapshot["track"].get("position_ms")?.as_i64()
}

#[test]
fn relays_the_position_length_and_rate_true_at_each_snapshots_time() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    let set = Instant::now();
    let music = player(
        &bus,
        "fake",
        Player {
            rate: 1.5,
            pace: 1.5,
            ..song_a()
        },
    );
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();

    let first = app.snapshot_where(SOON, |s| position_ms(s).is_some());
    let track = &first["track"];
    assert_eq!(track["length_ms"], 215_000, "{track}");
    assert_eq!(track["rate"], 1.5, "{track}");
    let at = position_ms(&first).unwrap();
    let most = 30_000 + (set.elapsed().as_millis() as f64 * 1.5) as i64;
    assert!((30_000..=most).contains(&at), "{at} ms, not 30000..={most}");

    // Each Snapshot's position is where the player is at its own generated time, not where it
    // was when the Host last asked, up to a beat before.
    for _ in 0..3 {
        let snapshot = app.next_snapshot();
        let player_ms = music
            .object_server()
            .interface::<_, Player>(PLAYER_PATH)
            .unwrap()
            .get()
            .now_at()
            .unwrap()
            / 1000;
        let sent = position_ms(&snapshot).unwrap();
        assert!(
            (player_ms - 150..=player_ms).contains(&sent),
            "sent {sent} ms; the player is at {player_ms} ms as it arrives"
        );
    }
}

#[test]
fn a_paused_players_position_holds() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    let _music = player(
        &bus,
        "fake",
        Player {
            status: "Paused",
            ..song_a()
        },
    );
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();

    app.snapshot_where(SOON, |s| position_ms(s).is_some());
    for _ in 0..2 {
        let snapshot = app.next_snapshot();
        assert_eq!(position_ms(&snapshot), Some(30_000), "{snapshot}");
        assert_eq!(snapshot["track"]["playing"], false);
    }
}

/// Moves the player to `to` µs and tells the bus, as a player does when the user seeks.
fn seek(connection: &Connection, to: i64) {
    let iface = connection
        .object_server()
        .interface::<_, Player>(PLAYER_PATH)
        .unwrap();
    let mut player = iface.get_mut();
    player.position = Some(to);
    player.since = Instant::now();
    drop(player);
    connection
        .emit_signal(
            None::<()>,
            PLAYER_PATH,
            "org.mpris.MediaPlayer2.Player",
            "Seeked",
            &(to,),
        )
        .unwrap();
}

#[test]
fn a_seek_reaches_the_next_snapshot() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    let music = player(
        &bus,
        "fake",
        Player {
            status: "Paused",
            ..song_a()
        },
    );
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();
    app.snapshot_where(SOON, |s| position_ms(s) == Some(30_000));

    seek(&music, 100_000_000);

    app.snapshot_where(SOON, |s| position_ms(s) == Some(100_000));
}

#[test]
fn a_playing_players_position_is_read_again_at_each_beat() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    // A player that says it plays but whose position stands still, as one that buffers does:
    // the Host, left to run its own clock on, would drift a second further off each second.
    let _music = player(
        &bus,
        "fake",
        Player {
            pace: 0.0,
            ..song_a()
        },
    );
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();
    let first = app.snapshot_where(SOON, |s| position_ms(s).is_some());

    // Some beats on, the Host has asked again and is at most about a beat off.
    let later = app.snapshot_where(Duration::from_secs(10), |s| {
        generated_ms(s) >= generated_ms(&first) + 6_000
    });
    let at = position_ms(&later).unwrap();
    assert!(
        (30_000..=33_000).contains(&at),
        "the Host still runs its own clock: {at} ms, the player stands at 30000"
    );
}

#[test]
fn a_live_stream_sends_its_position_but_no_length() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    let music = player(
        &bus,
        "fake",
        Player {
            length: None,
            ..song_a()
        },
    );
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();

    let snapshot = app.snapshot_where(SOON, |s| position_ms(s).is_some());
    assert!(snapshot["track"].get("length_ms").is_none(), "{snapshot}");
    assert_eq!(snapshot["track"]["rate"], 1.0);

    // A length of 0 is a live stream's too; one under a millisecond is a recording's, as short
    // as a Snapshot can carry.
    for (name, length, length_ms) in [("Radio", 0, None), ("Blip", 999, Some(1))] {
        change(&music, |p| {
            p.title = name;
            p.length = Some(length);
        });
        let snapshot =
            app.snapshot_where(SOON, |s| title(s) == Some(name) && position_ms(s).is_some());
        assert_eq!(
            snapshot["track"].get("length_ms").and_then(Value::as_i64),
            length_ms,
            "{snapshot}"
        );
    }
}

#[test]
fn a_new_tracks_position_is_sent_only_once_the_player_has_said_it() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    let music = player(&bus, "fake", song_a());
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();
    app.snapshot_where(SOON, |s| position_ms(s).is_some());

    // A new track that starts where the listener left it, told by a player slow to answer.
    change(&music, |p| {
        p.title = "Song B";
        p.position = Some(180_000_000);
        p.delay = Duration::from_millis(300);
    });
    let deadline = Instant::now() + SOON;
    loop {
        let snapshot = app.next_snapshot();
        if title(&snapshot) == Some("Song B") {
            match position_ms(&snapshot) {
                None => {}
                Some(at) if at >= 180_000 => break,
                Some(at) => panic!("Song B went out at {at} ms before its player said where"),
            }
        }
        assert!(Instant::now() < deadline, "Song B never got its position");
    }
}

/// Reads the next Snapshot, which must be the beat's, so that the next one after it is a full
/// cadence away unless there is news.
fn after_a_beat(app: &mut App) {
    app.drain(Duration::from_millis(50));
    app.next_snapshot();
}

#[test]
fn a_seek_however_short_is_news() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    let music = player(
        &bus,
        "fake",
        Player {
            status: "Paused",
            ..song_a()
        },
    );
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();
    app.snapshot_where(SOON, |s| position_ms(s) == Some(30_000));
    after_a_beat(&mut app);

    seek(&music, 30_400_000);
    let line = app
        .next_line(Duration::from_millis(1_000))
        .expect("the seek waited for the beat");
    assert_eq!(position_ms(&check_snapshot(&line)), Some(30_400));
}

#[test]
fn each_beat_asks_only_the_followed_player_and_only_where_it_is() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    let followed = player(&bus, "aaa_followed", song_a());
    let other = player(
        &bus,
        "bbb_other",
        Player {
            title: "Other Song",
            ..song_a()
        },
    );
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();
    app.snapshot_where(SOON, |s| {
        title(s) == Some("Song A") && position_ms(s).is_some()
    });
    let reads = |connection: &Connection| {
        let iface = connection
            .object_server()
            .interface::<_, Player>(PLAYER_PATH)
            .unwrap();
        let player = iface.get();
        (
            player.metadata_reads.load(Ordering::SeqCst),
            player.position_reads.load(Ordering::SeqCst),
            player.rate_reads.load(Ordering::SeqCst),
        )
    };
    let (followed_before, other_before) = (reads(&followed), reads(&other));

    for _ in 0..3 {
        after_a_beat(&mut app);
    }
    wait_until(
        "the followed player's position was not read twice more over three beats",
        || reads(&followed).1 >= followed_before.1 + 2,
    );

    let (followed_after, other_after) = (reads(&followed), reads(&other));
    assert!(
        followed_after.1 >= followed_before.1 + 2,
        "the followed player's position was read {} times more over three beats",
        followed_after.1 - followed_before.1
    );
    assert_eq!(
        followed_after.0, followed_before.0,
        "a beat read its metadata"
    );
    // Its rate it announces, as it does its track: a beat is one read, made at the beat.
    assert_eq!(followed_after.2, followed_before.2, "a beat read its rate");
    assert_eq!(other_after, other_before, "a beat asked the other player");
}

#[test]
fn a_player_without_a_position_sends_none() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    let _music = player(
        &bus,
        "fake",
        Player {
            position: None,
            ..song_a()
        },
    );
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();

    app.snapshot_where(SOON, |s| title(s) == Some("Song A"));
    let snapshot = app.next_snapshot();
    let track = &snapshot["track"];
    assert!(track.get("position_ms").is_none(), "{track}");
    assert!(track.get("rate").is_none(), "{track}");
    assert_eq!(track["length_ms"], 215_000, "{track}");
}

/// Tells the bus the player's status changed to `status`, and nothing else.
fn signal_status(connection: &Connection, status: &'static str) {
    connection
        .object_server()
        .interface::<_, Player>(PLAYER_PATH)
        .unwrap()
        .get_mut()
        .settle();
    connection
        .object_server()
        .interface::<_, Player>(PLAYER_PATH)
        .unwrap()
        .get_mut()
        .status = status;
    let mut changed = HashMap::new();
    changed.insert("PlaybackStatus".to_string(), Variant::from(status));
    connection
        .emit_signal(
            None::<()>,
            PLAYER_PATH,
            "org.freedesktop.DBus.Properties",
            "PropertiesChanged",
            &(
                "org.mpris.MediaPlayer2.Player",
                changed,
                Vec::<String>::new(),
            ),
        )
        .unwrap();
}

#[test]
fn a_pause_while_a_new_track_is_asked_about_never_lends_it_the_old_tracks_position() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    let music = player(&bus, "fake", song_a());
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();
    app.snapshot_where(SOON, |s| position_ms(s).is_some());

    // The player moves to a new track from its start and only says its track changed; slow to
    // answer, it pauses while the Host asks what it now plays.
    {
        let iface = music
            .object_server()
            .interface::<_, Player>(PLAYER_PATH)
            .unwrap();
        let mut player = iface.get_mut();
        player.title = "Song B";
        player.position = Some(0);
        player.since = Instant::now();
        player.delay = Duration::from_millis(250);
    }
    invalidate(&music);
    std::thread::sleep(Duration::from_millis(50));
    signal_status(&music, "Paused");

    let deadline = Instant::now() + SOON;
    loop {
        let snapshot = app.next_snapshot();
        if title(&snapshot) == Some("Song B") {
            match position_ms(&snapshot) {
                None => {}
                Some(at) if at < 5_000 => break,
                Some(at) => panic!("Song B went out at Song A's {at} ms"),
            }
        }
        assert!(Instant::now() < deadline, "Song B never got its position");
    }
}

#[test]
fn a_beat_waiting_on_a_slow_answer_is_dropped_once_another_player_is_followed() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    let slow = player(&bus, "bbb_slow", song_a());
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();
    app.snapshot_where(SOON, |s| position_ms(s).is_some());
    let position_reads = |connection: &Connection| {
        connection
            .object_server()
            .interface::<_, Player>(PLAYER_PATH)
            .unwrap()
            .get()
            .position_reads
            .load(Ordering::SeqCst)
    };

    // Each read of its rate and position now takes three seconds: the next beat asks it, and
    // the one after waits on that answer.
    after_a_beat(&mut app);
    slow.object_server()
        .interface::<_, Player>(PLAYER_PATH)
        .unwrap()
        .get_mut()
        .delay = Duration::from_millis(1_500);
    after_a_beat(&mut app);
    after_a_beat(&mut app);
    // Then a player earlier by name plays, and its track is the one the Snapshots carry.
    let _first = player(
        &bus,
        "aaa_first",
        Player {
            title: "First Song",
            ..song_a()
        },
    );
    app.snapshot_where(SOON, |s| title(s) == Some("First Song"));
    // The slow answer comes in; the beat that waited on it must not ask again.
    std::thread::sleep(Duration::from_millis(1_500));
    let answered = position_reads(&slow);
    std::thread::sleep(Duration::from_millis(3_500));
    assert_eq!(
        position_reads(&slow),
        answered,
        "a player no longer followed was asked where it is"
    );
}

#[test]
fn two_quick_track_changes_never_pair_one_track_with_the_others_position() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    let music = player(&bus, "fake", song_a());
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();
    app.snapshot_where(SOON, |s| position_ms(s).is_some());

    // Slow to answer, the player moves to Song B from its start and says only that its track
    // changed; while the Host reads B's metadata, it moves on to Song C, 100 s in, and says so
    // the same way, before the Host reads where it is.
    {
        let iface = music
            .object_server()
            .interface::<_, Player>(PLAYER_PATH)
            .unwrap();
        let mut player = iface.get_mut();
        player.title = "Song B";
        player.position = Some(0);
        player.since = Instant::now();
        player.delay = Duration::from_millis(250);
    }
    invalidate(&music);
    // Halfway through the read of B's metadata: the change waits for that read to end.
    std::thread::sleep(Duration::from_millis(375));
    {
        let iface = music
            .object_server()
            .interface::<_, Player>(PLAYER_PATH)
            .unwrap();
        let mut player = iface.get_mut();
        player.title = "Song C";
        player.position = Some(100_000_000);
        player.since = Instant::now();
    }
    invalidate(&music);

    let deadline = Instant::now() + SOON;
    loop {
        let snapshot = app.next_snapshot();
        match (title(&snapshot), position_ms(&snapshot)) {
            (Some("Song B"), Some(at)) => {
                assert!(at < 5_000, "Song B went out at Song C's {at} ms")
            }
            (Some("Song C"), Some(at)) if at >= 100_000 => break,
            (Some("Song C"), Some(at)) => panic!("Song C went out at {at} ms, not its own"),
            _ => {}
        }
        assert!(Instant::now() < deadline, "Song C never got its position");
    }
}

#[test]
fn a_track_change_while_a_beat_asks_where_it_is_never_lends_the_old_track_the_new_position() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    let music = player(&bus, "fake", song_a());
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();
    app.snapshot_where(SOON, |s| position_ms(s).is_some());
    music
        .object_server()
        .interface::<_, Player>(PLAYER_PATH)
        .unwrap()
        .get_mut()
        .delay = Duration::from_millis(250);

    // The beat asks where Song A is; while the Host reads its rate, the player moves on to Song
    // C, 100 s in, and says only that its track changed, before the Host reads its position.
    after_a_beat(&mut app);
    std::thread::sleep(Duration::from_millis(125));
    {
        let iface = music
            .object_server()
            .interface::<_, Player>(PLAYER_PATH)
            .unwrap();
        let mut player = iface.get_mut();
        player.title = "Song C";
        player.position = Some(100_000_000);
        player.since = Instant::now();
    }
    invalidate(&music);

    let deadline = Instant::now() + SOON;
    loop {
        let snapshot = app.next_snapshot();
        match (title(&snapshot), position_ms(&snapshot)) {
            (Some("Song A"), Some(at)) => {
                assert!(at < 90_000, "Song A went out at Song C's {at} ms")
            }
            (Some("Song C"), Some(at)) if at >= 100_000 => break,
            (Some("Song C"), Some(at)) => panic!("Song C went out at {at} ms, not its own"),
            _ => {}
        }
        assert!(Instant::now() < deadline, "Song C never got its position");
    }
}

/// A paused player that answers by hand and moves on to its next song, k (from 0) at k × 10 s, each
/// time it is asked where it is while armed: it says so as an invalidation of its track just
/// before it answers, so the signal reaches the Host right ahead of the answer it overtakes.
fn moving_on_player(bus: &Bus) -> (Connection, Arc<Mutex<(u32, bool)>>) {
    let music = Connection::session_at(bus);
    let calls = zbus::blocking::MessageIterator::from(&music);
    let state = Arc::new(Mutex::new((0, false)));
    let (answering, playing) = (music.clone(), state.clone());
    std::thread::spawn(move || {
        for call in calls.flatten() {
            let header = call.header();
            if header.member().map(|m| m.as_str()) != Some("Get") {
                continue;
            }
            let Ok((_, property)) = call.body().deserialize::<(String, String)>() else {
                continue;
            };
            let mut state = playing.lock().unwrap();
            let answer = match property.as_str() {
                "PlaybackStatus" => Variant::from("Paused"),
                "Metadata" => metadata_titled(&format!("Song {}", state.0)),
                "Rate" => Variant::from(1.0),
                "Position" => {
                    if state.1 {
                        *state = (state.0 + 1, false);
                        invalidate(&answering);
                    }
                    Variant::from(i64::from(state.0) * 10_000_000)
                }
                _ => continue,
            };
            let _ = answering.reply(&header, &answer);
        }
    });
    music.request_name(NAME).unwrap();
    (music, state)
}

#[test]
fn an_answer_never_overtakes_the_track_change_the_player_said_before_it() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();
    let (music, state) = moving_on_player(&bus);
    app.snapshot_where(SOON, |s| position_ms(s) == Some(0));

    // The race is the Host's own, between its threads: enough rounds to lose it without a fence.
    for song in 1..=300 {
        state.lock().unwrap().1 = true;
        invalidate(&music);
        let wanted = format!("Song {song}");
        let deadline = Instant::now() + SOON;
        loop {
            let snapshot = app.next_snapshot();
            if let (Some(title), Some(at)) = (title(&snapshot), position_ms(&snapshot)) {
                let own: i64 = title["Song ".len()..].parse::<i64>().unwrap() * 10_000;
                assert_eq!(at, own, "{title} went out at another song's {at} ms");
                if title == wanted {
                    break;
                }
            }
            assert!(Instant::now() < deadline, "{wanted} never got its position");
        }
    }
}

#[test]
fn a_look_alike_of_another_length_never_carries_the_last_recordings_position() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    let music = player(
        &bus,
        "fake",
        Player {
            status: "Paused",
            position: Some(60_000_000),
            length: Some(120_000_000),
            ..song_a()
        },
    );
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();
    app.snapshot_where(SOON, |s| position_ms(s) == Some(60_000));

    // Slow to answer, it moves to a one-minute recording of the same title, artists and album, a
    // third of the way in, and says what it now plays.
    music
        .object_server()
        .interface::<_, Player>(PLAYER_PATH)
        .unwrap()
        .get_mut()
        .delay = Duration::from_millis(250);
    change(&music, |p| {
        p.position = Some(20_000_000);
        p.length = Some(60_000_000);
    });

    let deadline = Instant::now() + SOON;
    loop {
        let snapshot = app.next_snapshot();
        if snapshot["track"]["length_ms"] == 60_000 {
            match position_ms(&snapshot) {
                Some(20_000) => break,
                None => {}
                Some(at) => panic!("the one-minute recording went out at {at} ms"),
            }
        }
        assert!(
            Instant::now() < deadline,
            "the one-minute recording never got its position"
        );
    }
}

/// A player that answers each `Get` as `answer` says, by the property and how many times it has
/// been asked for it (from 1); for None it holds the call back and hands it over to be replied to
/// by hand. It takes the player name once it listens, so the Host sees it appear.
fn scripted_player(
    bus: &Bus,
    answer: impl Fn(&str, u32) -> Option<Variant<'static>> + Send + 'static,
) -> (Connection, Receiver<Message>) {
    let music = Connection::session_at(bus);
    let calls = zbus::blocking::MessageIterator::from(&music);
    let (held_tx, held) = mpsc::channel();
    let answering = music.clone();
    std::thread::spawn(move || {
        let mut asked: HashMap<String, u32> = HashMap::new();
        for call in calls.flatten() {
            let header = call.header();
            if header.member().map(|m| m.as_str()) != Some("Get") {
                continue;
            }
            let Ok((_, property)) = call.body().deserialize::<(String, String)>() else {
                continue;
            };
            let n = asked.entry(property.clone()).or_default();
            *n += 1;
            match answer(&property, *n) {
                Some(value) => {
                    let _ = answering.reply(&header, &value);
                }
                None => {
                    let _ = held_tx.send(call.clone());
                }
            }
        }
    });
    music.request_name(NAME).unwrap();
    (music, held)
}

#[test]
fn a_position_read_before_a_seek_never_goes_out_after_it() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    // Song A plays from 30 s; the beat's read of its position is held back, and so is the read
    // the seek brings.
    let (music, held) = scripted_player(&bus, |property, n| match property {
        "PlaybackStatus" => Some(Variant::from("Playing")),
        "Metadata" => Some(metadata_titled("Song A")),
        "Rate" => Some(Variant::from(1.0)),
        "Position" if n == 1 => Some(Variant::from(30_000_000i64)),
        _ => None,
    });
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();
    app.snapshot_where(SOON, |s| position_ms(s).is_some());
    let beat = held
        .recv_timeout(SOON)
        .expect("no beat asked where the track is");

    // The player seeks to 100 s, then gives the beat the 25 s it read before the seek.
    music
        .emit_signal(
            None::<()>,
            PLAYER_PATH,
            "org.mpris.MediaPlayer2.Player",
            "Seeked",
            &(100_000_000i64,),
        )
        .unwrap();
    music
        .reply(&beat.header(), &Variant::from(25_000_000i64))
        .unwrap();
    let after_seek = held.recv_timeout(SOON).expect("the seek asked nothing");

    // Until the player says where the seek went, the track runs on from 30 s.
    let deadline = Instant::now() + Duration::from_millis(1_200);
    while let Some(line) = app.next_line(deadline.saturating_duration_since(Instant::now())) {
        let at = position_ms(&check_snapshot(&line)).unwrap();
        assert!(
            at >= 30_000,
            "a position read before the seek went out: {at} ms"
        );
    }
    music
        .reply(&after_seek.header(), &Variant::from(100_000_000i64))
        .unwrap();
    app.snapshot_where(SOON, |s| position_ms(s).is_some_and(|at| at >= 100_000));
}

#[test]
fn a_beat_that_waited_on_a_slow_answer_reads_nothing_once_the_pc_locks() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    let logind = Logind::start(&rig);
    let music = player(&bus, "fake", song_a());
    let mut cmd = rig.command();
    cmd.env("DBUS_SESSION_BUS_ADDRESS", &bus.address)
        .env("DBUS_SYSTEM_BUS_ADDRESS", &logind.bus.address);
    let host = rig.spawn(cmd);
    logind.wait_inhibitors(1);
    let mut app = host.app();
    rig.tablet_present();
    app.snapshot_where(SOON, |s| position_ms(s).is_some());
    let position_reads = || {
        music
            .object_server()
            .interface::<_, Player>(PLAYER_PATH)
            .unwrap()
            .get()
            .position_reads
            .load(Ordering::SeqCst)
    };

    // Each read of its rate and position now takes 1.5 s: a beat asks it, and the next beat
    // comes while that answer is still on its way.
    after_a_beat(&mut app);
    music
        .object_server()
        .interface::<_, Player>(PLAYER_PATH)
        .unwrap()
        .get_mut()
        .delay = Duration::from_millis(1_500);
    after_a_beat(&mut app);
    after_a_beat(&mut app);
    // Then the PC locks before the answer comes: Standby polls no player.
    logind.lock();
    app.snapshot_where(SOON, |s| s["presence"] == "locked");
    std::thread::sleep(Duration::from_millis(1_500));
    let answered = position_reads();
    std::thread::sleep(Duration::from_millis(4_000));
    assert_eq!(
        position_reads(),
        answered,
        "a beat read the player's position in Standby"
    );
}

#[test]
fn a_player_the_host_does_not_follow_is_never_asked_where_it_is() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    let followed = player(&bus, "aaa_followed", song_a());
    let other = player(
        &bus,
        "bbb_other",
        Player {
            status: "Paused",
            title: "Other Song",
            position: Some(100_000_000),
            ..song_a()
        },
    );
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();
    app.snapshot_where(SOON, |s| {
        title(s) == Some("Song A") && position_ms(s).is_some()
    });
    let position_reads = || {
        other
            .object_server()
            .interface::<_, Player>(PLAYER_PATH)
            .unwrap()
            .get()
            .position_reads
            .load(Ordering::SeqCst)
    };

    // The other player seeks, then signals its track and status at a new rate, and nobody asks
    // it where it is.
    let before = position_reads();
    seek(&other, 150_000_000);
    change(&other, |p| p.rate = 1.5);
    std::thread::sleep(Duration::from_millis(500));
    assert_eq!(
        position_reads(),
        before,
        "a player not followed was asked where it is"
    );

    // Once its track is the one the Snapshots carry, it is: its rate is news only it can tell,
    // and its seek shows.
    drop(followed);
    let snapshot = app.snapshot_where(SOON, |s| {
        title(s) == Some("Other Song") && s["track"]["rate"] == 1.5
    });
    assert_eq!(position_ms(&snapshot), Some(150_000), "{snapshot}");
    assert!(
        position_reads() > before,
        "the newly followed player was never asked"
    );
}

#[test]
fn a_seek_goes_out_at_once_while_its_player_is_slow_to_answer() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    // A paused player at 30 s that, once it has seeked, holds back its answers.
    let (music, held) = scripted_player(&bus, |property, n| match property {
        "PlaybackStatus" => Some(Variant::from("Paused")),
        "Metadata" => Some(metadata_titled("Song A")),
        "Rate" if n == 1 => Some(Variant::from(1.0)),
        "Position" if n == 1 => Some(Variant::from(30_000_000i64)),
        _ => None,
    });
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();
    app.snapshot_where(SOON, |s| position_ms(s) == Some(30_000));
    after_a_beat(&mut app);

    music
        .emit_signal(
            None::<()>,
            PLAYER_PATH,
            "org.mpris.MediaPlayer2.Player",
            "Seeked",
            &(100_000_000i64,),
        )
        .unwrap();
    let question = held.recv_timeout(SOON).expect("the seek asked nothing");
    let line = app
        .next_line(Duration::from_millis(1_000))
        .expect("the seek waited on its player's answer");
    assert_eq!(position_ms(&check_snapshot(&line)), Some(100_000));
    drop(question);
}

#[test]
fn a_seek_from_a_player_without_a_position_sends_none() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    let music = player(
        &bus,
        "fake",
        Player {
            status: "Paused",
            position: None,
            ..song_a()
        },
    );
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();
    app.snapshot_where(SOON, |s| title(s) == Some("Song A"));
    after_a_beat(&mut app);

    // It signals a seek, all the same, and is slow to say it has no position.
    music
        .object_server()
        .interface::<_, Player>(PLAYER_PATH)
        .unwrap()
        .get_mut()
        .delay = Duration::from_millis(1_500);
    music
        .emit_signal(
            None::<()>,
            PLAYER_PATH,
            "org.mpris.MediaPlayer2.Player",
            "Seeked",
            &(100_000_000i64,),
        )
        .unwrap();
    let deadline = Instant::now() + Duration::from_millis(1_200);
    while let Some(line) = app.next_line(deadline.saturating_duration_since(Instant::now())) {
        let snapshot = check_snapshot(&line);
        let track = &snapshot["track"];
        assert!(track.get("position_ms").is_none(), "{track}");
        assert!(track.get("rate").is_none(), "{track}");
    }
}

/// Says the player's rate changed to `rate`, as a player does when it plays faster or slower.
fn signal_rate(connection: &Connection, rate: f64) {
    let mut changed = HashMap::new();
    changed.insert("Rate".to_string(), Variant::from(rate));
    connection
        .emit_signal(
            None::<()>,
            PLAYER_PATH,
            "org.freedesktop.DBus.Properties",
            "PropertiesChanged",
            &(
                "org.mpris.MediaPlayer2.Player",
                changed,
                Vec::<String>::new(),
            ),
        )
        .unwrap();
}

/// A player earlier by name than the scripted one, playing First Song from 100 s.
fn first_player(bus: &Bus) -> Connection {
    player(
        bus,
        "aaa_first",
        Player {
            title: "First Song",
            position: Some(100_000_000),
            ..song_a()
        },
    )
}

/// Reads every Snapshot for `within`, each of which must carry First Song from 100 s on.
fn assert_first_song_runs_on(app: &mut App, within: Duration) {
    let deadline = Instant::now() + within;
    while let Some(line) = app.next_line(deadline.saturating_duration_since(Instant::now())) {
        let snapshot = check_snapshot(&line);
        assert_eq!(title(&snapshot), Some("First Song"), "{snapshot}");
        let at = position_ms(&snapshot).unwrap();
        assert!(at >= 100_000, "another player's position went out: {at} ms");
    }
}

#[test]
fn a_player_no_longer_followed_is_not_asked_where_it_is_after_its_rate() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    // Song A plays from 30 s; once it signals a new rate, the read of that rate is held back.
    let position_reads = Arc::new(AtomicU32::new(0));
    let reads = position_reads.clone();
    let (music, held) = scripted_player(&bus, move |property, n| match property {
        "PlaybackStatus" => Some(Variant::from("Playing")),
        "Metadata" => Some(metadata_titled("Song A")),
        "Rate" if n == 1 => Some(Variant::from(1.0)),
        "Position" => {
            reads.store(n, Ordering::SeqCst);
            Some(Variant::from(30_000_000i64))
        }
        _ => None,
    });
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();
    app.snapshot_where(SOON, |s| position_ms(s).is_some());
    signal_rate(&music, 1.0);
    let rate = held.recv_timeout(SOON).expect("the new rate asked nothing");

    // While its rate is asked, a player earlier by name plays, and its track is the one sent.
    let _first = first_player(&bus);
    app.snapshot_where(SOON, |s| {
        title(s) == Some("First Song") && position_ms(s).is_some()
    });
    let asked = position_reads.load(Ordering::SeqCst);
    music.reply(&rate.header(), &Variant::from(1.0)).unwrap();

    assert_first_song_runs_on(&mut app, Duration::from_millis(1_500));
    assert_eq!(
        position_reads.load(Ordering::SeqCst),
        asked,
        "a player no longer followed was asked where it is"
    );
}

#[test]
fn a_player_no_longer_followed_is_not_asked_where_it_is_after_its_track() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    // Song A plays from 30 s; once it says its track changed, the read of that track is held
    // back.
    let (rate_reads, position_reads) = (Arc::new(AtomicU32::new(0)), Arc::new(AtomicU32::new(0)));
    let reads = (rate_reads.clone(), position_reads.clone());
    let (music, held) = scripted_player(&bus, move |property, n| match property {
        "PlaybackStatus" => Some(Variant::from("Playing")),
        "Metadata" if n == 1 => Some(metadata_titled("Song A")),
        "Rate" => {
            reads.0.store(n, Ordering::SeqCst);
            Some(Variant::from(1.0))
        }
        "Position" => {
            reads.1.store(n, Ordering::SeqCst);
            Some(Variant::from(30_000_000i64))
        }
        _ => None,
    });
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();
    app.snapshot_where(SOON, |s| position_ms(s).is_some());
    invalidate(&music);
    let track = held
        .recv_timeout(SOON)
        .expect("the new track asked nothing");

    // While its track is asked, a player earlier by name plays, and its track is the one sent.
    let _first = first_player(&bus);
    app.snapshot_where(SOON, |s| {
        title(s) == Some("First Song") && position_ms(s).is_some()
    });
    let asked = (
        rate_reads.load(Ordering::SeqCst),
        position_reads.load(Ordering::SeqCst),
    );
    music
        .reply(&track.header(), &metadata_titled("Song A"))
        .unwrap();

    assert_first_song_runs_on(&mut app, Duration::from_millis(1_500));
    assert_eq!(
        (
            rate_reads.load(Ordering::SeqCst),
            position_reads.load(Ordering::SeqCst),
        ),
        asked,
        "a player no longer followed was asked where it is"
    );
}

#[test]
fn a_position_read_before_its_player_stopped_being_followed_is_dropped() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    // Song A plays from 30 s; the beat's read of where it is is held back, and so is the read
    // it is asked once it is followed again.
    let status_reads = Arc::new(AtomicU32::new(0));
    let reads = status_reads.clone();
    let (music, held) = scripted_player(&bus, move |property, n| match property {
        "PlaybackStatus" => {
            reads.store(n, Ordering::SeqCst);
            Some(Variant::from("Playing"))
        }
        "Metadata" => Some(metadata_titled("Song A")),
        "Rate" => Some(Variant::from(1.0)),
        "Position" if n == 1 => Some(Variant::from(30_000_000i64)),
        _ => None,
    });
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();
    app.snapshot_where(SOON, |s| position_ms(s).is_some());
    let beat = held
        .recv_timeout(SOON)
        .expect("no beat asked where the track is");

    // While the beat asks, a player earlier by name plays, and its track is the one sent; then
    // Song A's answer says 200 s.
    let first = first_player(&bus);
    app.snapshot_where(SOON, |s| title(s) == Some("First Song"));
    music
        .reply(&beat.header(), &Variant::from(200_000_000i64))
        .unwrap();
    // The answer is dropped, and Song A asked again what it plays.
    wait_until("Song A was not asked again what it plays", || {
        status_reads.load(Ordering::SeqCst) >= 2
    });

    // The first player quits, and Song A is followed again: until it says where it is now, its
    // track runs on from 30 s, not from what it said while another was followed.
    drop(first);
    let snapshot = app.snapshot_where(SOON, |s| title(s) == Some("Song A"));
    let at = position_ms(&snapshot).unwrap();
    assert!(
        at < 100_000,
        "a position read while another player was followed went out: {at} ms"
    );
    held.recv_timeout(SOON)
        .expect("the player followed again was not asked where it is");
}

#[test]
fn a_position_read_before_its_player_stopped_being_followed_is_dropped_though_it_plays_again() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    // Song A is paused at 30 s, then says it plays when its track is asked again; that read's
    // position is held back, and so is the read it is asked once it is followed again.
    let (music, held) = scripted_player(&bus, |property, n| match property {
        "PlaybackStatus" if n == 1 => Some(Variant::from("Paused")),
        "PlaybackStatus" => Some(Variant::from("Playing")),
        "Metadata" => Some(metadata_titled("Song A")),
        "Rate" => Some(Variant::from(1.0)),
        "Position" if n == 1 => Some(Variant::from(30_000_000i64)),
        _ => None,
    });
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();
    app.snapshot_where(SOON, |s| position_ms(s) == Some(30_000));
    invalidate(&music);
    let track = held
        .recv_timeout(SOON)
        .expect("the new track asked nothing");

    // While it is asked, a player later by name plays, and its track is the one sent; then Song
    // A's answer from before comes in, at 200 s, and is dropped. Asked again, Song A says it
    // plays, which makes its track the one sent again.
    let _last = player(
        &bus,
        "zzz_last",
        Player {
            title: "Last Song",
            ..song_a()
        },
    );
    app.snapshot_where(SOON, |s| title(s) == Some("Last Song"));
    music
        .reply(&track.header(), &Variant::from(200_000_000i64))
        .unwrap();

    // Until it says where it is now, its track runs on from 30 s.
    let snapshot = app.snapshot_where(SOON, |s| title(s) == Some("Song A"));
    let at = position_ms(&snapshot).unwrap();
    assert!(
        at < 100_000,
        "a position read while another player was followed went out: {at} ms"
    );
    held.recv_timeout(SOON)
        .expect("the player followed again was not asked where it is");
}

#[test]
fn a_stale_answer_that_says_its_player_plays_never_takes_the_follow_back() {
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    // Song A is paused at 30 s. Asked again about its track, it says it plays, and that read's
    // position is held back; asked after that, it says it is paused, as it is.
    let (music, held) = scripted_player(&bus, |property, n| match property {
        "PlaybackStatus" if n == 2 => Some(Variant::from("Playing")),
        "PlaybackStatus" => Some(Variant::from("Paused")),
        "Metadata" => Some(metadata_titled("Song A")),
        "Rate" => Some(Variant::from(1.0)),
        "Position" if n == 1 => Some(Variant::from(30_000_000i64)),
        _ => None,
    });
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();
    app.snapshot_where(SOON, |s| position_ms(s) == Some(30_000));
    invalidate(&music);
    let track = held
        .recv_timeout(SOON)
        .expect("the new track asked nothing");

    // While it is asked, a player later by name plays, and its track is the one sent; then Song
    // A's answer comes in, saying it plays, from before it stopped being followed.
    let _last = player(
        &bus,
        "zzz_last",
        Player {
            title: "Last Song",
            ..song_a()
        },
    );
    app.snapshot_where(SOON, |s| title(s) == Some("Last Song"));
    music
        .reply(&track.header(), &Variant::from(200_000_000i64))
        .unwrap();

    // The whole answer is dropped: Song A never takes the follow back.
    let deadline = Instant::now() + Duration::from_millis(1_500);
    while let Some(line) = app.next_line(deadline.saturating_duration_since(Instant::now())) {
        let snapshot = check_snapshot(&line);
        assert_eq!(title(&snapshot), Some("Last Song"), "{snapshot}");
    }
}
