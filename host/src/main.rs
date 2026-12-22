//! The CockPit Host: while the tablet is plugged in, it measures the PC at its cadence (every
//! 2 s by default) and sends each Snapshot as one line of JSON to the app, over a link it dials through adb.

mod adb;
mod alerts;
mod art;
mod bus;
mod camera;
mod command;
mod config;
mod fans;
mod feed;
mod gpu;
mod measure;
mod presence;
mod pulse;
mod sound;
mod track;

use std::collections::VecDeque;
use std::io::{BufRead, BufReader, Read, Write};
use std::net::{Shutdown, TcpStream};
use std::os::fd::{AsRawFd, RawFd};
use std::path::PathBuf;
use std::process::ExitCode;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::mpsc::{self, RecvTimeoutError, Sender};
use std::sync::{Arc, Condvar, Mutex};
use std::thread;
use std::time::{Duration, Instant};

use serde::Serialize;
use serde_json::value::RawValue;

use alerts::{Alert, Judge, Thresholds, Tone};
use command::{Answer, Refused};
use config::{Config, TABLET_PORT};
use gpu::GpuSource;
use measure::{Meter, System};
use presence::Login;
use track::Track;

/// The least time between two dials of the app, so an app that keeps dropping its link is not
/// hammered.
const DIAL_PACE: Duration = Duration::from_secs(1);
/// How long the Host waits for Wayland's first word before it sends without it. logind's it
/// always waits for: each of its answers comes within its own timeout, or fails.
const PRESENCE_GRACE: Duration = Duration::from_secs(15);
/// How long the Host sleeps in Standby with nothing due; any event wakes it sooner.
const STANDBY_REST: Duration = Duration::from_secs(3600);
/// How often the Host measures in Standby, so an alert that arises or clears reaches the app.
const STANDBY_WATCH: Duration = Duration::from_secs(5);
const WRITE_TIMEOUT: Duration = Duration::from_secs(2);
/// How long a link's writer waits before it looks again whether a busy link has room for a Pulse.
const PULSE_PATIENCE: Duration = Duration::from_millis(20);
/// The most Commands that wait for the Host to carry them out, one Snapshot each.
const MAX_WAITING: usize = 64;

/// The waiting room for Commands: how many have been heard, on any link, and not yet carried out
/// or dropped. A link's listener takes a place for each Command before it hands it on, so the
/// event channel holds no more than the Host would keep.
#[derive(Default)]
struct Waiting(AtomicUsize);

/// One Command's place in the waiting room, given back when it is dropped: once the Command has
/// been carried out, or dropped unheard.
struct Place(Arc<Waiting>);

impl Waiting {
    /// A place for one more Command; None while MAX_WAITING wait.
    fn enter(self: &Arc<Self>) -> Option<Place> {
        self.0
            .try_update(Ordering::SeqCst, Ordering::SeqCst, |n| {
                (n < MAX_WAITING).then_some(n + 1)
            })
            .ok()
            .map(|_| Place(self.clone()))
    }
}

impl Drop for Place {
    fn drop(&mut self) {
        self.0.0.fetch_sub(1, Ordering::SeqCst);
    }
}

/// A Command heard up a link and not yet carried out, in its place in the waiting room.
struct Waiter {
    /// The outbox of the link it came up.
    link: Arc<Outbox>,
    line: Heard,
    _place: Place,
}

#[derive(Serialize)]
struct Snapshot<'a> {
    version: u32,
    generated_at: String,
    presence: Presence,
    system: System,
    #[serde(skip_serializing_if = "Option::is_none")]
    bar_feed: Option<BarFeed<'a>>,
    #[serde(skip_serializing_if = "Option::is_none")]
    track: Option<track::Shown<'a>>,
    /// The PC's local time zone at `generated_at`, so the clock reads as the PC's.
    #[serde(skip_serializing_if = "Option::is_none")]
    utc_offset_seconds: Option<libc::c_long>,
    /// What the CockPit calls out, critical first.
    alerts: &'a [Alert],
    /// The thresholds the alerts were judged with, for the app's gauges.
    thresholds: &'a Thresholds,
    /// The fans' mode and speeds; absent on a PC without Linuwu-Sense's fan control.
    #[serde(skip_serializing_if = "Option::is_none")]
    fans: Option<fans::Fans>,
    /// The answer to the last Command the app sent on this link.
    #[serde(skip_serializing_if = "Option::is_none")]
    answer: Option<&'a Answer>,
    /// The default output; absent when the PC has none, or PipeWire cannot say.
    #[serde(skip_serializing_if = "Option::is_none")]
    sound: Option<sound::Sound<'a>>,
}

/// Whether someone is at the PC, as the Snapshot names it.
#[derive(Clone, Copy, Debug, PartialEq, Serialize)]
#[serde(rename_all = "lowercase")]
enum Presence {
    Active,
    Idle,
    Locked,
}

impl Presence {
    fn name(self) -> &'static str {
        match self {
            Presence::Active => "active",
            Presence::Idle => "idle",
            Presence::Locked => "locked",
        }
    }
}

/// The factory's last good bar feed, relayed as it wrote it.
#[derive(Serialize)]
struct BarFeed<'a> {
    /// True when the runs since that feed failed.
    stale: bool,
    feed: &'a RawValue,
}

/// A line the app sent up a link, without its newline; Err for one longer than a Command may be.
type Heard = Result<Vec<u8>, ()>;

enum Event {
    Tablet(bool),
    /// The dial `call` has ended, with the app's link or why not.
    Dialled {
        call: Arc<adb::Call>,
        /// The dial looked for a leftover `adb reverse` first, and got an answer.
        swept: bool,
        result: Result<TcpStream, String>,
    },
    /// A link to the app has ended, from either side.
    Hangup,
    /// A Command from the link whose outbox is `link`, carried out on a thread of its own, has
    /// ended: how, and the sound as it left it, which must show `part`, what it set.
    Carried {
        link: Arc<Outbox>,
        id: String,
        part: sound::Part,
        result: Result<(), String>,
        reading: sound::Reading,
    },
    /// A `play_pause`, `next` or `previous` Command from the link whose outbox is `link`,
    /// carried out on a thread of its own, has ended, and how.
    Pressed {
        link: Arc<Outbox>,
        id: String,
        result: Result<(), String>,
    },
    /// A link's writer has taken the Snapshot that answers the last Command: the next may go
    /// ahead.
    AnswerTaken,
    /// The app sent a line up a link: a Command, or Err for a line longer than a Command may be.
    Command(Waiter),
    /// A bar feed run that started at `started` has ended.
    Feed {
        started: Instant,
        result: Result<Box<RawValue>, String>,
    },
    Track(Option<Track>),
    /// The colours read or derived for the track `for`, on a thread of its own.
    Colours {
        track: art::Identity,
        colours: Vec<String>,
    },
    /// The default output and the mic as PipeWire's subscriber read them on a change.
    Sound(sound::Reading),
    /// Whether the seat has gone without input for the configured time.
    Idle(bool),
    Login(presence::Login),
}

fn main() -> ExitCode {
    match run() {
        Ok(()) => ExitCode::SUCCESS,
        Err(e) => {
            eprintln!("cockpit-host: {e}");
            ExitCode::FAILURE
        }
    }
}

fn run() -> Result<(), String> {
    let path = config_path()?;
    let config = Config::load(&path)?;
    eprintln!("cockpit-host: watching for the tablet");

    let (events, inbox) = mpsc::channel();
    // Presence goes straight into the inbox, so a tick that takes in queued events sees
    // every change adb has reported by then.
    let tablet = events.clone();
    adb::track(config.serial.clone(), move |present| {
        tablet.send(Event::Tablet(present)).is_ok()
    });
    let tracks = events.clone();
    let (track_beats, remote) = track::watch(move |track| tracks.send(Event::Track(track)).is_ok());
    let idle = events.clone();
    presence::watch_idle(config.idle_after(), move |now| {
        idle.send(Event::Idle(now)).is_ok()
    });
    let login = events.clone();
    presence::watch_logind(move |news| login.send(Event::Login(news)).is_ok());
    let outputs = events.clone();
    sound::watch(move |output| outputs.send(Event::Sound(output)).is_ok());
    let pulse_link = PulseLink::default();
    let link = pulse_link.clone();
    let pulse = pulse::Pulse::start(move |line| link.post(line))
        .map_err(|e| format!("cannot start the pulse: {e}"))?;
    let camera = camera::Camera::start(config.root.clone());
    let mut host = Host {
        events,
        track: None,
        colours: Colours::default(),
        track_beats,
        remote,
        feed: Feed::default(),
        feed_timeout: Duration::from_secs(config.feed_timeout_seconds),
        cadence: config.cadence(),
        gpu: config.gpu(),
        serial: config.serial,
        root: config.root,
        app: None,
        live: None,
        next_dial: Instant::now(),
        idle: None,
        locked: None,
        started: Instant::now(),
        sleeping: None,
        news: true,
        judge: Judge::new(config.alerts),
        called: Vec::new(),
        backlight: None,
        answer: None,
        commands: VecDeque::new(),
        waiting: Arc::default(),
        unsent: false,
        fan_mode: None,
        output: sound::Reading::default(),
        carrying: false,
        pulse,
        pulse_link,
        camera,
        camera_in_use: false,
        camera_look: Instant::now(),
        camera_told: None,
    };
    loop {
        let event = match &host.live {
            Some(live) => inbox.recv_timeout(live.next.saturating_duration_since(Instant::now())),
            None => inbox.recv().map_err(|_| RecvTimeoutError::Disconnected),
        };
        match event {
            Ok(event) => host.handle(event),
            Err(RecvTimeoutError::Timeout) => host.tick(),
            Err(RecvTimeoutError::Disconnected) => return Err("the adb watcher stopped".into()),
        }
        host.follow_music();
    }
}

/// The tablet's presence, as the Host acts on it.
struct Live {
    /// None until the first tick after an arrival has taken a CPU sample.
    meter: Option<Meter>,
    next: Instant,
    /// The dial to the app under way, which the Host calls off when the tablet leaves or the PC
    /// is about to sleep.
    dial: Option<Arc<adb::Call>>,
    /// When the cadence next asks for a Snapshot while the PC is in use. A tick before it, for
    /// a dial, the feed or a hangup, measures and sends nothing unless there is news.
    beat: Instant,
    /// The dials since the last link have failed, which is logged once.
    failing: bool,
    /// A leftover `adb reverse` of the app's port has been looked for, and cleared, since the
    /// tablet arrived. Each dial looks first until one look gets an answer.
    swept: bool,
}

/// When the next dial may start, once a dial that started at `started` (if it got that far)
/// ended or was called off: a pace after the dial itself, however long the look for a reverse
/// before it took.
fn paced(next_dial: Instant, started: Option<Instant>) -> Instant {
    started.map_or(next_dial, |started| next_dial.max(started + DIAL_PACE))
}

/// The bar feed as the Host relays it.
#[derive(Default)]
struct Feed {
    last: Option<Box<RawValue>>,
    stale: bool,
    running: bool,
    /// When the next run may start: 30 s after the last one started; None before the first.
    next: Option<Instant>,
}

/// The colours of the track the Host sends: whose they are, and what they are once read.
#[derive(Default)]
struct Colours {
    /// The track whose colours are read, or being read; None without a track.
    track: Option<art::Identity>,
    /// Its colours, once read; None until then.
    colours: Option<Vec<String>>,
}

struct Host {
    /// For the work the Host hands to other threads, such as the bar feed's runs.
    events: Sender<Event>,
    feed: Feed,
    feed_timeout: Duration,
    /// How often the Host measures and sends while the PC is in use.
    cadence: Duration,
    track: Option<Track>,
    /// The track's colours, as far as the Host has them.
    colours: Colours,
    /// Asks the track's player where it is, at each beat while the PC is in use.
    track_beats: track::Beats,
    /// Presses play, pause or skip on the track's player, for a Command.
    remote: track::Remote,
    serial: String,
    root: PathBuf,
    gpu: GpuSource,
    /// The link to the tablet's app, while there is one. The Host dials it and keeps only one.
    app: Option<App>,
    /// Some while the tablet is present.
    live: Option<Live>,
    /// When the next dial may start: a second after the last one started. Kept across the
    /// tablet's comings and goings, so one that returns at once is not dialled at once.
    next_dial: Instant,
    /// Whether Wayland says the seat has gone without input for the idle time; None until it
    /// has said, or failed to.
    idle: Option<bool>,
    /// Whether logind says the user's session is locked; None until it has said, or failed to.
    locked: Option<bool>,
    /// When the Host started: past PRESENCE_GRACE it sends without Wayland's word.
    started: Instant,
    /// True between logind's word that the PC is about to sleep and its word that it woke: the
    /// Host keeps no link meanwhile and dials none. None until logind has first said the PC is
    /// awake, once the Host listens for sleep, or failed to.
    sleeping: Option<bool>,
    /// Something the app shows in Standby has changed since the last Snapshot. In Standby the
    /// Host sends only then, and on a link it has just dialled its first.
    news: bool,
    judge: Judge,
    /// The alerts (source and tone) the app last heard of: one that arises or clears is news.
    called: Vec<(String, Tone)>,
    /// The backlight the app last heard of: a change is news, so the tablet follows the PC's
    /// brightness in Standby too.
    backlight: Option<f64>,
    /// The answer to the last Command on the current link, which each Snapshot carries.
    answer: Option<Answer>,
    /// The Commands heard and not yet carried out, each with the link it came up. The Host
    /// carries out the next only once the last one's answer has gone out in a Snapshot and the
    /// link's writer has taken it, so each Command gets a Snapshot of its own, showing the PC as
    /// that Command left it, and a slow link holds back Commands, in their waiting room, rather
    /// than answers.
    commands: VecDeque<Waiter>,
    /// The waiting room every link's listener takes a place in for each Command it hears.
    waiting: Arc<Waiting>,
    /// The last answer has yet to go out in a Snapshot.
    unsent: bool,
    /// The Fan mode the app last heard of: a change, made here or elsewhere, is news.
    fan_mode: Option<fans::FanMode>,
    /// The default output as last read, here for a Command or on PipeWire's subscriber's word: a
    /// change is news. A read that ended before it, so knows less, is dropped.
    output: sound::Reading,
    /// A Command runs on a thread of its own: the next waits for it to end.
    carrying: bool,
    /// Listens to the default output's monitor while the app has a use for the Pulse.
    pulse: pulse::Pulse,
    /// Where its lines go.
    pulse_link: PulseLink,
    /// The camera switch, which reapplies the owner's last choice at start and whenever the
    /// camera reappears, on a thread of its own.
    camera: Arc<camera::Camera>,
    /// Whether a process held a video device open at the last look while the camera was on.
    camera_in_use: bool,
    /// When Standby may next look who holds a video device: at the pace it looks for alerts.
    camera_look: Instant,
    /// The camera the app last heard of: a change, made here or elsewhere, is news.
    camera_told: Option<camera::State>,
}

/// The link to the app. A thread of its own writes its lines, so an app that reads slowly or
/// not at all never holds up the Host, nor the PC that waits to sleep; another hears the link
/// end, so the Host dials again soon, at most once a second, in Standby too.
struct App {
    /// For shutting the link down, which also wakes a writer stuck in a write.
    stream: TcpStream,
    outbox: Arc<Outbox>,
    /// It has had no Snapshot yet.
    fresh: bool,
}

/// The link that takes the Pulse now, if any: shared with the Pulse's thread, whose lines go
/// straight to the link's outbox, so a slow measurement holds none up.
#[derive(Clone, Default)]
struct PulseLink(Arc<Mutex<Option<Arc<Outbox>>>>);

impl PulseLink {
    fn set(&self, link: Option<Arc<Outbox>>) {
        *self.0.lock().unwrap_or_else(|e| e.into_inner()) = link;
    }

    fn post(&self, line: Arc<str>) {
        if let Some(link) = &*self.0.lock().unwrap_or_else(|e| e.into_inner()) {
            link.post_pulse(line);
        }
    }
}

/// The lines an app's writer is to write next: at most one Snapshot that answers a Command, one
/// other and one Pulse, so a link however slow holds the Host to two Snapshots. Of the Snapshots that
/// answer no Command only the latest counts: one that arrives before the last was written
/// replaces it, so a slow app catches up on the news at once. A Snapshot that carries a
/// Command's answer is never replaced: the Host carries out the next Command only once the writer
/// has taken it, so every Command's answer reaches the app.
#[derive(Default)]
struct Outbox {
    slot: Mutex<Slot>,
    posted: Condvar,
}

#[derive(Default)]
struct Slot {
    /// The Snapshot that answers the last Command, until the writer takes it; written first.
    answer: Option<Arc<str>>,
    /// The latest Snapshot that answers no Command, newer than the answer, written after it.
    latest: Option<Arc<str>>,
    /// The latest Pulse, written once no Snapshot waits and the link has room; a newer one takes
    /// its place.
    pulse: Option<Arc<str>>,
    /// The writer has stopped, or is to stop: the link is gone.
    closed: bool,
}

impl Outbox {
    /// Queues `line` for the writer, in place of a line still waiting that answers no Command;
    /// false once the writer has stopped. A line that `answers` a Command may come only once the
    /// writer has taken the last one (`holds_answer` is false).
    fn post(&self, line: &Arc<str>, answers: bool) -> bool {
        let mut slot = self.slot.lock().unwrap_or_else(|e| e.into_inner());
        if slot.closed {
            return false;
        }
        if answers {
            debug_assert!(
                slot.answer.is_none(),
                "an answer was posted before the writer took the last"
            );
            // The answer's Snapshot is newer than the latest, which it makes old news.
            slot.latest = None;
            slot.answer = Some(line.clone());
        } else {
            slot.latest = Some(line.clone());
        }
        self.posted.notify_one();
        true
    }

    /// Queues a Pulse's line in place of one still waiting; nothing once the writer has stopped.
    fn post_pulse(&self, line: Arc<str>) {
        let mut slot = self.slot.lock().unwrap_or_else(|e| e.into_inner());
        if !slot.closed {
            slot.pulse = Some(line);
            self.posted.notify_one();
        }
    }

    /// True while a Snapshot that answers a Command waits for the writer to take it.
    fn holds_answer(&self) -> bool {
        self.slot
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .answer
            .is_some()
    }

    /// The next line to write, with whether it answers a Command, once there is one; None once
    /// the link is closed. A Pulse waits, and gives way to newer ones, until `has_room` says the
    /// link took all that was written before.
    fn next(&self, has_room: impl Fn() -> bool) -> Option<(Arc<str>, bool)> {
        let mut slot = self.slot.lock().unwrap_or_else(|e| e.into_inner());
        loop {
            if slot.closed {
                return None;
            }
            if let Some(line) = slot.answer.take() {
                return Some((line, true));
            }
            if let Some(line) = slot.latest.take() {
                return Some((line, false));
            }
            if slot.pulse.is_some() {
                if has_room() {
                    return slot.pulse.take().map(|line| (line, false));
                }
                (slot, _) = self
                    .posted
                    .wait_timeout(slot, PULSE_PATIENCE)
                    .unwrap_or_else(|e| e.into_inner());
                continue;
            }
            slot = self.posted.wait(slot).unwrap_or_else(|e| e.into_inner());
        }
    }
}

impl App {
    /// Keeps `stream` as the app's link, with its writer and its watcher started, the
    /// watcher sending `Hangup` to `events` once the link ends; an error when the stream
    /// cannot be shared or a thread cannot start (the link is then closed).
    fn start(
        stream: TcpStream,
        events: Sender<Event>,
        waiting: Arc<Waiting>,
    ) -> std::io::Result<App> {
        let _ = stream.set_nodelay(true);
        let _ = stream.set_write_timeout(Some(WRITE_TIMEOUT));
        let writer = stream.try_clone()?;
        let outbox = Arc::new(Outbox::default());
        let (shared, taken) = (outbox.clone(), events.clone());
        thread::Builder::new().spawn(move || write_lines(writer, &shared, &taken))?;
        // From here, dropping the app closes the link and stops its writer.
        let app = App {
            stream,
            outbox,
            fresh: true,
        };
        let watcher = app.stream.try_clone()?;
        let shared = app.outbox.clone();
        thread::Builder::new().spawn(move || {
            hear(watcher, &shared, &events, &waiting);
            let _ = events.send(Event::Hangup);
        })?;
        Ok(app)
    }

    /// Hands `line` to the writer, which keeps it whatever comes after when it `answers` a
    /// Command (one the writer has yet to take, `Outbox::holds_answer`, must come first); false
    /// once the writer has stopped.
    fn post(&self, line: &Arc<str>, answers: bool) -> bool {
        self.outbox.post(line, answers)
    }

    /// True when `link` is this link's outbox and the link is still open.
    fn hears(&self, link: &Arc<Outbox>) -> bool {
        Arc::ptr_eq(&self.outbox, link) && !self.closed()
    }

    fn closed(&self) -> bool {
        self.outbox
            .slot
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .closed
    }
}

impl Drop for App {
    /// Closes the link at once, whatever its writer is doing.
    fn drop(&mut self) {
        self.outbox
            .slot
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .closed = true;
        self.outbox.posted.notify_one();
        let _ = self.stream.shutdown(Shutdown::Both);
    }
}

/// The link's listener: hands each line the app sends up this link to the Host as a Command,
/// while there is a place for it in the waiting room, and returns once the link has ended, from
/// either side, marking it closed. A line past the room's limit is read and dropped, unanswered.
/// A line longer than a Command may be is read through to its end and handed on as Err; half a
/// line at the end of the link is dropped.
fn hear(stream: TcpStream, outbox: &Arc<Outbox>, events: &Sender<Event>, waiting: &Arc<Waiting>) {
    let mut reader = BufReader::new(stream);
    let mut line = Vec::new();
    loop {
        line.clear();
        match (&mut reader)
            .take(command::MAX_LINE as u64)
            .read_until(b'\n', &mut line)
        {
            Ok(0) | Err(_) => break,
            Ok(_) => {}
        }
        let heard = if line.last() == Some(&b'\n') {
            line.pop();
            Ok(std::mem::take(&mut line))
        } else if line.len() < command::MAX_LINE {
            // The link ended in the middle of a line.
            break;
        } else if skip_line(&mut reader) {
            Err(())
        } else {
            break;
        };
        // An app that sends faster than the Host answers loses what is past the room: those
        // Commands go unanswered, and their Controls flash back.
        let Some(place) = waiting.enter() else {
            continue;
        };
        let told = events.send(Event::Command(Waiter {
            link: outbox.clone(),
            line: heard,
            _place: place,
        }));
        if told.is_err() {
            break;
        }
    }
    outbox.slot.lock().unwrap_or_else(|e| e.into_inner()).closed = true;
    outbox.posted.notify_one();
}

/// Drops the Commands waiting from a link other than `app`'s, or from `app`'s once it has ended:
/// none of them will be carried out, so each gives its place in the waiting room back at once.
fn forget_unheard(commands: &mut VecDeque<Waiter>, app: Option<&App>) {
    commands.retain(|waiter| app.is_some_and(|app| app.hears(&waiter.link)));
}

/// Queues `waiter` to wait its turn. A `volume` Command still waiting from the same link gives
/// way, unanswered, to a newer one, as the drag that sent it has moved on; its place in the
/// waiting room is free again.
fn wait_turn(commands: &mut VecDeque<Waiter>, waiter: Waiter) {
    if sets_volume(&waiter.line) {
        commands.retain(|waiting| {
            !(Arc::ptr_eq(&waiting.link, &waiter.link) && sets_volume(&waiting.line))
        });
    }
    commands.push_back(waiter);
}

/// Whether `line` is a `volume` Command the Host would take.
fn sets_volume(line: &Heard) -> bool {
    line.as_deref().is_ok_and(|line| {
        command::parse(line)
            .is_ok_and(|command| matches!(command.action, command::Action::Volume(_)))
    })
}

/// Reads through to the end of the line under way; false when the link ends first.
fn skip_line(reader: &mut BufReader<TcpStream>) -> bool {
    loop {
        let (found, used) = match reader.fill_buf() {
            Ok([]) | Err(_) => return false,
            Ok(buffer) => match buffer.iter().position(|&b| b == b'\n') {
                Some(at) => (true, at + 1),
                None => (false, buffer.len()),
            },
        };
        reader.consume(used);
        if found {
            return true;
        }
    }
}

/// The link's writer: writes each line it is handed until a write fails or times out, or the
/// Host closes the link. It tells the Host each time it takes an answer, so the next Command may
/// go ahead.
fn write_lines(mut stream: TcpStream, outbox: &Outbox, events: &Sender<Event>) {
    let socket = stream.as_raw_fd();
    while let Some((line, answers)) = outbox.next(|| all_sent(socket)) {
        if answers && events.send(Event::AnswerTaken).is_err() {
            break;
        }
        if stream.write_all(line.as_bytes()).is_err() {
            break;
        }
    }
    outbox.slot.lock().unwrap_or_else(|e| e.into_inner()).closed = true;
    let _ = stream.shutdown(Shutdown::Both);
}

/// Whether the kernel holds nothing written to `socket` that its peer has yet to make room for: a
/// Pulse written then would only grow old behind it. True when the kernel cannot say.
fn all_sent(socket: RawFd) -> bool {
    let mut unsent: libc::c_int = 0;
    // SAFETY: SIOCOUTQNSD writes one int, which `unsent` holds.
    let told = unsafe { libc::ioctl(socket, SIOCOUTQNSD, &mut unsent) };
    told == -1 || unsent == 0
}

impl Host {
    /// Has the Pulse listen while a track plays, the app's link is up and has had a Snapshot, and
    /// someone is at the PC. Otherwise no capture runs, so the PC's audio device can sleep.
    fn follow_music(&mut self) {
        let link = self
            .app
            .as_ref()
            .filter(|app| !app.fresh && !app.closed())
            .map(|app| app.outbox.clone());
        let wanted = link.is_some()
            && self.presence() == Presence::Active
            && self.track.as_ref().is_some_and(|track| track.playing);
        self.pulse_link.set(link);
        self.pulse
            .listen(self.output.monitor.as_deref().filter(|_| wanted));
    }

    /// Takes in one event. Nothing here blocks, so presence is always current.
    fn handle(&mut self, event: Event) {
        match event {
            Event::Dialled {
                call,
                swept,
                result,
            } => self.dialled(&call, swept, result),
            Event::Hangup => {
                if self.app.as_ref().is_some_and(App::closed) {
                    eprintln!("cockpit-host: the app's link ended; dialling again");
                    self.app = None;
                }
                forget_unheard(&mut self.commands, self.app.as_ref());
                self.wake();
            }
            Event::AnswerTaken => self.next_command(),
            Event::Tablet(true) => {
                eprintln!("cockpit-host: tablet ready; dialling the app and measuring");
                let now = Instant::now();
                self.live = Some(Live {
                    meter: None,
                    next: now,
                    dial: None,
                    beat: now,
                    failing: false,
                    swept: false,
                });
                self.news = true;
            }
            Event::Command(waiter) => {
                // A line from a link that may no longer ask gives its place back at once.
                if self.hears(&waiter.link) {
                    wait_turn(&mut self.commands, waiter);
                }
                self.next_command();
            }
            Event::Feed { started, result } => self.feed_ended(started, result),
            Event::Track(track) => {
                // A position read again on its course goes out with the next beat; anything else
                // about the track, a seek included, is news.
                let news = track::news(self.track.as_ref(), track.as_ref(), Instant::now());
                self.track = track;
                self.colour_track();
                if news {
                    self.tell();
                }
            }
            Event::Colours { track, colours } => {
                // Only the track the Host still sends takes them: a read for a track since left
                // behind is dropped.
                if self.colours.track.as_ref() == Some(&track) {
                    self.colours.colours = Some(colours);
                    self.tell();
                }
            }
            Event::Sound(reading) => self.read_output(reading),
            Event::Carried {
                link,
                id,
                part,
                result,
                reading,
            } => {
                self.read_output(reading);
                // Ok only when the read after the set worked, and in a Snapshot that shows what
                // it set: when a later read found none, the Command cannot be seen done either.
                let result = result.and_then(|()| part.shown_in(&self.output));
                self.carried(&link, id, result);
            }
            Event::Pressed { link, id, result } => self.carried(&link, id, result),
            Event::Idle(idle) => {
                let was = self.presence();
                self.idle = Some(idle);
                self.presence_changed(was);
            }
            Event::Login(Login::Locked(locked)) => {
                let was = self.presence();
                self.locked = Some(locked);
                self.presence_changed(was);
            }
            Event::Login(Login::Sleeping(delay)) => {
                eprintln!("cockpit-host: the PC is going to sleep; closing the app's link");
                self.sleeping = Some(true);
                // Dropping the app shuts its link down at once, even while its writer is stuck
                // writing to an app that does not read: nothing here waits on the app. A dial
                // under way is called off, so no link opens once the PC may sleep.
                self.app = None;
                forget_unheard(&mut self.commands, None);
                self.call_off_dial();
                // Only now may the PC sleep.
                drop(delay);
            }
            Event::Login(Login::Awake) => match self.sleeping.replace(false) {
                Some(true) => {
                    eprintln!("cockpit-host: the PC woke");
                    self.tell();
                }
                // Its first word, which may let the Host send its first Snapshot.
                None => self.wake(),
                Some(false) => {}
            },
            Event::Tablet(false) => {
                self.call_off_dial();
                if self.live.take().is_some() {
                    eprintln!("cockpit-host: tablet gone; measuring nothing until it returns");
                }
                // Its link went with the USB link; one the Host still holds is closed too.
                self.app = None;
                forget_unheard(&mut self.commands, None);
            }
        }
    }

    /// Takes in the end of a bar feed run that started at `started`, or could not start then.
    fn feed_ended(&mut self, started: Instant, result: Result<Box<RawValue>, String>) {
        self.feed.running = false;
        // Counted from when the run really started, however late its thread got to it.
        let next = started + feed::INTERVAL;
        self.feed.next = Some(next);
        // In Standby the Host sleeps until the next run is due.
        if let Some(live) = self.live.as_mut() {
            live.next = live.next.min(next);
        }
        let (last, stale) = (
            self.feed.last.as_deref().map(RawValue::get),
            self.feed.stale,
        );
        let changed = match result {
            Ok(feed) => {
                let changed = stale || last != Some(feed.get());
                self.feed.last = Some(feed);
                self.feed.stale = false;
                changed
            }
            Err(e) => {
                eprintln!("cockpit-host: {e}; keeping the last bar feed, marked stale");
                self.feed.stale = last.is_some();
                self.feed.stale != stale
            }
        };
        if changed {
            self.tell();
        }
    }

    /// Carries out the next Command heard, once the last one's answer has gone out and the
    /// link's writer has taken it, and sends the app a Snapshot at once with its answer, in
    /// Standby too. A line from a link the Host no longer holds is dropped: only the link it
    /// dialed may ask.
    fn next_command(&mut self) {
        // A link that has ended, a writer's failed write say, takes its Commands with it, whatever
        // holds the next one back.
        forget_unheard(&mut self.commands, self.app.as_ref());
        while !self.unsent
            && !self.carrying
            && !self
                .app
                .as_ref()
                .is_some_and(|app| app.outbox.holds_answer())
        {
            let Some(Waiter {
                link,
                line,
                _place: place,
            }) = self.commands.pop_front()
            else {
                return;
            };
            // Its turn has come: it waits no more, and its place is free for the next.
            drop(place);
            if self.hears(&link) {
                self.carry_out_line(link, line);
            }
        }
    }

    /// True when `link` may ask: it is the link the Host holds, and it is still open. A Command
    /// from any other link is dropped, never carried out.
    fn hears(&self, link: &Arc<Outbox>) -> bool {
        self.app.as_ref().is_some_and(|app| app.hears(link))
    }

    /// Carries out one Command line from `link` and makes its answer the next Snapshot's. One that
    /// runs a process (the sound's) runs on a thread of its own, so the Host keeps taking events
    /// meanwhile, and answers when it ends (`Event::Carried`).
    fn carry_out_line(&mut self, link: Arc<Outbox>, line: Heard) {
        let heard = line
            .map_err(|()| Refused {
                id: None,
                error: "line too long",
            })
            .and_then(|line| command::parse(&line));
        let command = match heard {
            Ok(command) => command,
            Err(refused) => return self.answer_with(Answer::failed(refused.id, refused.error)),
        };
        type Set = Box<dyn FnOnce() -> Result<(), String> + Send>;
        let (part, set): (sound::Part, Set) = match command.action {
            command::Action::FanMode(mode) => {
                let answer = match fans::set(&self.root, mode) {
                    Ok(()) => Answer::ok(command.id),
                    Err(e) => Answer::failed(Some(command.id), e),
                };
                return self.answer_with(answer);
            }
            command::Action::Camera(on) => {
                let answer = match self.camera.set(on) {
                    Ok(()) => Answer::ok(command.id),
                    Err(e) => Answer::failed(Some(command.id), e),
                };
                return self.answer_with(answer);
            }
            command::Action::Volume(level) => (
                sound::Part::Output,
                Box::new(move || sound::set_volume(level)),
            ),
            command::Action::OutputMute(muted) => (
                sound::Part::Output,
                Box::new(move || sound::set_muted(muted)),
            ),
            command::Action::MicMute(muted) => (
                sound::Part::Mic,
                Box::new(move || sound::set_mic_muted(muted)),
            ),
            command::Action::PlayPause => {
                return self.press(link, command.id, track::Button::PlayPause);
            }
            command::Action::Next => return self.press(link, command.id, track::Button::Next),
            command::Action::Previous => {
                return self.press(link, command.id, track::Button::Previous);
            }
        };
        let id = command.id.clone();
        self.carry_aside(command.id, move || {
            let (result, reading) = sound::set_and_read(part, set);
            Event::Carried {
                link,
                id,
                part,
                result,
                reading,
            }
        });
    }

    /// Presses `button` on the track's player for the Command `id` from `link`, on a thread of its
    /// own, since a player may be slow to answer, and answers when it ends (`Event::Pressed`).
    fn press(&mut self, link: Arc<Outbox>, id: String, button: track::Button) {
        let (remote, pressed) = (self.remote.clone(), id.clone());
        self.carry_aside(id, move || Event::Pressed {
            link,
            id: pressed,
            result: remote.press(button),
        });
    }

    /// Carries out the Command `id` on a thread of its own, which ends in the event `run` returns;
    /// the next Command waits for it. One whose thread cannot start is answered at once.
    fn carry_aside(&mut self, id: String, run: impl FnOnce() -> Event + Send + 'static) {
        let events = self.events.clone();
        match thread::Builder::new().spawn(move || {
            let _ = events.send(run());
        }) {
            Ok(_) => self.carrying = true,
            Err(e) => self.answer_with(Answer::failed(Some(id), format!("cannot start: {e}"))),
        }
    }

    /// Takes in the end of the Command `id` from `link`, carried out on a thread of its own, and
    /// lets the next go ahead. Its answer goes only to the link that asked; a link dialled since
    /// starts with none.
    fn carried(&mut self, link: &Arc<Outbox>, id: String, result: Result<(), String>) {
        self.carrying = false;
        if self.hears(link) {
            self.answer_with(match result {
                Ok(()) => Answer::ok(id),
                Err(e) => Answer::failed(Some(id), e),
            });
        }
        self.next_command();
    }

    /// Makes `answer` the next Snapshot's, sent at once.
    fn answer_with(&mut self, answer: Answer) {
        if let Some(error) = &answer.error {
            eprintln!("cockpit-host: a Command failed: {error}");
        }
        self.answer = Some(answer);
        self.unsent = true;
        self.tell();
    }

    /// Takes in a reading of the default output and the mic, unless a later one is in already.
    fn read_output(&mut self, reading: sound::Reading) {
        if !reading.later_than(&self.output) {
            return;
        }
        let changed = reading.output != self.output.output || reading.mic != self.output.mic;
        self.output = reading;
        if changed {
            self.tell();
        }
    }

    /// Calls off the dial under way, if any.
    fn call_off_dial(&mut self) {
        if let Some(live) = self.live.as_mut()
            && let Some(call) = live.dial.take()
        {
            self.next_dial = paced(self.next_dial, call.call_off());
        }
    }

    /// Takes in the end of a dial: keeps the link it brought, unless the dial was called off
    /// meanwhile, which has shut that link.
    fn dialled(&mut self, call: &Arc<adb::Call>, swept: bool, result: Result<TcpStream, String>) {
        let Some(live) = self.live.as_mut().filter(|live| {
            live.dial
                .as_ref()
                .is_some_and(|dial| Arc::ptr_eq(dial, call))
        }) else {
            return;
        };
        live.dial = None;
        live.swept |= swept;
        self.next_dial = paced(self.next_dial, call.started());
        let stream = match result {
            Ok(stream) => stream,
            Err(e) => {
                if !live.failing {
                    eprintln!("cockpit-host: cannot reach the app: {e}; trying each second");
                    live.failing = true;
                }
                return;
            }
        };
        live.failing = false;
        // The Commands still waiting from a link before give their places back before the new
        // link's listener starts taking them.
        self.commands.clear();
        match App::start(stream, self.events.clone(), self.waiting.clone()) {
            Ok(app) => {
                eprintln!("cockpit-host: linked to the app");
                self.app = Some(app);
                // A new link has sent no Command yet.
                self.answer = None;
                self.unsent = false;
                self.wake();
            }
            Err(e) => eprintln!("cockpit-host: cannot serve the app's link: {e}; dialling again"),
        }
    }

    fn presence(&self) -> Presence {
        if self.locked == Some(true) {
            Presence::Locked
        } else if self.idle == Some(true) {
            Presence::Idle
        } else {
            Presence::Active
        }
    }

    /// Logs and tells the app a presence that differs from `was`, and wakes the Host when
    /// the presence is first known, which may let it send its first Snapshot.
    fn presence_changed(&mut self, was: Presence) {
        let now = self.presence();
        if now != was {
            eprintln!("cockpit-host: presence {}", now.name());
            self.tell();
        } else {
            self.wake();
        }
    }

    /// True once logind has said whether the session is locked and that the PC is awake,
    /// however long that took, and Wayland whether it is idle, or the Host has waited long
    /// enough for a Wayland that says nothing. A Snapshot sent before logind's word could call a
    /// locked PC active, or reach an app before the Host listens for sleep.
    fn ready(&self) -> bool {
        self.locked.is_some()
            && self.sleeping.is_some()
            && (self.idle.is_some() || self.started.elapsed() >= PRESENCE_GRACE)
    }

    /// Reads the colours of the track sent, once per track: a new track, or new art for it, is read
    /// on a thread of its own, since art from the web may take seconds. Until its read is in, a
    /// new song has no colours, and new art for the same song keeps the colours it had.
    fn colour_track(&mut self) {
        let identity = self.track.as_ref().map(Track::identity);
        if identity == self.colours.track {
            return;
        }
        let same_song = match (&identity, &self.colours.track) {
            (Some(new), Some(old)) => new.same_song(old),
            _ => false,
        };
        if !same_song {
            self.colours.colours = None;
        }
        self.colours.track = identity.clone();
        let Some(track) = identity else {
            return;
        };
        let events = self.events.clone();
        let read = thread::Builder::new().spawn(move || {
            let colours = art::colours(&track);
            let _ = events.send(Event::Colours { track, colours });
        });
        if let Err(e) = read {
            eprintln!("cockpit-host: cannot read the track's colours: {e}");
        }
    }

    /// Notes news for the app and wakes the Host, so the app hears it at once, in Standby too,
    /// where nothing else would send it.
    fn tell(&mut self) {
        self.news = true;
        self.wake();
    }

    /// Brings the next tick forward to now.
    fn wake(&mut self) {
        if let Some(live) = self.live.as_mut() {
            live.next = live.next.min(Instant::now());
        }
    }

    /// Starts a bar feed run on a thread of its own, unless one runs or the last started less
    /// than the feed's cadence ago.
    fn start_feed(&mut self, now: Instant) {
        if self.feed.running || self.feed.next.is_some_and(|next| now < next) {
            return;
        }
        self.feed.running = true;
        let (events, timeout) = (self.events.clone(), self.feed_timeout);
        let run = thread::Builder::new().spawn(move || {
            let (started, result) = feed::run(timeout);
            let _ = events.send(Event::Feed { started, result });
        });
        if let Err(e) = run {
            // A failed run, so the last feed turns stale and the next try comes no sooner
            // than the feed's cadence.
            self.feed_ended(now, Err(format!("cannot start factory cockpit: {e}")));
        }
    }

    /// The tick's work: dials the app while there is no link, then measures and sends: at the
    /// cadence while the PC is in use, only on news in Standby. Nothing here waits on adb or the
    /// app: a dial runs on a thread of its own and ends in `Event::Dialled`.
    fn tick(&mut self) {
        let presence = self.presence();
        let standby = presence != Presence::Active;
        let ready = self.ready();
        let Some(live) = self.live.as_mut() else {
            return;
        };
        if self.sleeping == Some(true) {
            // Waking up brings the next tick.
            live.next = Instant::now() + STANDBY_REST;
            return;
        }
        let now = Instant::now();
        if self.app.is_none() && live.dial.is_none() && now >= self.next_dial {
            self.next_dial = now + DIAL_PACE;
            let call = Arc::new(adb::Call::default());
            let (events, serial, ours) = (self.events.clone(), self.serial.clone(), call.clone());
            let sweep = !live.swept;
            let dial = thread::Builder::new().spawn(move || {
                let swept = sweep && sweep_reverse(&serial, &ours);
                let result = adb::dial(&serial, TABLET_PORT, &ours);
                let _ = events.send(Event::Dialled {
                    call: ours,
                    swept,
                    result,
                });
            });
            match dial {
                Ok(_) => live.dial = Some(call),
                Err(e) => {
                    eprintln!("cockpit-host: cannot start a dial: {e}; trying again in a second")
                }
            }
        }
        self.start_feed(now);
        let Some(live) = self.live.as_mut() else {
            return;
        };
        let fresh = self.app.as_ref().is_some_and(|app| app.fresh);
        let beat = !standby && now >= live.beat;
        if beat {
            self.track_beats.beat();
        }
        match live.meter.as_mut() {
            None => {
                live.meter = Some(Meter::start(&self.root, &self.gpu));
                live.beat = now + self.cadence;
            }
            Some(_) if !ready => {}
            // In use, a tick off the beat with no news and no new link has nothing to send.
            Some(_) if !standby && !beat && !self.news && !fresh => {}
            Some(meter) => {
                // Measured in Standby too, where an alert that arises or clears is news.
                let system = meter.read();
                let alerts = self.judge.judge(&system, self.feed.last.as_deref());
                let fans = fans::read(&self.root);
                let fan_mode = fans.as_ref().and_then(|fans| fans.mode);
                // Who holds a video device is looked for only while the camera is on (off,
                // nothing can hold it): at the beat in use, and in Standby at the slow pace it
                // looks for alerts, so the app still hears when the camera goes live.
                let camera = self.camera.read().map(|mut camera| {
                    if !camera.on {
                        self.camera_in_use = false;
                    } else if beat || (standby && now >= self.camera_look) {
                        self.camera_in_use = camera::in_use(&self.root);
                        self.camera_look = now + STANDBY_WATCH;
                    }
                    camera.in_use = self.camera_in_use;
                    camera
                });
                if alerts::called(&alerts) != self.called
                    || system.backlight_fraction != self.backlight
                    || fan_mode != self.fan_mode
                    || camera != self.camera_told
                {
                    self.news = true;
                }
                // In Standby only news is sent; a link just dialled gets its first.
                let due = beat || self.news;
                if due || fresh {
                    if due {
                        self.news = false;
                        self.called = alerts::called(&alerts);
                        self.backlight = system.backlight_fraction;
                        self.fan_mode = fan_mode;
                        self.camera_told = camera;
                    }
                    // The track's position is true at the Snapshot's time.
                    let instant = Instant::now();
                    let now = jiff::Timestamp::now();
                    let snapshot = Snapshot {
                        version: 1,
                        generated_at: rfc3339(now),
                        presence,
                        utc_offset_seconds: utc_offset_seconds(now),
                        system,
                        bar_feed: self.feed.last.as_deref().map(|feed| BarFeed {
                            stale: self.feed.stale,
                            feed,
                        }),
                        track: self.track.as_ref().map(|track| track::Shown {
                            colours: self.colours.colours.as_deref(),
                            ..track.at(instant)
                        }),
                        alerts: &alerts,
                        thresholds: self.judge.thresholds(),
                        fans,
                        answer: self.answer.as_ref(),
                        sound: sound::Sound::of(&self.output, camera),
                    };
                    send(&mut self.app, &snapshot, self.unsent);
                    self.unsent = false;
                    if !standby {
                        // The next beat: a full cadence after this Snapshot went out, beat or
                        // news, however long measuring it took, so no two Snapshots in use come
                        // closer than the cadence without news between.
                        live.beat = Instant::now() + self.cadence;
                    }
                }
            }
        }
        let now = Instant::now();
        live.next = if !ready {
            // At the cadence, and at the latest when the Host stops waiting for Wayland; logind's
            // word wakes it.
            let next = live.next + self.cadence;
            let deadline = self.started + PRESENCE_GRACE;
            if deadline > now {
                next.min(deadline)
            } else {
                next
            }
            .max(now)
        } else if !standby {
            // The next beat while in use.
            live.beat.max(now)
        } else if self.app.is_none() || self.news {
            // In Standby, to dial the app until it answers (at the dial's pace, below) or, with
            // the first sample just taken, once more to send the first Snapshot.
            (live.next + self.cadence).max(now)
        } else {
            // The feed's next run, or its end, which wakes the Host; and a look for alerts.
            let feed = if self.feed.running {
                now + STANDBY_REST
            } else {
                self.feed.next.unwrap_or(now)
            };
            feed.min(now + STANDBY_WATCH)
        };
        // The feed's next run, whatever the cadence: tick by then.
        if let Some(feed) = self.feed.next.filter(|_| !self.feed.running) {
            live.next = live.next.min(feed.max(now));
        }
        // Without a link or a dial, the next dial is due once its pace allows: tick by then.
        if self.app.is_none() && live.dial.is_none() {
            live.next = live.next.min(self.next_dial.max(now));
        }
        // The last answer may have gone out: the next Command waiting may go ahead.
        self.next_command();
    }
}

/// Clears a leftover `adb reverse` of the app's port, saying so when there was one; true once
/// the tablet has answered.
fn sweep_reverse(serial: &str, call: &adb::Call) -> bool {
    match adb::clear_reverse(serial, TABLET_PORT, call) {
        Ok(cleared) => {
            if cleared {
                eprintln!(
                    "cockpit-host: cleared a leftover adb reverse of tcp:{TABLET_PORT}, which held the app's port"
                );
            }
            true
        }
        Err(_) => false,
    }
}

fn config_path() -> Result<PathBuf, String> {
    let mut args = std::env::args_os().skip(1);
    match (args.next(), args.next(), args.next()) {
        (None, _, _) => Config::default_path(),
        (Some(flag), Some(path), None) if flag == "--config" => Ok(PathBuf::from(path)),
        _ => Err("usage: cockpit-host [--config <path>]".into()),
    }
}

/// Linux's request for the bytes of a socket not yet sent (linux/sockios.h).
const SIOCOUTQNSD: libc::Ioctl = 0x894B;

unsafe extern "C" {
    /// POSIX; the libc crate leaves it out. Rereads TZ, so a change of zone shows.
    fn tzset();
}

/// The furthest a zone may lie from UTC, in seconds: 18 hours, as the contract allows.
const MAX_UTC_OFFSET: libc::c_long = 18 * 3600;

/// The local time zone's offset from UTC at `at`, as the C library reads TZ or /etc/localtime.
fn utc_offset_seconds(at: jiff::Timestamp) -> Option<libc::c_long> {
    let seconds: libc::time_t = at.as_second();
    // SAFETY: tzset only rereads the zone; localtime_r writes into the tm it is given.
    let mut tm: libc::tm = unsafe { std::mem::zeroed() };
    unsafe {
        tzset();
        if libc::localtime_r(&seconds, &mut tm).is_null() {
            return None;
        }
    }
    // java.time, which the app reads it with, holds no zone beyond 18 hours.
    Some(tm.tm_gmtoff).filter(|offset| offset.abs() <= MAX_UTC_OFFSET)
}

fn rfc3339(now: jiff::Timestamp) -> String {
    let millis = now.as_millisecond();
    jiff::Timestamp::from_millisecond(millis)
        .unwrap_or(now)
        .to_string()
}

/// Hands one line to the link's writer, dropping the link once it has gone. It never waits on
/// the app.
/// A Snapshot that `answers` a Command is never replaced by a later one before it is written.
fn send(app: &mut Option<App>, snapshot: &Snapshot, answers: bool) {
    let Some(link) = app.as_mut() else {
        return;
    };
    let mut line = serde_json::to_string(snapshot).expect("a Snapshot always serializes");
    line.push('\n');
    link.fresh = false;
    if !link.post(&line.into(), answers) {
        *app = None;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_outbox_holds_the_answer_first_and_of_the_rest_only_the_latest() {
        let outbox = Outbox::default();
        for (line, answers) in [("a", false), ("b", true), ("c", false), ("d", false)] {
            assert!(outbox.post(&Arc::from(line), answers));
        }
        assert!(outbox.holds_answer());
        assert_eq!(outbox.next(|| true), Some((Arc::from("b"), true)));
        assert!(!outbox.holds_answer());
        assert_eq!(outbox.next(|| true), Some((Arc::from("d"), false)));
        // Room for the next answer, which the line still waiting cannot replace.
        assert!(outbox.post(&Arc::from("e"), false));
        assert!(outbox.post(&Arc::from("f"), true));
        assert!(outbox.post(&Arc::from("g"), false));
        assert_eq!(outbox.next(|| true), Some((Arc::from("f"), true)));
        assert_eq!(outbox.next(|| true), Some((Arc::from("g"), false)));
    }

    #[test]
    fn a_pulse_goes_out_after_the_snapshots_and_only_the_latest_does() {
        let outbox = Outbox::default();
        outbox.post_pulse(Arc::from("p"));
        outbox.post(&Arc::from("a"), false);
        outbox.post(&Arc::from("b"), true);
        outbox.post_pulse(Arc::from("q"));
        outbox.post(&Arc::from("c"), false);
        assert_eq!(outbox.next(|| true), Some((Arc::from("b"), true)));
        assert_eq!(outbox.next(|| true), Some((Arc::from("c"), false)));
        assert_eq!(outbox.next(|| true), Some((Arc::from("q"), false)));
        assert!(outbox.slot.lock().unwrap().pulse.is_none());
    }

    #[test]
    fn a_link_that_takes_nothing_drops_old_pulses_and_gets_the_last_once_it_reads() {
        let listener = std::net::TcpListener::bind(("127.0.0.1", 0)).unwrap();
        let mut ours = TcpStream::connect(listener.local_addr().unwrap()).unwrap();
        let (mut theirs, _) = listener.accept().unwrap();
        // Fill the link until the kernel takes no more.
        ours.set_nonblocking(true).unwrap();
        let mut filled = 0;
        while let Ok(n) = ours.write(&[b'.'; 65536]) {
            filled += n;
        }
        ours.set_nonblocking(false).unwrap();
        let (events, _inbox) = mpsc::channel();
        let app = App::start(ours, events, Arc::default()).unwrap();
        for i in 0..100 {
            app.outbox.post_pulse(Arc::from(format!("pulse {i}\n")));
            thread::sleep(Duration::from_millis(1));
        }
        assert!(!app.closed());

        theirs.read_exact(&mut vec![0; filled]).unwrap();
        let mut line = String::new();
        theirs
            .set_read_timeout(Some(Duration::from_secs(5)))
            .unwrap();
        BufReader::new(theirs).read_line(&mut line).unwrap();
        assert_eq!(line, "pulse 99\n");
    }

    #[test]
    fn the_waiting_room_holds_64_commands_and_frees_a_place_once_one_is_done() {
        let waiting = Arc::new(Waiting::default());
        let mut places: Vec<Place> = (0..MAX_WAITING)
            .map(|_| waiting.enter().expect("a place below the limit"))
            .collect();
        assert!(waiting.enter().is_none());
        places.pop();
        assert!(waiting.enter().is_some());
    }

    #[test]
    fn a_link_hears_its_own_commands_only_while_it_is_open() {
        let listener = std::net::TcpListener::bind(("127.0.0.1", 0)).unwrap();
        let ours = TcpStream::connect(listener.local_addr().unwrap()).unwrap();
        let (theirs, _) = listener.accept().unwrap();
        let (events, inbox) = mpsc::channel();
        let app = App::start(ours, events, Arc::default()).unwrap();
        assert!(app.hears(&app.outbox));
        assert!(!app.hears(&Arc::default()));

        // The app hangs up: once the Host hears of it, the link asks no more.
        drop(theirs);
        assert!(matches!(
            inbox.recv_timeout(Duration::from_secs(5)),
            Ok(Event::Hangup)
        ));
        assert!(!app.hears(&app.outbox));
    }

    #[test]
    fn the_commands_waiting_from_a_link_that_ended_give_their_places_back_at_once() {
        let listener = std::net::TcpListener::bind(("127.0.0.1", 0)).unwrap();
        let ours = TcpStream::connect(listener.local_addr().unwrap()).unwrap();
        let (theirs, _) = listener.accept().unwrap();
        let (events, inbox) = mpsc::channel();
        let room = Arc::new(Waiting::default());
        let app = App::start(ours, events, room.clone()).unwrap();
        let mut commands = VecDeque::new();
        for id in ["a", "b"] {
            commands.push_back(Waiter {
                link: app.outbox.clone(),
                line: Ok(format!(r#"{{"version":1,"id":"{id}","command":"next"}}"#).into_bytes()),
                _place: room.enter().unwrap(),
            });
        }

        // While the link is open, its Commands wait their turn.
        forget_unheard(&mut commands, Some(&app));
        assert_eq!(commands.len(), 2);
        assert_eq!(room.0.load(Ordering::SeqCst), 2);

        // The app hangs up: once the Host hears of it, they will never be carried out.
        drop(theirs);
        assert!(matches!(
            inbox.recv_timeout(Duration::from_secs(5)),
            Ok(Event::Hangup)
        ));
        forget_unheard(&mut commands, Some(&app));
        assert!(commands.is_empty());
        assert_eq!(room.0.load(Ordering::SeqCst), 0);
    }

    #[test]
    fn with_no_link_no_command_waits() {
        let room = Arc::new(Waiting::default());
        let mut commands = VecDeque::from([Waiter {
            link: Arc::default(),
            line: Ok(br#"{"version":1,"id":"a","command":"next"}"#.to_vec()),
            _place: room.enter().unwrap(),
        }]);
        forget_unheard(&mut commands, None);
        assert!(commands.is_empty());
        assert_eq!(room.0.load(Ordering::SeqCst), 0);
    }

    #[test]
    fn a_volume_command_waiting_gives_way_only_to_a_newer_one_from_its_own_link() {
        let room = Arc::new(Waiting::default());
        let waiter = |link: &Arc<Outbox>, line: &str| Waiter {
            link: link.clone(),
            line: Ok(line.as_bytes().to_vec()),
            _place: room.enter().unwrap(),
        };
        let volume =
            |id: &str| format!(r#"{{"version":1,"id":"{id}","command":"volume","level":0.5}}"#);
        let (current, other) = (Arc::new(Outbox::default()), Arc::new(Outbox::default()));
        let mut commands = VecDeque::new();
        wait_turn(&mut commands, waiter(&current, &volume("a")));
        wait_turn(
            &mut commands,
            waiter(
                &current,
                r#"{"version":1,"id":"m","command":"output_mute","muted":true}"#,
            ),
        );
        wait_turn(&mut commands, waiter(&other, &volume("o")));
        wait_turn(&mut commands, waiter(&current, &volume("b")));
        let waiting: Vec<(bool, String)> = commands
            .iter()
            .map(|w| {
                let id = command::parse(w.line.as_ref().unwrap()).unwrap().id;
                (Arc::ptr_eq(&w.link, &current), id)
            })
            .collect();
        assert_eq!(
            waiting,
            [(true, "m".into()), (false, "o".into()), (true, "b".into())]
        );
        // The volume that gave way gave its place back too.
        assert_eq!(room.0.load(Ordering::SeqCst), 3);
    }
}
