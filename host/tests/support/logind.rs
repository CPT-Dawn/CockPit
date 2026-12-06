//! A fake logind on a private system bus: one user whose graphical session can lock, unlock and
//! go to sleep when a test says so, and that hands out sleep inhibitors the test can watch.

use std::io::{ErrorKind, Read};
use std::os::unix::net::UnixStream;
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
}

#[zbus::interface(name = "org.freedesktop.login1.Manager")]
impl Manager {
    fn get_user(&self, _uid: u32) -> OwnedObjectPath {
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

struct User;

#[zbus::interface(name = "org.freedesktop.login1.User")]
impl User {
    #[zbus(property)]
    fn display(&self) -> (String, OwnedObjectPath) {
        (
            "32".into(),
            OwnedObjectPath::try_from(SESSION_PATH).unwrap(),
        )
    }
}

struct Session {
    locked_hint: bool,
}

#[zbus::interface(name = "org.freedesktop.login1.Session")]
impl Session {
    #[zbus(property)]
    fn locked_hint(&self) -> bool {
        self.locked_hint
    }

    #[zbus(signal)]
    async fn lock(emitter: &SignalEmitter<'_>) -> zbus::Result<()>;

    #[zbus(signal)]
    async fn unlock(emitter: &SignalEmitter<'_>) -> zbus::Result<()>;
}

pub struct Logind {
    pub bus: Bus,
    connection: Connection,
    inhibitors: Arc<Mutex<Vec<Inhibitor>>>,
}

impl Logind {
    pub fn start(rig: &Rig) -> Logind {
        Logind::start_locked(rig, false)
    }

    /// A logind whose session's LockedHint is `locked` from the start.
    pub fn start_locked(rig: &Rig, locked: bool) -> Logind {
        let bus = Bus::start_at(rig, "system-bus");
        let inhibitors = Arc::new(Mutex::new(Vec::new()));
        let connection = zbus::blocking::connection::Builder::address(bus.address.as_str())
            .unwrap()
            .name(LOGIN1)
            .unwrap()
            .serve_at(
                MANAGER_PATH,
                Manager {
                    inhibitors: inhibitors.clone(),
                },
            )
            .unwrap()
            .serve_at(USER_PATH, User)
            .unwrap()
            .serve_at(
                SESSION_PATH,
                Session {
                    locked_hint: locked,
                },
            )
            .unwrap()
            .serve_at(OTHER_SESSION_PATH, Session { locked_hint: false })
            .unwrap()
            .build()
            .unwrap();
        Logind {
            bus,
            connection,
            inhibitors,
        }
    }

    fn emit(&self, path: &str, signal: &str) {
        let iface = self
            .connection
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

    /// Sets the graphical session's LockedHint, as a screen locker does, and tells the bus.
    pub fn set_locked_hint(&self, locked: bool) {
        let iface = self
            .connection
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
            .connection
            .object_server()
            .interface::<_, Manager>(MANAGER_PATH)
            .unwrap();
        zbus::block_on(async {
            Manager::prepare_for_sleep(iface.signal_emitter(), start)
                .await
                .unwrap();
        });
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
