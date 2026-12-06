//! The playing track, from MPRIS players on the D-Bus session bus. It follows their signals,
//! so it polls nothing: a player that appears, quits or changes its track or status wakes it.

use std::collections::HashMap;
use std::thread;
use std::time::Duration;

use serde::Serialize;
use zbus::blocking::fdo::DBusProxy;
use zbus::blocking::{Connection, MessageIterator, Proxy};
use zbus::message::Type;
use zbus::zvariant::OwnedValue;
use zbus::{MatchRule, proxy::CacheProperties};

const PLAYER_PREFIX: &str = "org.mpris.MediaPlayer2.";
const PLAYER_PATH: &str = "/org/mpris/MediaPlayer2";
const PLAYER_IFACE: &str = "org.mpris.MediaPlayer2.Player";
/// How long a player may take to answer before the Host passes over it.
const ANSWER: Duration = Duration::from_secs(2);

/// What is playing, as a player's MPRIS metadata gives it.
#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct Track {
    pub title: String,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub artists: Vec<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub album: Option<String>,
    /// False while the player is paused.
    pub playing: bool,
}

/// Calls `report` with the track on the session bus each time it changes, on its own thread,
/// until `report` returns false. Without a session bus there is never a track.
pub fn watch(report: impl Fn(Option<Track>) -> bool + Send + 'static) {
    thread::spawn(move || {
        if let Err(e) = follow(&report) {
            eprintln!("cockpit-host: no playing track: {e}");
            report(None);
        }
    });
}

fn follow(report: &dyn Fn(Option<Track>) -> bool) -> zbus::Result<()> {
    let bus = zbus::blocking::connection::Builder::session()?
        .method_timeout(ANSWER)
        .build()?;
    let dbus = DBusProxy::new(&bus)?;
    let players = MatchRule::builder()
        .msg_type(Type::Signal)
        .interface("org.freedesktop.DBus")?
        .member("NameOwnerChanged")?
        .arg0ns("org.mpris.MediaPlayer2")?
        .build();
    let changes = MatchRule::builder()
        .msg_type(Type::Signal)
        .interface("org.freedesktop.DBus.Properties")?
        .member("PropertiesChanged")?
        .path(PLAYER_PATH)?
        .arg(0, PLAYER_IFACE)?
        .build();
    let signals = MessageIterator::from(&bus);
    // Listening before the first look, so no change falls between the two.
    dbus.add_match_rule(players)?;
    dbus.add_match_rule(changes)?;
    let mut shown = current(&bus, &dbus);
    if !report(shown.clone()) {
        return Ok(());
    }
    for message in signals {
        if message?.message_type() != Type::Signal {
            continue;
        }
        let now = current(&bus, &dbus);
        if now != shown {
            shown = now;
            if !report(shown.clone()) {
                return Ok(());
            }
        }
    }
    Err(zbus::Error::Failure("the session bus closed".into()))
}

/// The track of the first playing player by name, else of the first paused one.
fn current(bus: &Connection, dbus: &DBusProxy) -> Option<Track> {
    let mut names: Vec<String> = dbus
        .list_names()
        .ok()?
        .into_iter()
        .map(|name| name.to_string())
        .filter(|name| name.starts_with(PLAYER_PREFIX))
        .collect();
    names.sort();
    let tracks: Vec<Track> = names.iter().filter_map(|name| track(bus, name)).collect();
    let playing = tracks.iter().find(|track| track.playing);
    playing.or(tracks.first()).cloned()
}

/// The player's track, or None when it is stopped, has no title or does not answer.
fn track(bus: &Connection, name: &str) -> Option<Track> {
    let player: Proxy = zbus::blocking::proxy::Builder::new(bus)
        .destination(name)
        .ok()?
        .path(PLAYER_PATH)
        .ok()?
        .interface(PLAYER_IFACE)
        .ok()?
        .cache_properties(CacheProperties::No)
        .build()
        .ok()?;
    let playing = match player
        .get_property::<String>("PlaybackStatus")
        .ok()?
        .as_str()
    {
        "Playing" => true,
        "Paused" => false,
        _ => return None,
    };
    let metadata: HashMap<String, OwnedValue> = player.get_property("Metadata").ok()?;
    let text = |key: &str| {
        metadata
            .get(key)
            .and_then(|value| String::try_from(value.try_clone().ok()?).ok())
            .filter(|text| !text.is_empty())
    };
    let artists = metadata
        .get("xesam:artist")
        .and_then(|value| {
            let value = value.try_clone().ok()?;
            // The spec says a list; some players send one string.
            Vec::<String>::try_from(value.try_clone().ok()?)
                .ok()
                .or_else(|| String::try_from(value).ok().map(|one| vec![one]))
        })
        .unwrap_or_default()
        .into_iter()
        .filter(|artist| !artist.is_empty())
        .collect();
    Some(Track {
        title: text("xesam:title")?,
        artists,
        album: text("xesam:album"),
        playing,
    })
}
