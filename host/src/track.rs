//! The playing track, from MPRIS players on the D-Bus session bus. It follows their signals,
//! so it polls nothing: a player that appears, quits or changes its track or status wakes it.

use std::collections::{BTreeMap, HashMap};
use std::thread;
use std::time::Duration;

use serde::Serialize;
use zbus::blocking::fdo::DBusProxy;
use zbus::blocking::{Connection, MessageIterator, Proxy};
use zbus::message::Type;
use zbus::zvariant::OwnedValue;
use zbus::{MatchRule, Message, proxy::CacheProperties};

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

/// One player as its signals left it.
struct Player {
    /// Its MPRIS bus name, which orders the players.
    name: String,
    status: Option<String>,
    metadata: HashMap<String, OwnedValue>,
}

fn follow(report: &dyn Fn(Option<Track>) -> bool) -> zbus::Result<()> {
    let bus = zbus::blocking::connection::Builder::session()?
        .method_timeout(ANSWER)
        .build()?;
    let dbus = DBusProxy::new(&bus)?;
    let owners = MatchRule::builder()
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
    dbus.add_match_rule(owners)?;
    dbus.add_match_rule(changes)?;
    // Players by their unique bus name, which their signals come from.
    let mut players: BTreeMap<String, Player> = BTreeMap::new();
    for name in dbus.list_names()? {
        let name = name.to_string();
        if !name.starts_with(PLAYER_PREFIX) {
            continue;
        }
        if let Ok(owner) = dbus.get_name_owner(name.as_str().try_into()?) {
            players.insert(owner.to_string(), ask(&bus, &owner, name));
        }
    }
    let mut shown = playing(&players);
    if !report(shown.clone()) {
        return Ok(());
    }
    for message in signals {
        let message = message?;
        if message.message_type() != Type::Signal {
            continue;
        }
        heard(&bus, &mut players, &message);
        let now = playing(&players);
        if now != shown {
            shown = now;
            if !report(shown.clone()) {
                return Ok(());
            }
        }
    }
    Err(zbus::Error::Failure("the session bus closed".into()))
}

/// Takes in one signal. A change carries its new values, so only a player that comes or
/// declines to send them is asked, and no other player's answer holds a change back.
fn heard(bus: &Connection, players: &mut BTreeMap<String, Player>, message: &Message) {
    let header = message.header();
    match header.member().map(|m| m.as_str()) {
        Some("NameOwnerChanged") => {
            let Ok((name, old, new)) = message.body().deserialize::<(String, String, String)>()
            else {
                return;
            };
            if !name.starts_with(PLAYER_PREFIX) {
                return;
            }
            players.remove(&old);
            if !new.is_empty() {
                let player = ask(bus, &new, name);
                players.insert(new, player);
            }
        }
        Some("PropertiesChanged") => {
            let Some(player) = header
                .sender()
                .and_then(|sender| players.get_mut(sender.as_str()))
            else {
                return;
            };
            let Ok((_, mut changed, invalidated)) =
                message
                    .body()
                    .deserialize::<(String, HashMap<String, OwnedValue>, Vec<String>)>()
            else {
                return;
            };
            if let Some(status) = changed.remove("PlaybackStatus") {
                player.status = String::try_from(status).ok();
            }
            if let Some(metadata) = changed.remove("Metadata") {
                player.metadata = HashMap::try_from(metadata).unwrap_or_default();
            }
            if !invalidated.is_empty() {
                let sender = header.sender().map(|s| s.to_string()).unwrap_or_default();
                let name = player.name.clone();
                *player = ask(bus, &sender, name);
            }
        }
        _ => {}
    }
}

/// Asks the player at `owner` for its status and track.
fn ask(bus: &Connection, owner: &str, name: String) -> Player {
    let proxy: Option<Proxy> = zbus::blocking::proxy::Builder::new(bus)
        .destination(owner.to_string())
        .and_then(|b| b.path(PLAYER_PATH))
        .and_then(|b| b.interface(PLAYER_IFACE))
        .map(|b| b.cache_properties(CacheProperties::No))
        .and_then(|b| b.build())
        .ok();
    Player {
        name,
        status: proxy
            .as_ref()
            .and_then(|p| p.get_property("PlaybackStatus").ok()),
        metadata: proxy
            .as_ref()
            .and_then(|p| p.get_property("Metadata").ok())
            .unwrap_or_default(),
    }
}

/// The track of the first playing player by name, else of the first paused one.
fn playing(players: &BTreeMap<String, Player>) -> Option<Track> {
    let mut tracks: Vec<(&str, Track)> = players
        .values()
        .filter_map(|player| Some((player.name.as_str(), track(player)?)))
        .collect();
    tracks.sort_by(|a, b| a.0.cmp(b.0));
    let first_playing = tracks.iter().position(|(_, track)| track.playing);
    let (_, track) = tracks.into_iter().nth(first_playing.unwrap_or(0))?;
    Some(track)
}

/// The player's track, or None when it is stopped or its track has no title.
fn track(player: &Player) -> Option<Track> {
    let playing = match player.status.as_deref()? {
        "Playing" => true,
        "Paused" => false,
        _ => return None,
    };
    let metadata = &player.metadata;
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
