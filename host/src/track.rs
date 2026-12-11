//! The playing track, from MPRIS players on the D-Bus session bus. It follows their signals: a
//! player that appears, quits, seeks or changes its track, status or rate wakes it. Only the
//! position goes unannounced, so a playing player is asked for it again at each beat.

use std::collections::{BTreeMap, HashMap};
use std::sync::mpsc::{self, Receiver, Sender};
use std::sync::{Arc, Condvar, Mutex};
use std::thread;
use std::time::{Duration, Instant};

use serde::Serialize;
use zbus::fdo::DBusProxy;
use zbus::message::{Sequence, Type};
use zbus::{Connection, MatchRule, Message, MessageStream, OwnedVariant};

use crate::bus;

const PLAYER_PREFIX: &str = "org.mpris.MediaPlayer2.";
const PLAYER_PATH: &str = "/org/mpris/MediaPlayer2";
const PLAYER_IFACE: &str = "org.mpris.MediaPlayer2.Player";
const PROPERTIES_IFACE: &str = "org.freedesktop.DBus.Properties";
/// How long a player may take to answer before the Host passes over it.
const ANSWER: Duration = Duration::from_secs(2);

/// A move of the position this far from where it was heading is a seek, which is news; less is
/// the drift of two clocks, which the next Snapshot corrects quietly.
const SEEK: Duration = Duration::from_secs(1);

/// What is playing, as a player's MPRIS metadata gives it, and where it has got to.
#[derive(Clone, Debug, PartialEq)]
pub struct Track {
    pub title: String,
    pub artists: Vec<String>,
    pub album: Option<String>,
    /// False while the player is paused.
    pub playing: bool,
    /// Where the player last said it was; None when it gives no position.
    pub position: Option<Position>,
    /// The track's length in µs; None when the player gives none, or 0, as a live stream does.
    pub length_us: Option<i64>,
    /// How many seeks the player has said it made: a seek is news, however short.
    pub seeks: u64,
    /// Where its album art is, from its `mpris:artUrl`; None when the player names none.
    pub art_url: Option<String>,
}

/// Where a player said it was in its track, and when.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Position {
    pub us: i64,
    pub at: Instant,
    /// The rate it plays at, 1 at normal speed: 1 when it gives none.
    pub rate: f64,
}

impl Position {
    /// Where it has got to at `now`, in µs: run on at its rate while it plays, never before the
    /// start. The one projection of a position, for the Host's own players and its Snapshots.
    fn run_on(&self, now: Instant, playing: bool) -> f64 {
        let ran = if playing {
            now.saturating_duration_since(self.at).as_secs_f64() * 1e6 * self.rate
        } else {
            0.0
        };
        (self.us as f64 + ran).max(0.0)
    }
}

/// The track as one Snapshot carries it, its position true at the Snapshot's time.
#[derive(Debug, PartialEq, Serialize)]
pub struct Shown<'a> {
    pub title: &'a str,
    #[serde(skip_serializing_if = "<[String]>::is_empty")]
    pub artists: &'a [String],
    #[serde(skip_serializing_if = "Option::is_none")]
    pub album: Option<&'a str>,
    pub playing: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub position_ms: Option<i64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub length_ms: Option<i64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub rate: Option<f64>,
    /// Its colours for the deck's glow, once the Host has them for this track.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub colours: Option<&'a [String]>,
}

impl Track {
    /// Where the track is at `now`, in µs: the last position the player gave, run on at its rate
    /// while it plays, within the track.
    pub fn position_us(&self, now: Instant) -> Option<i64> {
        let us = self.position?.run_on(now, self.playing);
        let us = self.length_us.map_or(us, |length| us.min(length as f64));
        Some(us as i64)
    }

    /// The track as a Snapshot generated at `now` carries it.
    pub fn at(&self, now: Instant) -> Shown<'_> {
        Shown {
            title: &self.title,
            artists: &self.artists,
            album: self.album.as_deref(),
            playing: self.playing,
            position_ms: self.position_us(now).map(|us| us / 1000),
            // Under a millisecond is still a recording's: as short as a Snapshot can carry.
            length_ms: self.length_us.map(|us| (us / 1000).max(1)),
            rate: self.position.map(|position| position.rate),
            colours: None,
        }
    }

    /// What its colours are drawn from.
    pub fn identity(&self) -> crate::art::Identity {
        crate::art::Identity {
            title: self.title.clone(),
            artists: self.artists.clone(),
            album: self.album.clone(),
            art_url: self.art_url.clone(),
        }
    }
}

/// Whether `new` says more than `old` did at `now`: another track or status, a seek the player
/// said it made, or a position that moved off its course. A position read again on its course is
/// no news.
pub fn news(old: Option<&Track>, new: Option<&Track>, now: Instant) -> bool {
    let (Some(old), Some(new)) = (old, new) else {
        return old.is_some() != new.is_some();
    };
    let listing = |t: &Track| {
        (
            t.title.clone(),
            t.artists.clone(),
            t.album.clone(),
            t.playing,
            t.length_us,
            t.position.map(|p| p.rate),
            t.seeks,
        )
    };
    if listing(old) != listing(new) {
        return true;
    }
    match (old.position_us(now), new.position_us(now)) {
        (Some(was), Some(is)) => (is - was).unsigned_abs() > SEEK.as_micros() as u64,
        (was, is) => was.is_some() != is.is_some(),
    }
}

/// Asks the watcher to read the position of each playing player again: the Host's beat, since
/// players do not announce their position as it runs on.
#[derive(Clone)]
pub struct Beats(Sender<Heard>);

impl Beats {
    pub fn beat(&self) {
        let _ = self.0.send(Heard::Beat);
    }
}

/// A button on the player whose track the Snapshots carry, as MPRIS names its method.
#[derive(Clone, Copy, Debug)]
pub enum Button {
    PlayPause,
    Next,
    Previous,
}

impl Button {
    fn method(self) -> &'static str {
        match self {
            Button::PlayPause => "PlayPause",
            Button::Next => "Next",
            Button::Previous => "Previous",
        }
    }
}

/// Presses the buttons of the player the watcher follows, the one whose track the Snapshots
/// carry. It reaches no other player.
#[derive(Clone)]
pub struct Remote {
    /// The watcher's session bus, once it has connected.
    bus: Arc<Mutex<Option<Connection>>>,
    following: Following,
}

impl Remote {
    /// Calls `button`'s method on the followed player, waiting for its answer at most as long as
    /// the watcher waits on a player, or says in a few words why not: it did not answer in time,
    /// it answered with an error, or the bus could not reach it. With no player followed it calls
    /// nothing.
    pub fn press(&self, button: Button) -> Result<(), String> {
        let bus = self.bus.lock().unwrap_or_else(|e| e.into_inner()).clone();
        let (Some(bus), Some(owner)) = (bus, self.following.get()) else {
            return Err("nothing playing".to_string());
        };
        zbus::block_on(bus.call_method(
            Some(owner.as_str()),
            PLAYER_PATH,
            Some(PLAYER_IFACE),
            button.method(),
            &(),
        ))
        .map(drop)
        .map_err(|e| {
            eprintln!(
                "cockpit-host: {owner} did not take {}: {e}",
                button.method()
            );
            match e {
                zbus::Error::InputOutput(e) if e.kind() == std::io::ErrorKind::TimedOut => {
                    "the player did not answer"
                }
                // The bus's own word that the player let the call time out.
                zbus::Error::FDO(e)
                    if matches!(
                        *e,
                        zbus::fdo::Error::NoReply(_) | zbus::fdo::Error::TimedOut(_)
                    ) =>
                {
                    "the player did not answer"
                }
                zbus::Error::MethodError(..) | zbus::Error::FDO(_) => "the player refused",
                _ => "cannot reach the player",
            }
            .to_string()
        })
    }
}

/// Calls `report` with the track on the session bus each time it changes, on its own thread,
/// until `report` returns false. Its D-Bus calls run in `zbus::block_on` on the threads that make
/// them, and a thread of its own reads the bus's messages for it. Without a session bus there is
/// never a track, nor a player to press a button on.
pub fn watch(report: impl Fn(Option<Track>) -> bool + Send + 'static) -> (Beats, Remote) {
    let (inbox, heard) = mpsc::channel();
    let beats = Beats(inbox.clone());
    let remote = Remote {
        bus: Arc::default(),
        following: Following::default(),
    };
    let (slot, following) = (remote.bus.clone(), remote.following.clone());
    thread::spawn(move || {
        if let Err(e) = follow(&report, inbox, heard, &slot, following.clone()) {
            eprintln!("cockpit-host: no playing track: {e}");
            following.set(None);
            report(None);
        }
    });
    (beats, remote)
}

/// One player as its signals and answers left it.
struct Player {
    /// Its MPRIS bus name, which orders the players.
    name: String,
    status: Option<String>,
    metadata: HashMap<String, OwnedVariant>,
    rate: Option<f64>,
    /// Where it said it was in its track, in µs, and when; None when it gives no position.
    position: Option<(i64, Instant)>,
    /// When `status`, `metadata`, `rate` and `position` were last set or said to have changed,
    /// by the watcher's clock: an answer to a question asked before then is older than they are.
    status_at: u64,
    metadata_at: u64,
    rate_at: u64,
    position_at: u64,
    /// The seeks it has said it made.
    seeks: u64,
}

impl Player {
    fn playing(&self) -> bool {
        self.status.as_deref() == Some("Playing")
    }

    /// Moves the position it said on to `now` at its rate while it played, so a change of status
    /// or rate goes on from where the track got to, until its answer says exactly.
    fn settle(&mut self, now: Instant, clock: u64) {
        let Some((us, at)) = self.position else {
            return;
        };
        if self.playing() {
            let rate = rate(self.rate);
            let us = Position { us, at, rate }.run_on(now, true);
            self.position = Some((us as i64, now));
            self.position_at = clock;
        }
    }
}

/// How far the forwarding of signals to the watcher has got through what the bus connection
/// received, and whether it has ended. An answer waits until it has passed the answer's last
/// reply, so the watcher takes every signal the player sent before that reply ahead of the
/// answer, as the bus ordered them. The reply is itself among what is forwarded, so the wait ends
/// as soon as the forwarding reaches it, however long that takes; it never gives up early, since
/// an answer let through ahead of a signal could pair one track with another's position.
#[derive(Clone, Default)]
struct Fence(Arc<(Mutex<(Sequence, bool)>, Condvar)>);

impl Fence {
    fn passed(&self, at: Sequence) {
        self.update(|(forwarded, _)| *forwarded = (*forwarded).max(at));
    }

    /// The forwarding has ended: no signal will come, so no answer waits on one.
    fn close(&self) {
        self.update(|(_, closed)| *closed = true);
    }

    fn update(&self, change: impl FnOnce(&mut (Sequence, bool))) {
        let (state, moved) = &*self.0;
        change(&mut state.lock().unwrap_or_else(|e| e.into_inner()));
        moved.notify_all();
    }

    /// Waits until the forwarding has passed `at`, or has ended.
    fn wait_past(&self, at: Sequence) {
        let (state, moved) = &*self.0;
        let state = state.lock().unwrap_or_else(|e| e.into_inner());
        drop(moved.wait_while(state, |(forwarded, closed)| *forwarded < at && !*closed));
    }
}

/// A player's rate as the Host runs its position on: 1 when it gives none it can use.
fn rate(rate: Option<f64>) -> f64 {
    rate.filter(|rate| rate.is_finite()).unwrap_or(1.0)
}

/// What reaches the watcher: a signal, a player's answer to being asked, or the Host's beat.
enum Heard {
    Signal(zbus::Result<Message>),
    Answer {
        owner: String,
        /// The watcher's clock when the player was asked.
        asked_at: u64,
        /// Whether it was asked as the player followed: where it is, not only what it plays.
        asked_as_followed: bool,
        /// Its status and metadata, when the question asked for them.
        listing: Option<(Option<String>, HashMap<String, OwnedVariant>)>,
        /// Its rate, when the question asked for it.
        rate: Option<Option<f64>>,
        /// Where it is in its track, in µs, and when, when the question asked for it.
        position: Option<Option<(i64, Instant)>>,
    },
    Beat,
}

/// What a question asks a player: what it plays (its status and track), its rate, where its
/// track has got to, or any of them together.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
struct Ask {
    listing: bool,
    rate: bool,
    position: bool,
}

impl Ask {
    /// Its status and track.
    const LISTING: Ask = Ask {
        listing: true,
        rate: false,
        position: false,
    };
    /// Where its track has got to, and nothing else: the beat's one read.
    const POSITION: Ask = Ask {
        listing: false,
        rate: false,
        position: true,
    };
    /// Where its track has got to, and at what rate, for a change it signalled.
    const PLAYBACK: Ask = Ask {
        listing: false,
        rate: true,
        position: true,
    };
    const ALL: Ask = Ask {
        listing: true,
        rate: true,
        position: true,
    };

    /// What asks both.
    fn and(self, other: Ask) -> Ask {
        Ask {
            listing: self.listing || other.listing,
            rate: self.rate || other.rate,
            position: self.position || other.position,
        }
    }

    /// What of it a player the Host does not follow is asked: only what it plays.
    fn unfollowed(self) -> Option<Ask> {
        self.listing.then_some(Ask::LISTING)
    }
}

/// The bus itself, the only sender whose word on names counts.
const BUS: &str = "org.freedesktop.DBus";

fn follow(
    report: &dyn Fn(Option<Track>) -> bool,
    inbox: Sender<Heard>,
    heard: Receiver<Heard>,
    slot: &Mutex<Option<Connection>>,
    following: Following,
) -> zbus::Result<()> {
    let (bus, dbus, mut signals) = zbus::block_on(async {
        let bus = zbus::connection::Builder::session()
            .method_timeout(ANSWER)
            .build()
            .await?;
        *slot.lock().unwrap_or_else(|e| e.into_inner()) = Some(bus.clone());
        let dbus = DBusProxy::new(&bus).await?;
        let owners = MatchRule::builder()
            .msg_type(Type::Signal)
            .sender(BUS)
            .interface(BUS)
            .member("NameOwnerChanged")
            .arg0ns("org.mpris.MediaPlayer2")
            .build()?;
        let changes = MatchRule::builder()
            .msg_type(Type::Signal)
            .interface("org.freedesktop.DBus.Properties")
            .member("PropertiesChanged")
            .path(PLAYER_PATH)
            .arg(0, PLAYER_IFACE)
            .build()?;
        let seeks = MatchRule::builder()
            .msg_type(Type::Signal)
            .interface(PLAYER_IFACE)
            .member("Seeked")
            .path(PLAYER_PATH)
            .build()?;
        let signals = MessageStream::from(&bus);
        // Listening before the first look, so no change falls between the two.
        dbus.add_match_rule(owners).await?;
        dbus.add_match_rule(changes).await?;
        dbus.add_match_rule(seeks).await?;
        zbus::Result::Ok((bus, dbus, signals))
    })?;
    let mut watcher = Watcher {
        bus,
        inbox,
        fence: Fence::default(),
        clock: 0,
        questions: HashMap::new(),
        due: BTreeMap::new(),
        following,
    };
    let (forward, fence) = (watcher.inbox.clone(), watcher.fence.clone());
    thread::spawn(move || {
        zbus::block_on(async {
            while let Some(message) = bus::next(&mut signals).await {
                let at = message.as_ref().ok().map(Message::recv_position);
                if forward.send(Heard::Signal(message)).is_err() {
                    break;
                }
                if let Some(at) = at {
                    fence.passed(at);
                }
            }
        });
        fence.close();
    });
    // Players by their unique bus name, which their signals come from.
    let mut players: BTreeMap<String, Player> = BTreeMap::new();
    let found = zbus::block_on(async {
        let mut found = Vec::new();
        for name in dbus.list_names().await? {
            if name.starts_with(PLAYER_PREFIX)
                && let Ok(owner) = dbus.get_name_owner(name.as_ref()).await
            {
                found.push((owner.to_string(), name.to_string()));
            }
        }
        zbus::Result::Ok(found)
    })?;
    for (owner, name) in found {
        watcher.appeared(&mut players, owner, name);
    }
    watcher.ask_due(None, false);
    let mut shown = None;
    for heard in heard {
        if !watcher.take(&mut players, heard)? {
            continue;
        }
        let now = followed(&players).map(|(_, track)| track);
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
    /// How far the signals have been forwarded, which each answer waits on.
    fence: Fence,
    /// Ticks once for each signal and each player that appears, so it orders what the watcher
    /// learns against the questions it asks.
    clock: u64,
    /// The connections with a question in flight, each with what it must be asked again for,
    /// once that answer is in, when it changed since. A connection is asked one question at a
    /// time, however often it signals.
    questions: HashMap<String, Option<Ask>>,
    /// What the signal or answer being taken in wants asked, of whom, once it is all in.
    due: BTreeMap<String, Ask>,
    /// The connection of the player whose track the Snapshots carry, as the watcher last took
    /// it in, which a question reads before each of its reads of where a player is.
    following: Following,
}

/// The connection of the player the Host follows, shared with the questions in flight: one sent
/// to a player that is no longer followed by the time it would ask where it is asks no more.
#[derive(Clone, Default)]
struct Following(Arc<Mutex<Option<String>>>);

impl Following {
    fn set(&self, owner: Option<&str>) {
        *self.0.lock().unwrap_or_else(|e| e.into_inner()) = owner.map(str::to_string);
    }

    fn get(&self) -> Option<String> {
        self.0.lock().unwrap_or_else(|e| e.into_inner()).clone()
    }

    fn is(&self, owner: &str) -> bool {
        self.0.lock().unwrap_or_else(|e| e.into_inner()).as_deref() == Some(owner)
    }
}

impl Watcher {
    /// Takes in one signal or answer; true when it may have changed the track. Nothing here
    /// waits on a player: they are asked on threads of their own, so a slow one holds back
    /// no other player's change.
    fn take(&mut self, players: &mut BTreeMap<String, Player>, heard: Heard) -> zbus::Result<bool> {
        let before = followed(players).map(|(owner, _)| owner.to_string());
        let changed = self.hear(players, heard)?;
        let after = followed(players).map(|(owner, _)| owner.to_string());
        let newly = after != before;
        self.following.set(after.as_deref());
        self.ask_due(after.as_deref(), newly);
        Ok(changed)
    }

    /// Asks what is due. Only the player whose track the Snapshots carry is asked where it is
    /// (its rate and position); any other only what it plays, which says whether it comes to be
    /// followed. One that has just come to be is asked where it is.
    fn ask_due(&mut self, following: Option<&str>, newly: bool) {
        if newly && let Some(owner) = following {
            self.want(owner.to_string(), Ask::PLAYBACK);
        }
        for (owner, ask) in std::mem::take(&mut self.due) {
            let ask = if following == Some(owner.as_str()) {
                Some(ask)
            } else {
                ask.unfollowed()
            };
            if let Some(ask) = ask {
                self.ask(owner, ask);
            }
        }
    }

    /// Notes that the player at `owner` is to be asked what `ask` says, once all is in.
    fn want(&mut self, owner: String, ask: Ask) {
        self.due
            .entry(owner)
            .and_modify(|due| *due = due.and(ask))
            .or_insert(ask);
    }

    /// Takes in one signal or answer, as [Self::take] does, noting what it wants asked.
    fn hear(&mut self, players: &mut BTreeMap<String, Player>, heard: Heard) -> zbus::Result<bool> {
        let message = match heard {
            Heard::Answer {
                owner,
                asked_at,
                asked_as_followed,
                listing,
                rate,
                position,
            } => {
                let again = self.questions.remove(&owner).flatten();
                let is_owner_followed = |players: &BTreeMap<String, Player>| {
                    followed(players).is_some_and(|(followed, _)| followed == owner)
                };
                // An answer from a player that has stopped being followed since it was asked is
                // dropped whole: what it plays as well as where it is, so it cannot take the
                // follow back with what it said before. It is asked again what it plays.
                if asked_as_followed && !is_owner_followed(players) {
                    if players.contains_key(&owner) {
                        let ask = again.map_or(Ask::LISTING, |again| again.and(Ask::LISTING));
                        self.want(owner, ask);
                    }
                    return Ok(false);
                }
                let Some(player) = players.get_mut(&owner) else {
                    return Ok(false);
                };
                // A signal or a new registration since the question says more than the answer.
                let mut changed = false;
                if let Some((status, metadata)) = listing {
                    if player.status_at <= asked_at {
                        player.status = status;
                        changed = true;
                    }
                    if player.metadata_at <= asked_at {
                        // A position is the track's it was read with: one kept from before a new
                        // track, and newer than this answer, is no longer anyone's.
                        if !same_track(&player.metadata, &metadata) && player.position_at > asked_at
                        {
                            player.position = None;
                        }
                        player.metadata = metadata;
                        changed = true;
                    }
                }
                // Where it is counts only while it is still the player followed once what it
                // plays is taken in.
                let accept_playback = asked_as_followed && is_owner_followed(players);
                if let Some(player) = players.get_mut(&owner).filter(|_| accept_playback) {
                    if let Some(rate) = rate
                        && player.rate_at <= asked_at
                    {
                        player.rate = rate;
                        changed = true;
                    }
                    if let Some(position) = position
                        && player.position_at <= asked_at
                    {
                        player.position = position;
                        changed = true;
                    }
                }
                if let Some(again) = again {
                    self.want(owner, again);
                }
                return Ok(changed);
            }
            // Only the player whose track the Snapshots carry is asked, only while it plays, and
            // only at the beat: one that comes while it is being asked is no question of its own,
            // since that answer is as new, and kept for later it could poll in Standby.
            Heard::Beat => {
                if let Some((owner, track)) = followed(players)
                    && track.playing
                    && !self.questions.contains_key(owner)
                {
                    self.want(owner.to_string(), Ask::POSITION);
                }
                return Ok(false);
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
                        .deserialize::<(String, HashMap<String, OwnedVariant>, Vec<String>)>()
                else {
                    return Ok(false);
                };
                let (status, metadata, rate) = (
                    changed.remove("PlaybackStatus"),
                    changed.remove("Metadata"),
                    changed.remove("Rate"),
                );
                // Its position is never announced: a change of track, status or rate is asked
                // about. Until the answer the position runs on as it did; a new track has none.
                let moved = status.is_some() || metadata.is_some() || rate.is_some();
                if status.is_some() || rate.is_some() {
                    player.settle(Instant::now(), self.clock);
                }
                if let Some(status) = status {
                    player.status = String::try_from(status).ok();
                    player.status_at = self.clock;
                }
                if let Some(metadata) = metadata {
                    let metadata = HashMap::try_from(metadata).unwrap_or_default();
                    if !same_track(&player.metadata, &metadata) {
                        player.position = None;
                        player.position_at = self.clock;
                    }
                    player.metadata = metadata;
                    player.metadata_at = self.clock;
                }
                if let Some(rate) = rate {
                    player.rate = f64::try_from(rate).ok();
                    player.rate_at = self.clock;
                }
                // A property said to have changed, without its value, makes an answer asked
                // before it stale for that property; a new track, for its position too. Such an
                // answer leaves them as they were, and the question this asks says what they are.
                for property in &invalidated {
                    match property.as_str() {
                        "PlaybackStatus" => player.status_at = self.clock,
                        "Metadata" => {
                            player.metadata_at = self.clock;
                            player.position_at = self.clock;
                        }
                        "Rate" => player.rate_at = self.clock,
                        "Position" => player.position_at = self.clock,
                        _ => {}
                    }
                }
                if !invalidated.is_empty() {
                    self.want(sender, Ask::ALL);
                } else if moved {
                    self.want(sender, Ask::PLAYBACK);
                }
                Ok(true)
            }
            // A seek says where it went, which the position is until the player is asked, as
            // for any other position: a player not followed is not, until it comes to be.
            Some("Seeked") if header.interface().map(|i| i.as_str()) == Some(PLAYER_IFACE) => {
                let Some(player) = players.get_mut(&sender) else {
                    return Ok(false);
                };
                // Where it was is no longer anyone's: an answer read before the seek leaves it.
                // The seek is news at once, however long the player takes to answer.
                player.seeks += 1;
                player.position_at = self.clock;
                // Taken only from a player that has said where it is: one without a position, or
                // a new track it has yet to say it for, gets none from a signal.
                if player.position.is_some() {
                    player.position = message
                        .body()
                        .deserialize::<i64>()
                        .ok()
                        .map(|us| (us, Instant::now()));
                }
                self.want(sender, Ask::PLAYBACK);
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
                rate: None,
                position: None,
                status_at: self.clock,
                metadata_at: self.clock,
                rate_at: self.clock,
                position_at: self.clock,
                seeks: 0,
            },
        );
        self.want(owner, Ask::ALL);
    }

    /// Asks the player at `owner` what `ask` says, on a thread of its own, unless a question to
    /// it is still in flight: then its answer brings one more question, for all that was asked.
    fn ask(&mut self, owner: String, ask: Ask) {
        if let Some(again) = self.questions.get_mut(&owner) {
            *again = Some(again.map_or(ask, |again| again.and(ask)));
            return;
        }
        self.questions.insert(owner.clone(), None);
        let asked_at = self.clock;
        let (bus, inbox, fence) = (self.bus.clone(), self.inbox.clone(), self.fence.clone());
        let following = self.following.clone();
        let asked = owner.clone();
        let question = thread::Builder::new().spawn(move || {
            // Where the last reply came in the bus connection's stream.
            let mut last = None;
            let (listing, rate, position) = zbus::block_on(async {
                let listing = if ask.listing {
                    let status = get(&bus, &owner, "PlaybackStatus", &mut last)
                        .await
                        .and_then(|v| String::try_from(v).ok());
                    let metadata = get(&bus, &owner, "Metadata", &mut last)
                        .await
                        .and_then(|v| HashMap::try_from(v).ok())
                        .unwrap_or_default();
                    Some((status, metadata))
                } else {
                    None
                };
                // Where it is, only while it is the player followed, which it may have stopped
                // being since it was asked, or since its last reply: then it is asked no more.
                let rate = if ask.rate && following.is(&owner) {
                    Some(
                        get(&bus, &owner, "Rate", &mut last)
                            .await
                            .and_then(|v| f64::try_from(v).ok()),
                    )
                } else {
                    None
                };
                // Asked last, and timed as it answers, so it runs on from the moment it was true.
                let position = if ask.position && following.is(&owner) {
                    Some(
                        get(&bus, &owner, "Position", &mut last)
                            .await
                            .and_then(|v| i64::try_from(v).ok())
                            .map(|us| (us, Instant::now())),
                    )
                } else {
                    None
                };
                (listing, rate, position)
            });
            // Whatever the player signalled before its last reply goes to the watcher first.
            if let Some(last) = last {
                fence.wait_past(last);
            }
            let _ = inbox.send(Heard::Answer {
                owner,
                asked_at,
                asked_as_followed: ask.rate || ask.position,
                listing,
                rate,
                position,
            });
        });
        if let Err(e) = question {
            // No answer will come: the player's next signal asks again.
            eprintln!("cockpit-host: cannot ask {asked} for its track: {e}");
            self.questions.remove(&asked);
        }
    }
}

/// Asks the player at `owner` for its `property`, noting in `last` where its reply, an error reply
/// too, came in the bus connection's stream; None when it gives no value.
async fn get(
    bus: &Connection,
    owner: &str,
    property: &str,
    last: &mut Option<Sequence>,
) -> Option<OwnedVariant> {
    let reply = bus::call(
        bus,
        owner,
        PLAYER_PATH,
        PROPERTIES_IFACE,
        "Get",
        &(PLAYER_IFACE, property),
    )
    .await
    .ok()?;
    *last = Some(reply.recv_position());
    if reply.message_type() != Type::MethodReturn {
        return None;
    }
    reply.body().deserialize::<OwnedVariant>().ok()
}

/// The track the Snapshots carry, with its player's connection: the first playing player's by
/// name, else the first paused one's.
fn followed(players: &BTreeMap<String, Player>) -> Option<(&str, Track)> {
    let mut tracks: Vec<(&str, &str, Track)> = players
        .iter()
        .filter_map(|(owner, player)| Some((player.name.as_str(), owner.as_str(), track(player)?)))
        .collect();
    tracks.sort_by(|a, b| a.0.cmp(b.0));
    let first_playing = tracks.iter().position(|(_, _, track)| track.playing);
    let (_, owner, track) = tracks.into_iter().nth(first_playing.unwrap_or(0))?;
    Some((owner, track))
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
    // The spec says a 64-bit integer; some players send it unsigned.
    let length_us = metadata.get("mpris:length").and_then(|value| {
        i64::try_from(value.try_clone().ok()?)
            .ok()
            .or_else(|| i64::try_from(u64::try_from(value.try_clone().ok()?).ok()?).ok())
    });
    Some(Track {
        title: text("xesam:title")?,
        artists,
        album: text("xesam:album"),
        playing,
        position: player.position.map(|(us, at)| Position {
            us: us.max(0),
            at,
            rate: rate(player.rate),
        }),
        length_us: length_us.filter(|&us| us > 0),
        seeks: player.seeks,
        art_url: text("mpris:artUrl"),
    })
}

/// Whether two of a player's metadata name the same track: its id, address, title, artists, album
/// and length, so a recording that looks the same but runs another length is another track, as
/// the app takes it.
fn same_track(a: &HashMap<String, OwnedVariant>, b: &HashMap<String, OwnedVariant>) -> bool {
    [
        "mpris:trackid",
        "xesam:url",
        "xesam:title",
        "xesam:artist",
        "xesam:album",
        "mpris:length",
    ]
    .iter()
    .all(|key| a.get(*key) == b.get(*key))
}
