//! The playing track, from MPRIS players on the D-Bus session bus. It follows their signals,
//! so it polls nothing: a player that appears, quits or changes its track or status wakes it.

use std::collections::{BTreeMap, HashMap};
use std::sync::mpsc::{self, Sender};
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

/// One player as its signals and answers left it.
struct Player {
    /// Its MPRIS bus name, which orders the players.
    name: String,
    status: Option<String>,
    metadata: HashMap<String, OwnedValue>,
    /// When `status` and `metadata` were last set, by the watcher's clock: an answer to a
    /// question asked before then is older than what they hold.
    status_at: u64,
    metadata_at: u64,
}

/// What reaches the watcher: a signal, or a player's answer to being asked.
enum Heard {
    Signal(zbus::Result<Message>),
    Answer {
        owner: String,
        /// The watcher's clock when the player was asked.
        asked_at: u64,
        status: Option<String>,
        metadata: HashMap<String, OwnedValue>,
    },
}

/// The bus itself, the only sender whose word on names counts.
const BUS: &str = "org.freedesktop.DBus";

fn follow(report: &dyn Fn(Option<Track>) -> bool) -> zbus::Result<()> {
    let bus = zbus::blocking::connection::Builder::session()?
        .method_timeout(ANSWER)
        .build()?;
    let dbus = DBusProxy::new(&bus)?;
    let owners = MatchRule::builder()
        .msg_type(Type::Signal)
        .sender(BUS)?
        .interface(BUS)?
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
    let (inbox, heard) = mpsc::channel();
    let mut watcher = Watcher {
        bus,
        inbox,
        clock: 0,
        questions: HashMap::new(),
    };
    let forward = watcher.inbox.clone();
    thread::spawn(move || {
        for message in signals {
            if forward.send(Heard::Signal(message)).is_err() {
                return;
            }
        }
    });
    // Players by their unique bus name, which their signals come from.
    let mut players: BTreeMap<String, Player> = BTreeMap::new();
    for name in dbus.list_names()? {
        if name.starts_with(PLAYER_PREFIX)
            && let Ok(owner) = dbus.get_name_owner(name.as_ref())
        {
            watcher.appeared(&mut players, owner.to_string(), name.to_string());
        }
    }
    let mut shown = None;
    for heard in heard {
        if !watcher.take(&mut players, heard)? {
            continue;
        }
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

struct Watcher {
    bus: Connection,
    inbox: Sender<Heard>,
    /// Ticks once for each signal and each player that appears, so it orders what the watcher
    /// learns against the questions it asks.
    clock: u64,
    /// The connections with a question in flight, each true when it changed again since.
    /// A connection is asked one question at a time, however often it signals.
    questions: HashMap<String, bool>,
}

impl Watcher {
    /// Takes in one signal or answer; true when it may have changed the track. Nothing here
    /// waits on a player: they are asked on threads of their own, so a slow one holds back
    /// no other player's change.
    fn take(&mut self, players: &mut BTreeMap<String, Player>, heard: Heard) -> zbus::Result<bool> {
        let message = match heard {
            Heard::Answer {
                owner,
                asked_at,
                status,
                metadata,
            } => {
                let asked_again = self.questions.remove(&owner) == Some(true);
                let Some(player) = players.get_mut(&owner) else {
                    return Ok(false);
                };
                // A signal or a new registration since the question says more than the answer.
                let mut changed = false;
                if player.status_at <= asked_at {
                    player.status = status;
                    changed = true;
                }
                if player.metadata_at <= asked_at {
                    player.metadata = metadata;
                    changed = true;
                }
                if asked_again {
                    self.ask(owner);
                }
                return Ok(changed);
            }
            Heard::Signal(message) => message?,
        };
        self.clock += 1;
        let header = message.header();
        let sender = header.sender().map(|s| s.to_string()).unwrap_or_default();
        match header.member().map(|m| m.as_str()) {
            // Only the bus says who owns a name; anyone could send this signal.
            Some("NameOwnerChanged") if sender == BUS => {
                let Ok((name, old, new)) = message.body().deserialize::<(String, String, String)>()
                else {
                    return Ok(false);
                };
                if !name.starts_with(PLAYER_PREFIX) {
                    return Ok(false);
                }
                players.remove(&old);
                if !new.is_empty() {
                    self.appeared(players, new, name);
                }
                Ok(true)
            }
            // A player's own changes count only from the connection that owns its name.
            Some("PropertiesChanged") => {
                let Some(player) = players.get_mut(&sender) else {
                    return Ok(false);
                };
                let Ok((_, mut changed, invalidated)) =
                    message
                        .body()
                        .deserialize::<(String, HashMap<String, OwnedValue>, Vec<String>)>()
                else {
                    return Ok(false);
                };
                if let Some(status) = changed.remove("PlaybackStatus") {
                    player.status = String::try_from(status).ok();
                    player.status_at = self.clock;
                }
                if let Some(metadata) = changed.remove("Metadata") {
                    player.metadata = HashMap::try_from(metadata).unwrap_or_default();
                    player.metadata_at = self.clock;
                }
                if !invalidated.is_empty() {
                    self.ask(sender);
                }
                Ok(true)
            }
            _ => Ok(false),
        }
    }

    /// Notes a player whose name `owner` took, and asks it what it plays.
    fn appeared(&mut self, players: &mut BTreeMap<String, Player>, owner: String, name: String) {
        self.clock += 1;
        players.insert(
            owner.clone(),
            Player {
                name,
                status: None,
                metadata: HashMap::new(),
                status_at: self.clock,
                metadata_at: self.clock,
            },
        );
        self.ask(owner);
    }

    /// Asks the player at `owner` for its status and track, on a thread of its own, unless a
    /// question to it is still in flight: then its answer brings one more question.
    fn ask(&mut self, owner: String) {
        if let Some(again) = self.questions.get_mut(&owner) {
            *again = true;
            return;
        }
        self.questions.insert(owner.clone(), false);
        let asked_at = self.clock;
        let (bus, inbox) = (self.bus.clone(), self.inbox.clone());
        let asked = owner.clone();
        let question = thread::Builder::new().spawn(move || {
            let proxy: Option<Proxy> = zbus::blocking::proxy::Builder::new(&bus)
                .destination(owner.clone())
                .and_then(|b| b.path(PLAYER_PATH))
                .and_then(|b| b.interface(PLAYER_IFACE))
                .map(|b| b.cache_properties(CacheProperties::No))
                .and_then(|b| b.build())
                .ok();
            let status = proxy
                .as_ref()
                .and_then(|p| p.get_property("PlaybackStatus").ok());
            let metadata = proxy
                .as_ref()
                .and_then(|p| p.get_property("Metadata").ok())
                .unwrap_or_default();
            let _ = inbox.send(Heard::Answer {
                owner,
                asked_at,
                status,
                metadata,
            });
        });
        if let Err(e) = question {
            // No answer will come: the player's next signal asks again.
            eprintln!("cockpit-host: cannot ask {asked} for its track: {e}");
            self.questions.remove(&asked);
        }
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
