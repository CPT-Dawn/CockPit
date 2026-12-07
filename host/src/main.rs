//! The CockPit Host: while the tablet is plugged in, it measures the PC about once a second
//! and sends each Snapshot as one line of JSON to the app, through `adb reverse`.

mod adb;
mod alerts;
mod config;
mod feed;
mod gpu;
mod measure;
mod presence;
mod track;

use std::io::Write;
use std::net::{Shutdown, TcpListener, TcpStream};
use std::path::PathBuf;
use std::process::ExitCode;
use std::sync::mpsc::{self, Receiver, RecvTimeoutError, Sender};
use std::sync::{Arc, Condvar, Mutex};
use std::thread;
use std::time::{Duration, Instant};

use serde::Serialize;
use serde_json::value::RawValue;

use alerts::{Alert, Judge, Thresholds, Tone};
use config::Config;
use gpu::GpuSource;
use measure::{Meter, System};
use presence::Login;
use track::Track;

const TICK: Duration = Duration::from_secs(1);
/// How long the Host waits for Wayland's first word before it sends without it. logind's it
/// always waits for: each of its answers comes within its own timeout, or fails.
const PRESENCE_GRACE: Duration = Duration::from_secs(15);
/// How long the Host sleeps in Standby with nothing due; any event wakes it sooner.
const STANDBY_REST: Duration = Duration::from_secs(3600);
/// How often the Host measures in Standby, so an alert that arises or clears reaches the app.
const STANDBY_WATCH: Duration = Duration::from_secs(5);
const WRITE_TIMEOUT: Duration = Duration::from_secs(2);
/// The most apps the Host keeps: each has a writer thread of its own, so a flood of connections
/// cannot use up the threads the Host needs. A new app closes the oldest; the tablet's app,
/// whose link drops and comes back, is always the newest.
const MAX_APPS: usize = 8;

#[derive(Serialize)]
struct Snapshot<'a> {
    version: u32,
    generated_at: String,
    presence: Presence,
    system: System,
    #[serde(skip_serializing_if = "Option::is_none")]
    bar_feed: Option<BarFeed<'a>>,
    #[serde(skip_serializing_if = "Option::is_none")]
    track: Option<&'a Track>,
    /// The PC's local time zone at `generated_at`, so the clock reads as the PC's.
    #[serde(skip_serializing_if = "Option::is_none")]
    utc_offset_seconds: Option<libc::c_long>,
    /// What the CockPit calls out, critical first.
    alerts: &'a [Alert],
    /// The thresholds the alerts were judged with, for the app's gauges.
    thresholds: &'a Thresholds,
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

enum Event {
    Tablet(bool),
    Client(TcpStream),
    /// A bar feed run that started at `started` has ended.
    Feed {
        started: Instant,
        result: Result<Box<RawValue>, String>,
    },
    Track(Option<Track>),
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
    let listener = TcpListener::bind(("127.0.0.1", config.port))
        .map_err(|e| format!("cannot listen on 127.0.0.1:{}: {e}", config.port))?;
    let port = listener.local_addr().map_err(|e| e.to_string())?.port();
    eprintln!("cockpit-host: listening on 127.0.0.1:{port}");

    let (events, inbox) = mpsc::channel();
    let clients = events.clone();
    thread::spawn(move || {
        for stream in listener.incoming().flatten() {
            if clients.send(Event::Client(stream)).is_err() {
                return;
            }
        }
    });
    // Presence goes straight into the inbox, so a tick that takes in queued events sees
    // every change adb has reported by then.
    let tablet = events.clone();
    adb::track(config.serial.clone(), move |present| {
        tablet.send(Event::Tablet(present)).is_ok()
    });
    let tracks = events.clone();
    track::watch(move |track| tracks.send(Event::Track(track)).is_ok());
    let idle = events.clone();
    presence::watch_idle(config.idle_after(), move |now| {
        idle.send(Event::Idle(now)).is_ok()
    });
    let login = events.clone();
    presence::watch_logind(move |news| login.send(Event::Login(news)).is_ok());
    let mut host = Host {
        events,
        track: None,
        feed: Feed::default(),
        feed_timeout: Duration::from_secs(config.feed_timeout_seconds),
        gpu: config.gpu(),
        serial: config.serial,
        root: config.root,
        port,
        apps: Vec::new(),
        live: None,
        arrivals: 0,
        idle: None,
        locked: None,
        started: Instant::now(),
        sleeping: None,
        news: true,
        judge: Judge::new(config.alerts),
        called: Vec::new(),
    };
    loop {
        let event = match &host.live {
            Some(live) => inbox.recv_timeout(live.next.saturating_duration_since(Instant::now())),
            None => inbox.recv().map_err(|_| RecvTimeoutError::Disconnected),
        };
        match event {
            Ok(event) => host.handle(event),
            Err(RecvTimeoutError::Timeout) => host.tick(&inbox),
            Err(RecvTimeoutError::Disconnected) => return Err("the adb watcher stopped".into()),
        }
    }
}

/// The tablet's presence, as the Host acts on it.
struct Live {
    /// None until the first tick after an arrival has opened the tunnel and taken a CPU sample.
    meter: Option<Meter>,
    next: Instant,
    tunnel: bool,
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

struct Host {
    /// For the work the Host hands to other threads, such as the bar feed's runs.
    events: Sender<Event>,
    feed: Feed,
    feed_timeout: Duration,
    track: Option<Track>,
    serial: String,
    root: PathBuf,
    gpu: GpuSource,
    port: u16,
    apps: Vec<App>,
    /// Some while the tablet is present.
    live: Option<Live>,
    /// Counts arrivals, so a tick can tell that the tablet left and came back meanwhile.
    arrivals: u64,
    /// Whether Wayland says the seat has gone without input for the idle time; None until it
    /// has said, or failed to.
    idle: Option<bool>,
    /// Whether logind says the user's session is locked; None until it has said, or failed to.
    locked: Option<bool>,
    /// When the Host started: past PRESENCE_GRACE it sends without Wayland's word.
    started: Instant,
    /// True between logind's word that the PC is about to sleep and its word that it woke: the
    /// Host keeps the apps that connect meanwhile, but sends them nothing. None until logind
    /// has first said the PC is awake, once the Host listens for sleep, or failed to.
    sleeping: Option<bool>,
    /// Something the app shows in Standby has changed since the last Snapshot. In Standby the
    /// Host sends to every app only then, and to an app that just connected its first.
    news: bool,
    judge: Judge,
    /// The alerts (source and tone) the apps last heard of: one that arises or clears is news.
    called: Vec<(String, Tone)>,
}

/// A connected app. A thread of its own writes its lines, so an app that reads slowly or not
/// at all never holds up the Host: not its other apps, and not the PC that waits to sleep.
struct App {
    /// For shutting the link down, which also wakes a writer stuck in a write.
    stream: TcpStream,
    outbox: Arc<Outbox>,
    /// It has had no Snapshot yet.
    fresh: bool,
}

/// The line an app's writer is to write next. Only the latest counts: one that arrives before
/// the last was written replaces it, so a slow app catches up on the news at once.
#[derive(Default)]
struct Outbox {
    slot: Mutex<Slot>,
    posted: Condvar,
}

#[derive(Default)]
struct Slot {
    line: Option<Arc<str>>,
    /// The writer has stopped, or is to stop: the link is gone.
    closed: bool,
}

impl App {
    /// Keeps `stream` as an app, with its writer started; an error when the stream cannot be
    /// shared or the writer's thread cannot start (the stream is then dropped, closing it).
    fn start(stream: TcpStream) -> std::io::Result<App> {
        let _ = stream.set_nodelay(true);
        let _ = stream.set_write_timeout(Some(WRITE_TIMEOUT));
        let writer = stream.try_clone()?;
        let outbox = Arc::new(Outbox::default());
        let shared = outbox.clone();
        thread::Builder::new().spawn(move || write_lines(writer, &shared))?;
        Ok(App {
            stream,
            outbox,
            fresh: true,
        })
    }

    /// Hands `line` to the writer; false once the writer has stopped.
    fn post(&self, line: &Arc<str>) -> bool {
        let mut slot = self.outbox.slot.lock().unwrap_or_else(|e| e.into_inner());
        if slot.closed {
            return false;
        }
        slot.line = Some(line.clone());
        self.outbox.posted.notify_one();
        true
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

/// An app's writer: writes each line it is handed until a write fails or times out, or the
/// Host closes the link.
fn write_lines(mut stream: TcpStream, outbox: &Outbox) {
    loop {
        let line = {
            let mut slot = outbox.slot.lock().unwrap_or_else(|e| e.into_inner());
            loop {
                if slot.closed {
                    return;
                }
                if let Some(line) = slot.line.take() {
                    break line;
                }
                slot = outbox.posted.wait(slot).unwrap_or_else(|e| e.into_inner());
            }
        };
        if stream.write_all(line.as_bytes()).is_err() {
            break;
        }
    }
    outbox.slot.lock().unwrap_or_else(|e| e.into_inner()).closed = true;
    let _ = stream.shutdown(Shutdown::Both);
}

impl Host {
    /// Takes in one event. Nothing here blocks, so presence is always current.
    fn handle(&mut self, event: Event) {
        match event {
            Event::Client(stream) => {
                if self.apps.len() >= MAX_APPS {
                    eprintln!("cockpit-host: {MAX_APPS} apps connected; closing the oldest");
                    self.apps.remove(0);
                }
                match App::start(stream) {
                    Ok(app) => {
                        self.apps.push(app);
                        self.wake();
                    }
                    Err(e) => {
                        eprintln!("cockpit-host: cannot serve a new app: {e}; closing its link")
                    }
                }
            }
            Event::Tablet(true) => {
                eprintln!("cockpit-host: tablet ready; opening the tunnel and measuring");
                self.arrivals += 1;
                self.live = Some(Live {
                    meter: None,
                    next: Instant::now(),
                    tunnel: false,
                });
                self.news = true;
            }
            Event::Feed { started, result } => {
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
            Event::Track(track) => {
                if track != self.track {
                    self.track = track;
                    self.tell();
                }
            }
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
                // Dropping an app shuts its link down at once, even while its writer is stuck
                // writing to an app that does not read: nothing here waits on an app.
                self.apps.clear();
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
                if self.live.take().is_some() {
                    eprintln!("cockpit-host: tablet gone; measuring nothing until it returns");
                }
            }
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

    /// The tick's work: opens the tunnel if it is not up, then measures and sends: each second
    /// while the PC is in use, only on news in Standby. adb can take a while, so events that
    /// arrived meanwhile are taken in first, and nothing is measured or sent once the tablet
    /// has gone.
    fn tick(&mut self, inbox: &Receiver<Event>) {
        let arrival = self.arrivals;
        if let Some(live) = self.live.as_mut().filter(|live| !live.tunnel) {
            live.tunnel = open_tunnel(&self.serial, self.port);
        }
        while let Ok(event) = inbox.try_recv() {
            self.handle(event);
        }
        if self.arrivals != arrival {
            return;
        }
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
        if !self.feed.running && self.feed.next.is_none_or(|next| now >= next) {
            self.feed.running = true;
            let (events, timeout) = (self.events.clone(), self.feed_timeout);
            let run = thread::Builder::new().spawn(move || {
                let (started, result) = feed::run(timeout);
                let _ = events.send(Event::Feed { started, result });
            });
            if let Err(e) = run {
                // Counted as a run, so the next try comes no sooner than the feed's cadence.
                eprintln!("cockpit-host: cannot start factory bar: {e}");
                self.feed.running = false;
                self.feed.next = Some(now + feed::INTERVAL);
            }
        }
        let fresh = self.apps.iter().any(|app| app.fresh);
        match live.meter.as_mut() {
            None => live.meter = Some(Meter::start(&self.root, &self.gpu)),
            Some(_) if !ready => {}
            Some(meter) => {
                // Measured in Standby too, where an alert that arises or clears is news.
                let system = meter.read();
                let alerts = self.judge.judge(&system, self.feed.last.as_deref());
                if alerts::called(&alerts) != self.called {
                    self.news = true;
                }
                // In Standby only news goes to every app; an app that just connected gets its first.
                let everyone = !standby || self.news;
                if everyone || fresh {
                    if everyone {
                        self.news = false;
                        self.called = alerts::called(&alerts);
                    }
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
                        track: self.track.as_ref(),
                        alerts: &alerts,
                        thresholds: self.judge.thresholds(),
                    };
                    send(&mut self.apps, &snapshot, everyone);
                }
            }
        }
        let now = Instant::now();
        live.next = if !ready {
            // Each second, and at the latest when the Host stops waiting for Wayland; logind's
            // word wakes it.
            let next = live.next + TICK;
            let deadline = self.started + PRESENCE_GRACE;
            if deadline > now {
                next.min(deadline)
            } else {
                next
            }
            .max(now)
        } else if !standby || !live.tunnel || self.news {
            // Each second while in use; in Standby, once more to open the tunnel or, with the
            // first sample just taken, to send the first Snapshot.
            (live.next + TICK).max(now)
        } else {
            // The feed's next run, or its end, which wakes the Host; and a look for alerts.
            let feed = if self.feed.running {
                now + STANDBY_REST
            } else {
                self.feed.next.unwrap_or(now)
            };
            feed.min(now + STANDBY_WATCH)
        };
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

fn open_tunnel(serial: &str, port: u16) -> bool {
    match adb::reverse(serial, port) {
        Ok(()) => true,
        Err(e) => {
            eprintln!("cockpit-host: {e}; trying again in a second");
            false
        }
    }
}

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

/// Hands one line to every app's writer, or with `everyone` false only to those that have had
/// none, dropping the ones whose link has gone. It never waits on an app.
fn send(apps: &mut Vec<App>, snapshot: &Snapshot, everyone: bool) {
    let mut line = serde_json::to_string(snapshot).expect("a Snapshot always serializes");
    line.push('\n');
    let line: Arc<str> = line.into();
    apps.retain_mut(|app| {
        if !everyone && !app.fresh {
            return !app.closed();
        }
        app.fresh = false;
        app.post(&line)
    });
}
