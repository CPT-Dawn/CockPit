//! Whether someone is at the PC: idle from Wayland's ext-idle-notify, locked and asleep from
//! logind. Each source runs on its own thread, blocked on its socket, and reports changes only.

use std::rc::Rc;
use std::thread;
use std::time::Duration;

use std::collections::HashMap;

use zbus::blocking::fdo::DBusProxy;
use zbus::blocking::{Connection as Bus, MessageIterator, Proxy};
use zbus::message::Type;
use zbus::proxy::CacheProperties;
use zbus::zvariant::{OwnedFd, OwnedObjectPath, OwnedValue};
use zbus::{MatchRule, Message, OwnedMatchRule};

use wayland_client::globals::{GlobalListContents, registry_queue_init};
use wayland_client::protocol::{wl_registry, wl_seat::WlSeat};
use wayland_client::{Connection, Dispatch, QueueHandle};
use wayland_protocols::ext::idle_notify::v1::client::ext_idle_notification_v1::{
    self, ExtIdleNotificationV1,
};
use wayland_protocols::ext::idle_notify::v1::client::ext_idle_notifier_v1::ExtIdleNotifierV1;

/// How long the Host waits before it tries a source again that failed or went away.
const RETRY: Duration = Duration::from_secs(10);
/// How long logind may take to answer before the Host gives up on it for now.
const ANSWER: Duration = Duration::from_secs(3);

/// Calls `report` with true when the seat has had no input for `after`, and with false when it
/// is used again, on its own thread, until `report` returns false. Its first report comes as
/// soon as the compositor has taken the request, or has failed to. Without a compositor that
/// offers ext-idle-notify the PC counts as in use; the Host tries again every 10 s, since the
/// compositor may restart.
pub fn watch_idle(after: Duration, report: impl Fn(bool) -> bool + Send + 'static) {
    let timeout = u32::try_from(after.as_millis()).unwrap_or(u32::MAX);
    thread::spawn(move || {
        let mut idle = Idle {
            report: Rc::new(report),
            told: None,
            stopped: false,
        };
        let mut last_error = String::new();
        loop {
            let error = match follow_idle(timeout, &mut idle) {
                Ok(()) => return,
                Err(e) => e,
            };
            if !idle.tell(false) {
                return;
            }
            if error != last_error {
                eprintln!(
                    "cockpit-host: no idle notices from Wayland: {error}; trying again every {}s",
                    RETRY.as_secs()
                );
                last_error = error;
            }
            thread::sleep(RETRY);
        }
    });
}

struct Idle {
    report: Rc<dyn Fn(bool) -> bool>,
    /// What the Host was last told; None before the first word.
    told: Option<bool>,
    stopped: bool,
}

impl Idle {
    /// Tells the Host `now` unless it already knows; false when it asked to stop.
    fn tell(&mut self, now: bool) -> bool {
        if self.told != Some(now) {
            self.told = Some(now);
            self.stopped = !(self.report)(now);
        }
        !self.stopped
    }
}

/// Follows the compositor's idle notices until the connection fails; Ok when `report` asked to stop.
fn follow_idle(timeout: u32, idle: &mut Idle) -> Result<(), String> {
    let connection = Connection::connect_to_env().map_err(|e| e.to_string())?;
    let (globals, mut queue) =
        registry_queue_init::<Idle>(&connection).map_err(|e| e.to_string())?;
    let handle = queue.handle();
    let seat: WlSeat = globals
        .bind(&handle, 1..=1, ())
        .map_err(|e| format!("no seat: {e}"))?;
    let notifier: ExtIdleNotifierV1 = globals
        .bind(&handle, 1..=1, ())
        .map_err(|e| format!("no ext_idle_notifier_v1: {e}"))?;
    notifier.get_idle_notification(timeout, &seat, &handle, ());
    queue.roundtrip(idle).map_err(|e| e.to_string())?;
    eprintln!(
        "cockpit-host: Wayland reports the PC idle after {} s without input",
        timeout / 1000
    );
    // Until the compositor says otherwise, someone is at the PC.
    if idle.told.is_none() && !idle.tell(false) {
        return Ok(());
    }
    while !idle.stopped {
        queue.blocking_dispatch(idle).map_err(|e| e.to_string())?;
    }
    Ok(())
}

impl Dispatch<ExtIdleNotificationV1, ()> for Idle {
    fn event(
        idle: &mut Self,
        _: &ExtIdleNotificationV1,
        event: ext_idle_notification_v1::Event,
        _: &(),
        _: &Connection,
        _: &QueueHandle<Self>,
    ) {
        let now = match event {
            ext_idle_notification_v1::Event::Idled => true,
            ext_idle_notification_v1::Event::Resumed => false,
            _ => return,
        };
        idle.tell(now);
    }
}

impl Dispatch<wl_registry::WlRegistry, GlobalListContents> for Idle {
    fn event(
        _: &mut Self,
        _: &wl_registry::WlRegistry,
        _: wl_registry::Event,
        _: &GlobalListContents,
        _: &Connection,
        _: &QueueHandle<Self>,
    ) {
    }
}

impl Dispatch<WlSeat, ()> for Idle {
    fn event(
        _: &mut Self,
        _: &WlSeat,
        _: <WlSeat as wayland_client::Proxy>::Event,
        _: &(),
        _: &Connection,
        _: &QueueHandle<Self>,
    ) {
    }
}

impl Dispatch<ExtIdleNotifierV1, ()> for Idle {
    fn event(
        _: &mut Self,
        _: &ExtIdleNotifierV1,
        _: <ExtIdleNotifierV1 as wayland_client::Proxy>::Event,
        _: &(),
        _: &Connection,
        _: &QueueHandle<Self>,
    ) {
    }
}

const LOGIN1: &str = "org.freedesktop.login1";
const MANAGER_PATH: &str = "/org/freedesktop/login1";
const MANAGER_IFACE: &str = "org.freedesktop.login1.Manager";
const USER_IFACE: &str = "org.freedesktop.login1.User";
const SESSION_IFACE: &str = "org.freedesktop.login1.Session";
const PROPERTIES_IFACE: &str = "org.freedesktop.DBus.Properties";
/// The bus itself, the only sender whose word on names counts.
const DBUS: &str = "org.freedesktop.DBus";

/// What logind says about the user's graphical session and the PC.
pub enum Login {
    /// The session locked (true) or unlocked (false).
    Locked(bool),
    /// The PC is about to sleep (true) or has woken (false). Before sleep, the Host's delay
    /// lock comes along: closing it lets the PC go, so the Host closes it only once it has
    /// closed the app's link.
    Sleep(bool, Option<OwnedFd>),
}

/// Calls `report` with each change logind announces for the user's display session and for the
/// PC's sleep, on its own thread, until `report` returns false. Its first report, whether the
/// session is locked, comes as soon as logind has answered, or failed to. It holds a sleep delay
/// lock while the PC is awake, with or without a display session, and follows the user's display
/// session as it moves. Without logind the PC counts as unlocked and awake; the Host tries again
/// every 10 s.
pub fn watch_logind(report: impl Fn(Login) -> bool + Send + 'static) {
    thread::spawn(move || {
        let mut told = Told {
            report: &report,
            locked: None,
            asleep: false,
        };
        let mut last_error = String::new();
        loop {
            let error = match follow_logind(&mut told) {
                Ok(()) => return,
                Err(e) => e.to_string(),
            };
            // Its word that the PC woke, or unlocked, may never come now.
            if !told.locked(false) || !told.awake() {
                return;
            }
            if error != last_error {
                eprintln!(
                    "cockpit-host: no lock or sleep news from logind: {error}; trying again every {}s",
                    RETRY.as_secs()
                );
                last_error = error;
            }
            thread::sleep(RETRY);
        }
    });
}

/// What the Host has been told of logind's news.
struct Told<'a> {
    report: &'a dyn Fn(Login) -> bool,
    /// None before the first word.
    locked: Option<bool>,
    /// Between a sleep reported and the wake that follows it.
    asleep: bool,
}

impl Told<'_> {
    /// Tells the Host the lock state unless it already knows it; false when it asked to stop.
    fn locked(&mut self, now: bool) -> bool {
        if self.locked == Some(now) {
            return true;
        }
        self.locked = Some(now);
        (self.report)(Login::Locked(now))
    }

    /// Tells the Host the PC is about to sleep, handing it the delay lock.
    fn asleep(&mut self, delay: Option<OwnedFd>) -> bool {
        self.asleep = true;
        (self.report)(Login::Sleep(true, delay))
    }

    /// Tells the Host the PC is awake, if it was told otherwise.
    fn awake(&mut self) -> bool {
        if !self.asleep {
            return true;
        }
        self.asleep = false;
        (self.report)(Login::Sleep(false, None))
    }
}

/// The user's display session as the watcher follows it, with the bus rules that bring its news.
struct Desk {
    /// None while the user has no display session: then nothing locks.
    session: Option<(OwnedObjectPath, Proxy<'static>)>,
    rules: Vec<OwnedMatchRule>,
}

impl Desk {
    /// Finds the user's display session and listens to it; the rules come before any look, so
    /// no change falls between the two.
    fn find(bus: &Bus, dbus: &DBusProxy, user: &Proxy) -> zbus::Result<Desk> {
        let (_, display): (String, OwnedObjectPath) = user.get_property("Display")?;
        // "/" when the user has no display session.
        if display.as_str() == "/" {
            return Ok(Desk {
                session: None,
                rules: Vec::new(),
            });
        }
        let rules: Vec<OwnedMatchRule> = vec![
            MatchRule::builder()
                .msg_type(Type::Signal)
                .sender(LOGIN1)?
                .path(display.clone())?
                .interface(SESSION_IFACE)?
                .build()
                .into(),
            properties_rule(display.as_str(), SESSION_IFACE)?
                .to_owned()
                .into(),
        ];
        for rule in &rules {
            dbus.add_match_rule((**rule).clone())?;
        }
        let proxy = zbus::blocking::proxy::Builder::new(bus)
            .destination(LOGIN1)?
            .path(display.clone())?
            .interface(SESSION_IFACE)?
            .cache_properties(CacheProperties::No)
            .build()?;
        Ok(Desk {
            session: Some((display, proxy)),
            rules,
        })
    }

    fn path(&self) -> &str {
        self.session
            .as_ref()
            .map(|(path, _)| path.as_str())
            .unwrap_or("/")
    }

    /// Whether the session is locked: never without one.
    fn locked_hint(&self) -> zbus::Result<bool> {
        match &self.session {
            Some((_, proxy)) => proxy.get_property("LockedHint"),
            None => Ok(false),
        }
    }

    /// Stops listening to this session.
    fn leave(self, dbus: &DBusProxy) {
        for rule in self.rules {
            let _ = dbus.remove_match_rule((*rule).clone());
        }
    }
}

fn follow_logind(told: &mut Told) -> zbus::Result<()> {
    let bus = zbus::blocking::connection::Builder::system()?
        .method_timeout(ANSWER)
        .build()?;
    let dbus = DBusProxy::new(&bus)?;
    // Signals count only from the connection that owns logind's name.
    let logind = dbus.get_name_owner(LOGIN1.try_into()?)?.to_string();
    let manager = Proxy::new(&bus, LOGIN1, MANAGER_PATH, MANAGER_IFACE)?;
    // A user service is in no session of its own: the user's display session is the desk's.
    // SAFETY: getuid cannot fail and touches no memory.
    let uid = unsafe { libc::getuid() };
    let user_path: OwnedObjectPath = manager.call("GetUser", &(uid,))?;
    let user = uncached(&bus, user_path.as_str(), USER_IFACE)?;
    let signals = MessageIterator::from(&bus);
    // Listening before each first look, so no change falls between the two.
    for rule in [
        MatchRule::builder()
            .msg_type(Type::Signal)
            .sender(LOGIN1)?
            .path(MANAGER_PATH)?
            .interface(MANAGER_IFACE)?
            .member("PrepareForSleep")?
            .build(),
        properties_rule(user_path.as_str(), USER_IFACE)?,
        MatchRule::builder()
            .msg_type(Type::Signal)
            .sender(DBUS)?
            .interface(DBUS)?
            .member("NameOwnerChanged")?
            .arg(0, LOGIN1)?
            .build(),
    ] {
        dbus.add_match_rule(rule)?;
    }
    let mut desk = Desk::find(&bus, &dbus, &user)?;
    if !told.locked(desk.locked_hint()?) {
        return Ok(());
    }
    let mut inhibitor = inhibit(&manager);
    eprintln!(
        "cockpit-host: following logind's lock and sleep for session {}",
        desk.path()
    );
    for message in signals {
        let message: Message = message?;
        let header = message.header();
        if header.message_type() != Type::Signal {
            continue;
        }
        let sender = header.sender().map(|s| s.as_str()).unwrap_or_default();
        let path = header.path().map(|p| p.as_str()).unwrap_or_default();
        let interface = header.interface().map(|i| i.as_str()).unwrap_or_default();
        let member = header.member().map(|m| m.as_str()).unwrap_or_default();
        if sender == DBUS && member == "NameOwnerChanged" {
            if let Ok((name, _, _)) = message.body().deserialize::<(String, String, String)>()
                && name == LOGIN1
            {
                return Err(zbus::Error::Failure("logind restarted".into()));
            }
            continue;
        }
        if sender != logind {
            continue;
        }
        let keep_on = match (path, interface, member) {
            (MANAGER_PATH, MANAGER_IFACE, "PrepareForSleep") => {
                let Ok(start) = message.body().deserialize::<bool>() else {
                    continue;
                };
                if start {
                    told.asleep(inhibitor.take())
                } else {
                    inhibitor = inhibit(&manager);
                    told.awake()
                }
            }
            (p, PROPERTIES_IFACE, "PropertiesChanged") if p == user_path.as_str() => {
                if changes(&message, USER_IFACE, "Display") == Change::None {
                    continue;
                }
                // The desk moved to another session: follow it on this same connection, so no
                // sleep news queued behind this signal is lost and the delay lock stays held.
                let moved = Desk::find(&bus, &dbus, &user)?;
                std::mem::replace(&mut desk, moved).leave(&dbus);
                eprintln!(
                    "cockpit-host: following logind's lock for session {}",
                    desk.path()
                );
                told.locked(desk.locked_hint()?)
            }
            (p, SESSION_IFACE, "Lock") if p == desk.path() => told.locked(true),
            (p, SESSION_IFACE, "Unlock") if p == desk.path() => told.locked(false),
            (p, PROPERTIES_IFACE, "PropertiesChanged") if p == desk.path() => {
                let hint = match changes(&message, SESSION_IFACE, "LockedHint") {
                    Change::To(value) => bool::try_from(value).ok(),
                    Change::Unsaid => desk.locked_hint().ok(),
                    Change::None => None,
                };
                match hint {
                    Some(hint) => told.locked(hint),
                    None => true,
                }
            }
            _ => true,
        };
        if !keep_on {
            return Ok(());
        }
    }
    Err(zbus::Error::Failure("the system bus closed".into()))
}

/// Matches logind's PropertiesChanged for `interface` on the object at `path`.
fn properties_rule<'a>(path: &'a str, interface: &'a str) -> zbus::Result<MatchRule<'a>> {
    Ok(MatchRule::builder()
        .msg_type(Type::Signal)
        .sender(LOGIN1)?
        .path(path)?
        .interface(PROPERTIES_IFACE)?
        .member("PropertiesChanged")?
        .arg(0, interface)?
        .build())
}

/// What a PropertiesChanged signal says of one property.
#[derive(Debug, PartialEq)]
enum Change {
    /// It leaves the property alone.
    None,
    /// The property changed to this value.
    To(OwnedValue),
    /// The property changed; ask for its value.
    Unsaid,
}

/// What a PropertiesChanged `message` for `interface` says of `property`.
fn changes(message: &Message, interface: &str, property: &str) -> Change {
    let Ok((iface, mut changed, invalidated)) =
        message
            .body()
            .deserialize::<(String, HashMap<String, OwnedValue>, Vec<String>)>()
    else {
        return Change::None;
    };
    if iface != interface {
        return Change::None;
    }
    match changed.remove(property) {
        Some(value) => Change::To(value),
        None if invalidated.iter().any(|name| name == property) => Change::Unsaid,
        None => Change::None,
    }
}

/// A proxy that asks logind each time, so a property is never read from a stale cache.
fn uncached<'a>(bus: &Bus, path: &'a str, interface: &'a str) -> zbus::Result<Proxy<'a>> {
    zbus::blocking::proxy::Builder::new(bus)
        .destination(LOGIN1)?
        .path(path)?
        .interface(interface)?
        .cache_properties(CacheProperties::No)
        .build()
}

/// A delay lock on sleep, so the Host can close the app's link before the PC goes; None when
/// logind refuses one, and then the link drops with the USB link instead.
fn inhibit(manager: &Proxy) -> Option<OwnedFd> {
    let lock = manager.call(
        "Inhibit",
        &(
            "sleep",
            "CockPit",
            "Blacks the tablet out before the PC sleeps",
            "delay",
        ),
    );
    match lock {
        Ok(fd) => Some(fd),
        Err(e) => {
            eprintln!("cockpit-host: logind gave no sleep delay lock: {e}");
            None
        }
    }
}
