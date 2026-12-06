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
use zbus::{MatchRule, Message};

use wayland_client::globals::{GlobalListContents, registry_queue_init};
use wayland_client::protocol::{wl_registry, wl_seat::WlSeat};
use wayland_client::{Connection, Dispatch, QueueHandle};
use wayland_protocols::ext::idle_notify::v1::client::ext_idle_notification_v1::{
    self, ExtIdleNotificationV1,
};
use wayland_protocols::ext::idle_notify::v1::client::ext_idle_notifier_v1::ExtIdleNotifierV1;

/// How long the Host waits before it tries a source again that failed or went away.
const RETRY: Duration = Duration::from_secs(10);

/// Calls `report` with true when the seat has had no input for `after`, and with false when it
/// is used again, on its own thread, until `report` returns false. Without a compositor that
/// offers ext-idle-notify the PC never counts as idle; the Host tries again every 10 s, since
/// the compositor may restart.
pub fn watch_idle(after: Duration, report: impl Fn(bool) -> bool + Send + 'static) {
    let timeout = u32::try_from(after.as_millis()).unwrap_or(u32::MAX);
    thread::spawn(move || {
        let report: Rc<dyn Fn(bool) -> bool> = Rc::new(report);
        let mut last_error = String::new();
        loop {
            let mut idle = Idle {
                report: report.clone(),
                idle: false,
                stopped: false,
            };
            let error = match follow_idle(timeout, &mut idle) {
                Ok(()) => return,
                Err(e) => e,
            };
            if idle.idle && !report(false) {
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
    /// What the Host was last told.
    idle: bool,
    stopped: bool,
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
    eprintln!(
        "cockpit-host: Wayland reports the PC idle after {} s without input",
        timeout / 1000
    );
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
        idle.idle = now;
        if !(idle.report)(now) {
            idle.stopped = true;
        }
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

/// Calls `report` with each change logind announces for the user's graphical session and for
/// the PC's sleep, on its own thread, until `report` returns false. It holds a sleep delay
/// lock while the PC is awake. Without logind the PC never counts as locked; the Host tries
/// again every 10 s.
pub fn watch_logind(report: impl Fn(Login) -> bool + Send + 'static) {
    thread::spawn(move || {
        let mut last_error = String::new();
        let mut locked = false;
        loop {
            let error = match follow_logind(&report, &mut locked) {
                Ok(()) => return,
                Err(e) => e.to_string(),
            };
            if locked {
                locked = false;
                if !report(Login::Locked(false)) {
                    return;
                }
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

fn follow_logind(report: &dyn Fn(Login) -> bool, locked: &mut bool) -> zbus::Result<()> {
    let bus = Bus::system()?;
    let dbus = DBusProxy::new(&bus)?;
    // Signals count only from the connection that owns logind's name.
    let logind = dbus.get_name_owner(LOGIN1.try_into()?)?.to_string();
    let manager = Proxy::new(&bus, LOGIN1, MANAGER_PATH, MANAGER_IFACE)?;
    // A user service is in no session of its own: the user's display session is the desk's.
    // SAFETY: getuid cannot fail and touches no memory.
    let uid = unsafe { libc::getuid() };
    let user: OwnedObjectPath = manager.call("GetUser", &(uid,))?;
    let (_, session): (String, OwnedObjectPath) =
        uncached(&bus, user.as_str(), USER_IFACE)?.get_property("Display")?;
    if session.as_str() == "/" {
        return Err(zbus::Error::Failure(
            "the user has no graphical session".into(),
        ));
    }
    let signals = MessageIterator::from(&bus);
    // Listening before the first look, so no change falls between the two.
    let rules = [
        MatchRule::builder()
            .msg_type(Type::Signal)
            .sender(LOGIN1)?
            .path(MANAGER_PATH)?
            .interface(MANAGER_IFACE)?
            .member("PrepareForSleep")?
            .build(),
        MatchRule::builder()
            .msg_type(Type::Signal)
            .sender(LOGIN1)?
            .path(session.as_str())?
            .interface(SESSION_IFACE)?
            .build(),
        MatchRule::builder()
            .msg_type(Type::Signal)
            .sender(LOGIN1)?
            .path(session.as_str())?
            .interface(PROPERTIES_IFACE)?
            .member("PropertiesChanged")?
            .arg(0, SESSION_IFACE)?
            .build(),
        MatchRule::builder()
            .msg_type(Type::Signal)
            .sender(DBUS)?
            .interface(DBUS)?
            .member("NameOwnerChanged")?
            .arg(0, LOGIN1)?
            .build(),
    ];
    for rule in rules {
        dbus.add_match_rule(rule)?;
    }
    let session_proxy = uncached(&bus, session.as_str(), SESSION_IFACE)?;
    let hint = session_proxy.get_property::<bool>("LockedHint")?;
    if !set(locked, hint, report) {
        return Ok(());
    }
    let mut inhibitor = inhibit(&manager);
    eprintln!(
        "cockpit-host: following logind's lock and sleep for session {}",
        session.as_str()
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
                    report(Login::Sleep(true, inhibitor.take()))
                } else {
                    inhibitor = inhibit(&manager);
                    report(Login::Sleep(false, None))
                }
            }
            (p, SESSION_IFACE, "Lock") if p == session.as_str() => set(locked, true, report),
            (p, SESSION_IFACE, "Unlock") if p == session.as_str() => set(locked, false, report),
            (p, PROPERTIES_IFACE, "PropertiesChanged") if p == session.as_str() => {
                let Ok((iface, mut changed, invalidated)) =
                    message
                        .body()
                        .deserialize::<(String, HashMap<String, OwnedValue>, Vec<String>)>()
                else {
                    continue;
                };
                if iface != SESSION_IFACE {
                    continue;
                }
                let hint = match changed.remove("LockedHint") {
                    Some(value) => bool::try_from(value).ok(),
                    None if invalidated.iter().any(|name| name == "LockedHint") => {
                        session_proxy.get_property::<bool>("LockedHint").ok()
                    }
                    None => None,
                };
                match hint {
                    Some(hint) => set(locked, hint, report),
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

/// Reports a lock state that differs from the last one; false when `report` asks to stop.
fn set(locked: &mut bool, now: bool, report: &dyn Fn(Login) -> bool) -> bool {
    if *locked == now {
        return true;
    }
    *locked = now;
    report(Login::Locked(now))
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
