//! The CockPit Host: while the tablet is plugged in, it measures the PC about once a second
//! and sends each Snapshot as one line of JSON to the app, through `adb reverse`.

mod adb;
mod config;
mod feed;
mod gpu;
mod measure;
mod presence;
mod track;

use std::io::Write;
use std::net::{TcpListener, TcpStream};
use std::path::PathBuf;
use std::process::ExitCode;
use std::sync::mpsc::{self, Receiver, RecvTimeoutError, Sender};
use std::thread;
use std::time::{Duration, Instant};

use serde::Serialize;
use serde_json::value::RawValue;

use config::Config;
use gpu::GpuSource;
use measure::{Meter, System};
use track::Track;

const TICK: Duration = Duration::from_secs(1);
const WRITE_TIMEOUT: Duration = Duration::from_secs(2);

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
}

/// Whether someone is at the PC, as the Snapshot names it.
#[derive(Clone, Copy, Debug, PartialEq, Serialize)]
#[serde(rename_all = "lowercase")]
enum Presence {
    Active,
    Idle,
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
    let mut host = Host {
        events,
        track: None,
        feed: Feed::default(),
        feed_timeout: Duration::from_secs(config.feed_timeout_seconds),
        gpu: config.gpu(),
        serial: config.serial,
        root: config.root,
        port,
        clients: Vec::new(),
        live: None,
        arrivals: 0,
        idle: false,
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
    clients: Vec<TcpStream>,
    /// Some while the tablet is present.
    live: Option<Live>,
    /// Counts arrivals, so a tick can tell that the tablet left and came back meanwhile.
    arrivals: u64,
    idle: bool,
}

impl Host {
    /// Takes in one event. Nothing here blocks, so presence is always current.
    fn handle(&mut self, event: Event) {
        match event {
            Event::Client(stream) => {
                let _ = stream.set_nodelay(true);
                let _ = stream.set_write_timeout(Some(WRITE_TIMEOUT));
                self.clients.push(stream);
            }
            Event::Tablet(true) => {
                eprintln!("cockpit-host: tablet ready; opening the tunnel and measuring");
                self.arrivals += 1;
                self.live = Some(Live {
                    meter: None,
                    next: Instant::now(),
                    tunnel: false,
                });
            }
            Event::Feed { started, result } => {
                self.feed.running = false;
                // Counted from when the run really started, however late its thread got to it.
                self.feed.next = Some(started + feed::INTERVAL);
                match result {
                    Ok(feed) => {
                        self.feed.last = Some(feed);
                        self.feed.stale = false;
                    }
                    Err(e) => {
                        self.feed.stale = self.feed.last.is_some();
                        eprintln!("cockpit-host: {e}; keeping the last bar feed, marked stale");
                    }
                }
            }
            Event::Track(track) => self.track = track,
            Event::Idle(idle) => self.idle = idle,
            Event::Tablet(false) => {
                if self.live.take().is_some() {
                    eprintln!("cockpit-host: tablet gone; measuring nothing until it returns");
                }
            }
        }
    }

    /// The tick's work: opens the tunnel if it is not up, then measures and sends. adb can
    /// take a while, so events that arrived meanwhile are taken in first, and nothing is
    /// measured or sent once the tablet has gone.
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
        let Some(live) = self.live.as_mut() else {
            return;
        };
        let now = Instant::now();
        if !self.feed.running && self.feed.next.is_none_or(|next| now >= next) {
            self.feed.running = true;
            let (events, timeout) = (self.events.clone(), self.feed_timeout);
            thread::spawn(move || {
                let (started, result) = feed::run(timeout);
                let _ = events.send(Event::Feed { started, result });
            });
        }
        match live.meter.as_mut() {
            None => live.meter = Some(Meter::start(&self.root, &self.gpu)),
            Some(meter) => {
                let now = jiff::Timestamp::now();
                let snapshot = Snapshot {
                    version: 1,
                    generated_at: rfc3339(now),
                    presence: if self.idle {
                        Presence::Idle
                    } else {
                        Presence::Active
                    },
                    utc_offset_seconds: utc_offset_seconds(now),
                    system: meter.read(),
                    bar_feed: self.feed.last.as_deref().map(|feed| BarFeed {
                        stale: self.feed.stale,
                        feed,
                    }),
                    track: self.track.as_ref(),
                };
                send(&mut self.clients, &snapshot);
            }
        }
        live.next = (live.next + TICK).max(Instant::now());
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

/// Writes one line to every client, dropping the ones whose link has gone.
fn send(clients: &mut Vec<TcpStream>, snapshot: &Snapshot) {
    let mut line = serde_json::to_string(snapshot).expect("a Snapshot always serializes");
    line.push('\n');
    clients.retain_mut(|client| client.write_all(line.as_bytes()).is_ok());
}
