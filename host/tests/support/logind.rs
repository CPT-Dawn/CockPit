//! A fake logind on a private system bus: one user whose graphical session can lock, unlock and
//! go to sleep when a test says so, and that hands out sleep inhibitors the test can watch.

use std::io::{ErrorKind, Read, Write};
use std::net::Shutdown;
use std::os::unix::net::{UnixListener, UnixStream};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::mpsc;
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};

use zbus::blocking::Connection;
use zbus::object_server::SignalEmitter;
use zbus::zvariant::{OwnedFd, OwnedObjectPath};

use super::{Bus, Rig};

pub const LOGIN1: &str = "org.freedesktop.login1";
pub const MANAGER_PATH: &str = "/org/freedesktop/login1";
const USER_PATH: &str = "/org/freedesktop/login1/user/_1000";
/// The user's graphical session, the one the Host must follow.
pub const SESSION_PATH: &str = "/org/freedesktop/login1/session/_32";
/// Another session of the same user, such as a text console, whose lock is not the desk's.
pub const OTHER_SESSION_PATH: &str = "/org/freedesktop/login1/session/c1";
/// A session logind names as the display but no longer serves, as when it ends at once: every
/// question about it fails.
pub const GONE_SESSION_PATH: &str = "/org/freedesktop/login1/session/c2";
/// A session whose LockedHint logind takes longer to give than the Host will wait for.
pub const SLOW_SESSION_PATH: &str = "/org/freedesktop/login1/session/c3";

/// A delay or block lock a client took with Inhibit, held until the client closes its end.
pub struct Inhibitor {
    pub what: String,
    pub mode: String,
    held: UnixStream,
}

impl Inhibitor {
    /// True once the client has closed its end, which lets the PC go to sleep.
    pub fn released(&self) -> bool {
        self.held.set_nonblocking(true).unwrap();
        let mut byte = [0u8; 1];
        match (&self.held).read(&mut byte) {
            Ok(0) => true,
            Ok(_) => false,
            Err(e) if e.kind() == ErrorKind::WouldBlock => false,
            Err(_) => true,
        }
    }
}

struct Manager {
    inhibitors: Arc<Mutex<Vec<Inhibitor>>>,
    /// How long it takes to answer GetUser.
    delay: Duration,
}

#[zbus::interface(name = "org.freedesktop.login1.Manager")]
impl Manager {
    fn get_user(&self, _uid: u32) -> OwnedObjectPath {
        thread::sleep(self.delay);
        OwnedObjectPath::try_from(USER_PATH).unwrap()
    }

    fn inhibit(&self, what: String, _who: String, _why: String, mode: String) -> OwnedFd {
        let (ours, theirs) = UnixStream::pair().unwrap();
        self.inhibitors.lock().unwrap().push(Inhibitor {
            what,
            mode,
            held: ours,
        });
        OwnedFd::from(std::os::fd::OwnedFd::from(theirs))
    }

    #[zbus(signal)]
    async fn prepare_for_sleep(emitter: &SignalEmitter<'_>, start: bool) -> zbus::Result<()>;
}

struct User {
    /// The user's display session, or "/" when the user has none.
    display: &'static str,
    /// How long it takes to answer for Display.
    delay: Duration,
}

#[zbus::interface(name = "org.freedesktop.login1.User")]
impl User {
    #[zbus(property)]
    fn display(&self) -> (String, OwnedObjectPath) {
        thread::sleep(self.delay);
        let id = match self.display {
            "/" => "",
            path => path.rsplit('/').next().unwrap_or_default(),
        };
        (id.into(), OwnedObjectPath::try_from(self.display).unwrap())
    }
}

struct Session {
    locked_hint: bool,
    /// How long it takes to answer for LockedHint.
    delay: Duration,
    /// How often it has been asked for LockedHint.
    reads: Arc<AtomicUsize>,
}

#[zbus::interface(name = "org.freedesktop.login1.Session")]
impl Session {
    #[zbus(property)]
    fn locked_hint(&self) -> bool {
        self.reads.fetch_add(1, Ordering::SeqCst);
        thread::sleep(self.delay);
        self.locked_hint
    }

    #[zbus(signal)]
    async fn lock(emitter: &SignalEmitter<'_>) -> zbus::Result<()>;

    #[zbus(signal)]
    async fn unlock(emitter: &SignalEmitter<'_>) -> zbus::Result<()>;
}

/// How the fake logind starts.
pub struct Setup {
    /// The graphical session's LockedHint.
    pub locked: bool,
    /// How long logind takes to answer each question about the user and the session.
    pub delay: Duration,
    /// The user's display session, or "/" for none.
    pub display: &'static str,
}

impl Default for Setup {
    fn default() -> Setup {
        Setup {
            locked: false,
            delay: Duration::ZERO,
            display: SESSION_PATH,
        }
    }
}

pub struct Logind {
    pub bus: Bus,
    connection: Option<Connection>,
    inhibitors: Arc<Mutex<Vec<Inhibitor>>>,
    /// Each session's count of LockedHint reads.
    reads: Vec<(&'static str, Arc<AtomicUsize>)>,
}

/// How a relay in front of logind's bus holds back what passes through it.
#[derive(Clone, Copy, Default)]
pub struct Lag {
    /// Everything the bus says comes this late.
    pub answers: Duration,
    /// Once a client's words hold this text, they and all after them reach the bus this late.
    pub asks_from: Option<(&'static str, Duration)>,
}

impl Logind {
    pub fn start(rig: &Rig) -> Logind {
        Logind::start_with(rig, Setup::default())
    }

    /// A logind whose session's LockedHint is `locked` from the start.
    pub fn start_locked(rig: &Rig, locked: bool) -> Logind {
        Logind::start_with(
            rig,
            Setup {
                locked,
                ..Setup::default()
            },
        )
    }

    pub fn start_with(rig: &Rig, setup: Setup) -> Logind {
        let bus = Bus::start_at(rig, "system-bus");
        let inhibitors = Arc::new(Mutex::new(Vec::new()));
        let reads: Vec<(&'static str, Arc<AtomicUsize>)> =
            [SESSION_PATH, OTHER_SESSION_PATH, SLOW_SESSION_PATH]
                .into_iter()
                .map(|path| (path, Arc::new(AtomicUsize::new(0))))
                .collect();
        let session = |path: &str, locked_hint: bool, delay: Duration| Session {
            locked_hint,
            delay,
            reads: reads.iter().find(|(p, _)| *p == path).unwrap().1.clone(),
        };
        let connection = zbus::blocking::connection::Builder::address(bus.address.as_str())
            .unwrap()
            .name(LOGIN1)
            .unwrap()
            .serve_at(
                MANAGER_PATH,
                Manager {
                    inhibitors: inhibitors.clone(),
                    delay: setup.delay,
                },
            )
            .unwrap()
            .serve_at(
                USER_PATH,
                User {
                    display: setup.display,
                    delay: setup.delay,
                },
            )
            .unwrap()
            .serve_at(
                SESSION_PATH,
                session(SESSION_PATH, setup.locked, setup.delay),
            )
            .unwrap()
            .serve_at(
                OTHER_SESSION_PATH,
                session(OTHER_SESSION_PATH, false, Duration::ZERO),
            )
            .unwrap()
            .serve_at(
                SLOW_SESSION_PATH,
                session(SLOW_SESSION_PATH, false, Duration::from_secs(4)),
            )
            .unwrap()
            .build()
            .unwrap();
        Logind {
            bus,
            connection: Some(connection),
            inhibitors,
            reads,
        }
    }

    fn connection(&self) -> &Connection {
        self.connection.as_ref().expect("logind has quit")
    }

    /// Ends logind's connection to the bus, as a logind that crashes or restarts does.
    pub fn quit(&mut self) {
        self.connection = None;
    }

    /// Makes `path` the user's display session and tells the bus, as logind does when the user
    /// starts another graphical session.
    pub fn set_display(&self, path: &'static str) {
        let iface = self
            .connection()
            .object_server()
            .interface::<_, User>(USER_PATH)
            .unwrap();
        iface.get_mut().display = path;
        zbus::block_on(async {
            iface
                .get()
                .display_changed(iface.signal_emitter())
                .await
                .unwrap();
        });
    }

    fn emit(&self, path: &str, signal: &str) {
        let iface = self
            .connection()
            .object_server()
            .interface::<_, Session>(path)
            .unwrap();
        zbus::block_on(async {
            match signal {
                "Lock" => Session::lock(iface.signal_emitter()).await.unwrap(),
                _ => Session::unlock(iface.signal_emitter()).await.unwrap(),
            }
        });
    }

    /// Asks the user's graphical session to lock, as `loginctl lock-session` does.
    pub fn lock(&self) {
        self.emit(SESSION_PATH, "Lock");
    }

    pub fn unlock(&self) {
        self.emit(SESSION_PATH, "Unlock");
    }

    /// Locks the user's other session, not the one at the desk.
    pub fn lock_other_session(&self) {
        self.emit(OTHER_SESSION_PATH, "Lock");
    }

    /// Asks the session at `path` to lock.
    pub fn lock_session(&self, path: &str) {
        self.emit(path, "Lock");
    }

    /// Waits until the session at `path` has been asked for its LockedHint `count` times.
    pub fn wait_hint_reads(&self, path: &str, count: usize) {
        let reads = &self.reads.iter().find(|(p, _)| *p == path).unwrap().1;
        let deadline = Instant::now() + Duration::from_secs(10);
        while reads.load(Ordering::SeqCst) < count {
            assert!(
                Instant::now() < deadline,
                "the Host never asked {path} for its LockedHint {count} times"
            );
            thread::sleep(Duration::from_millis(5));
        }
    }

    /// Sets the graphical session's LockedHint, as a screen locker does, and tells the bus.
    pub fn set_locked_hint(&self, locked: bool) {
        let iface = self
            .connection()
            .object_server()
            .interface::<_, Session>(SESSION_PATH)
            .unwrap();
        iface.get_mut().locked_hint = locked;
        zbus::block_on(async {
            iface
                .get()
                .locked_hint_changed(iface.signal_emitter())
                .await
                .unwrap();
        });
    }

    /// Says the PC is about to sleep (true) or has woken (false).
    pub fn prepare_for_sleep(&self, start: bool) {
        let iface = self
            .connection()
            .object_server()
            .interface::<_, Manager>(MANAGER_PATH)
            .unwrap();
        zbus::block_on(async {
            Manager::prepare_for_sleep(iface.signal_emitter(), start)
                .await
                .unwrap();
        });
    }

    /// An address for logind's bus behind a relay that holds its words back by `lag`, as on a
    /// busy PC. File descriptors do not pass, so the relay tells the bus its clients take none,
    /// and no delay lock comes through it.
    pub fn relay(&self, rig: &Rig, lag: Lag) -> String {
        let bus = self
            .bus
            .address
            .strip_prefix("unix:path=")
            .and_then(|rest| rest.split(',').next())
            .expect("a unix:path bus address")
            .to_string();
        let path = rig.dir.path().join("relayed-system-bus");
        let listener = UnixListener::bind(&path).unwrap();
        thread::spawn(move || {
            for client in listener.incoming().map_while(Result::ok) {
                let Ok(server) = UnixStream::connect(&bus) else {
                    return;
                };
                relay(client, server, lag);
            }
        });
        format!("unix:path={}", path.display())
    }

    /// Waits until clients have taken `count` inhibitors in all.
    pub fn wait_inhibitors(&self, count: usize) {
        let deadline = Instant::now() + Duration::from_secs(10);
        while self.inhibitors.lock().unwrap().len() < count {
            assert!(
                Instant::now() < deadline,
                "expected {count} inhibitors from the Host"
            );
            thread::sleep(Duration::from_millis(20));
        }
    }

    /// Runs `check` on every inhibitor taken so far.
    pub fn inhibitors<T>(&self, check: impl FnOnce(&[Inhibitor]) -> T) -> T {
        check(&self.inhibitors.lock().unwrap())
    }

    /// Waits until the inhibitor at `index` has been released.
    pub fn wait_released(&self, index: usize) {
        let deadline = Instant::now() + Duration::from_secs(5);
        while !self.inhibitors(|all| all[index].released()) {
            assert!(
                Instant::now() < deadline,
                "the Host never released inhibitor {index}"
            );
            thread::sleep(Duration::from_millis(5));
        }
    }
}

/// Carries `client`'s words to `server` and back, each held back as `lag` says.
fn relay(client: UnixStream, server: UnixStream, lag: Lag) {
    let (mut to_server, mut from_client) =
        (server.try_clone().unwrap(), client.try_clone().unwrap());
    thread::spawn(move || {
        let mut chunk = [0u8; 65536];
        let mut held = false;
        while let Ok(n @ 1..) = from_client.read(&mut chunk) {
            let words = &mut chunk[..n];
            // The bus answers ERROR to a request it does not know, so the client passes no fds.
            if let Some(at) = find(words, b"NEGOTIATE_UNIX_FD") {
                words[at + 16] = b'X';
            }
            if let Some((text, delay)) = lag.asks_from
                && !held
                && find(words, text.as_bytes()).is_some()
            {
                held = true;
                thread::sleep(delay);
            }
            if to_server.write_all(words).is_err() {
                return;
            }
        }
        let _ = to_server.shutdown(Shutdown::Write);
    });
    let (heard, held) = mpsc::channel::<(Instant, Vec<u8>)>();
    let mut from_server = server;
    thread::spawn(move || {
        let mut chunk = [0u8; 65536];
        while let Ok(n @ 1..) = from_server.read(&mut chunk) {
            if heard.send((Instant::now(), chunk[..n].to_vec())).is_err() {
                return;
            }
        }
    });
    let mut to_client = client;
    thread::spawn(move || {
        for (at, bytes) in held {
            thread::sleep((at + lag.answers).saturating_duration_since(Instant::now()));
            if to_client.write_all(&bytes).is_err() {
                return;
            }
        }
        let _ = to_client.shutdown(Shutdown::Write);
    });
}

/// Where `needle` first appears in `haystack`.
fn find(haystack: &[u8], needle: &[u8]) -> Option<usize> {
    haystack.windows(needle.len()).position(|w| w == needle)
}
