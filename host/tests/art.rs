//! The track's colours: the Host reads the playing track's album art once per track and sends its
//! dominant colours, or colours derived from the track when its art cannot be read.

mod support;

use std::io::Write;
use std::net::TcpListener;
use std::path::Path;
use std::sync::Arc;
use std::sync::atomic::{AtomicU32, Ordering};
use std::time::{Duration, Instant};

use std::collections::HashMap;

use serde_json::Value;
use zbus::blocking::Connection;
use zbus::zvariant::Value as Variant;

use support::*;

const PLAYER_PATH: &str = "/org/mpris/MediaPlayer2";

/// A media player as MPRIS shows it: what it plays and its album art, if any.
struct Player {
    title: &'static str,
    album: &'static str,
    art: Option<String>,
}

#[zbus::interface(name = "org.mpris.MediaPlayer2.Player")]
impl Player {
    #[zbus(property)]
    fn playback_status(&self) -> String {
        "Playing".to_string()
    }

    #[zbus(property)]
    fn metadata(&self) -> HashMap<String, Variant<'static>> {
        let mut metadata = HashMap::new();
        metadata.insert("xesam:title".to_string(), Variant::from(self.title));
        metadata.insert(
            "xesam:artist".to_string(),
            Variant::from(vec!["Artist One"]),
        );
        metadata.insert("xesam:album".to_string(), Variant::from(self.album));
        if let Some(art) = &self.art {
            metadata.insert("mpris:artUrl".to_string(), Variant::from(art.clone()));
        }
        metadata
    }

    #[zbus(property)]
    fn position(&self) -> i64 {
        0
    }

    #[zbus(property)]
    fn rate(&self) -> f64 {
        1.0
    }
}

fn player(bus: &Bus, title: &'static str, art: Option<String>) -> Connection {
    zbus::blocking::connection::Builder::address(bus.address.as_str())
        .unwrap()
        .name("org.mpris.MediaPlayer2.fake")
        .unwrap()
        .serve_at(
            PLAYER_PATH,
            Player {
                title,
                album: "Album A",
                art,
            },
        )
        .unwrap()
        .build()
        .unwrap()
}

/// Changes the player's track and tells the bus, as a player does on a new track.
fn play(connection: &Connection, title: &'static str, art: Option<String>) {
    let iface = connection
        .object_server()
        .interface::<_, Player>(PLAYER_PATH)
        .unwrap();
    {
        let mut player = iface.get_mut();
        player.title = title;
        player.art = art;
    }
    let player = iface.get();
    zbus::block_on(async {
        player
            .metadata_changed(iface.signal_emitter())
            .await
            .unwrap();
    });
}

fn title(snapshot: &Value) -> Option<&str> {
    snapshot.get("track")?["title"].as_str()
}

fn colours(snapshot: &Value) -> Option<Vec<String>> {
    let colours = snapshot.get("track")?.get("colours")?.as_array()?;
    Some(
        colours
            .iter()
            .map(|c| c.as_str().unwrap().to_string())
            .collect(),
    )
}

/// Waits for a Snapshot that carries `wanted`'s colours, and returns them.
fn colours_of(app: &mut App, wanted: &str, within: Duration) -> Vec<String> {
    let snapshot = app.snapshot_where(within, |s| title(s) == Some(wanted) && colours(s).is_some());
    colours(&snapshot).unwrap()
}

/// A picture: its left two thirds one colour, its right third another.
fn write_art(path: &Path, left: [u8; 3], right: [u8; 3]) {
    image::RgbImage::from_fn(60, 60, |x, _| image::Rgb(if x < 40 { left } else { right }))
        .save(path)
        .unwrap();
}

/// A file URL for `path`, its spaces escaped as a player escapes them.
fn file_url(path: &Path) -> String {
    format!("file://{}", path.display()).replace(' ', "%20")
}

const RED: [u8; 3] = [0xe0, 0x10, 0x10];
const BLUE: [u8; 3] = [0x10, 0x30, 0xe0];
const GREEN: [u8; 3] = [0x10, 0xc0, 0x40];

const SOON: Duration = Duration::from_secs(5);

#[test]
fn art_from_a_file_url_gives_its_dominant_colours() {
    let dir = tempfile::tempdir().unwrap();
    let art = dir.path().join("album art.png");
    write_art(&art, RED, BLUE);
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    let _music = player(&bus, "Song A", Some(file_url(&art)));
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();

    assert_eq!(colours_of(&mut app, "Song A", SOON), ["#e01010", "#1030e0"]);
}

#[test]
fn the_art_is_read_once_per_track_and_not_at_every_beat() {
    let dir = tempfile::tempdir().unwrap();
    let art = dir.path().join("art.png");
    write_art(&art, RED, BLUE);
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    let music = player(&bus, "Song A", Some(file_url(&art)));
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();
    assert_eq!(colours_of(&mut app, "Song A", SOON), ["#e01010", "#1030e0"]);

    // New art in the same file: the track keeps the colours it was read with, beat after beat.
    write_art(&art, GREEN, BLUE);
    let until = Instant::now() + Duration::from_secs(5);
    let mut beats = 0;
    while Instant::now() < until {
        let snapshot = app.next_snapshot();
        assert_eq!(colours(&snapshot).unwrap(), ["#e01010", "#1030e0"]);
        beats += 1;
    }
    assert!(beats >= 2, "saw {beats} Snapshots in 5 s");

    // The next track reads its art again.
    play(&music, "Song B", Some(file_url(&art)));
    assert_eq!(colours_of(&mut app, "Song B", SOON), ["#10c040", "#1030e0"]);
}

/// The Host's art size cap, which a test file passes by one byte.
const ART_CAP: usize = 4 * 1024 * 1024;

#[test]
fn art_that_is_missing_unreadable_or_oversized_falls_back_to_the_tracks_own_colours() {
    let dir = tempfile::tempdir().unwrap();
    let garbage = dir.path().join("garbage.png");
    std::fs::write(&garbage, b"not a picture at all").unwrap();
    // A picture the Host could read, were it not too big.
    let oversized = dir.path().join("oversized.png");
    write_art(&oversized, RED, BLUE);
    let mut file = std::fs::OpenOptions::new()
        .append(true)
        .open(&oversized)
        .unwrap();
    let size = file.metadata().unwrap().len() as usize;
    file.write_all(&vec![0; ART_CAP + 1 - size]).unwrap();
    drop(file);
    let missing = dir.path().join("missing.png");

    let rig = Rig::new();
    let bus = Bus::start(&rig);
    let music = player(&bus, "Song A", None);
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();

    let song_a = colours_of(&mut app, "Song A", SOON);
    assert!((2..=3).contains(&song_a.len()), "{song_a:?}");
    play(&music, "Song B", None);
    let song_b = colours_of(&mut app, "Song B", SOON);
    assert_ne!(song_a, song_b, "each song keeps its own glow");

    for (song, art, expected) in [
        ("Song A", &missing, &song_a),
        ("Song B", &garbage, &song_b),
        ("Song A", &oversized, &song_a),
    ] {
        play(&music, song, Some(file_url(art)));
        assert_eq!(
            &colours_of(&mut app, song, SOON),
            expected,
            "{}",
            art.display()
        );
        // The next round changes the song, so its colours come from its own read.
    }
    drop(app);
    drop(host);

    // Another run of the Host gives the same track the same colours.
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    let _music = player(&bus, "Song A", None);
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();
    assert_eq!(colours_of(&mut app, "Song A", SOON), song_a);
}

#[test]
fn art_that_never_finishes_opening_falls_back_to_the_tracks_own_colours() {
    let dir = tempfile::tempdir().unwrap();
    // A pipe with no writer: opening it to read waits for one forever.
    let pipe = dir.path().join("art.png");
    let made = std::process::Command::new("mkfifo")
        .arg(&pipe)
        .status()
        .unwrap();
    assert!(made.success());
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    let music = player(&bus, "Song A", None);
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();
    let song_a = colours_of(&mut app, "Song A", SOON);
    play(&music, "Song B", None);
    colours_of(&mut app, "Song B", SOON);

    play(&music, "Song A", Some(file_url(&pipe)));
    assert_eq!(colours_of(&mut app, "Song A", SOON), song_a);
}

/// A server that takes connections and never answers, counting them.
fn silent_server() -> (String, Arc<AtomicU32>) {
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    let port = listener.local_addr().unwrap().port();
    let accepted = Arc::new(AtomicU32::new(0));
    let count = accepted.clone();
    std::thread::spawn(move || {
        let mut held = Vec::new();
        for stream in listener.incoming() {
            count.fetch_add(1, Ordering::SeqCst);
            held.push(stream);
        }
    });
    (format!("https://127.0.0.1:{port}/art.jpg"), accepted)
}

#[test]
fn slow_art_falls_back_to_the_tracks_own_colours_and_is_asked_for_once() {
    let (url, asked) = silent_server();
    let rig = Rig::new();
    let bus = Bus::start(&rig);
    let music = player(&bus, "Song A", Some(url));
    let host = rig.start_on(&bus);
    let mut app = host.app();
    rig.tablet_present();

    let slow = colours_of(&mut app, "Song A", Duration::from_secs(10));
    // Beats while the track plays on ask the server nothing more.
    let until = Instant::now() + Duration::from_secs(5);
    while Instant::now() < until {
        app.next_snapshot();
    }
    assert_eq!(asked.load(Ordering::SeqCst), 1);

    play(&music, "Song B", None);
    colours_of(&mut app, "Song B", SOON);
    play(&music, "Song A", None);
    assert_eq!(colours_of(&mut app, "Song A", SOON), slow);
}
