//! Whether someone is at the PC: idle from Wayland's ext-idle-notify, locked and asleep from
//! logind. Each source runs on its own thread, blocked on its socket, and reports changes only.

use std::rc::Rc;
use std::thread;
use std::time::Duration;

use std::collections::HashMap;
use std::num::NonZeroU32;

use zbus::fdo::DBusProxy;
use zbus::message::Type;
use zbus::proxy::CacheProperties;
use zbus::{Connection as Bus, MessageStream, Proxy};
use zbus::{MatchRule, Message, ObjectPath, OwnedFd, OwnedObjectPath, OwnedVariant};

use crate::bus;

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
        keep_trying(
            "idle notices from Wayland",
            &mut idle,
            |idle| follow_idle(timeout, idle),
            // Until the compositor is back, someone is at the PC.
            |idle| idle.tell(false),
        );
    });
}

/// Follows a source with `follow` until it returns Ok, which it does once the Host has asked
/// to stop. Each time it fails, `lost` tells the Host what the source can no longer say, and
/// returns false when the Host asked to stop; then `follow` tries again after RETRY. A failure
/// is logged once, until a different one comes.
fn keep_trying<S>(
    news: &str,
    state: &mut S,
    follow: impl Fn(&mut S) -> Result<(), String>,
    lost: impl Fn(&mut S) -> bool,
) {
    let mut last_error = String::new();
    loop {
        let error = match follow(state) {
            Ok(()) => return,
            Err(e) => e,
        };
        if !lost(state) {
            return;
        }
        if error != last_error {
            eprintln!(
                "cockpit-host: no {news}: {error}; trying again every {}s",
                RETRY.as_secs()
            );
            last_error = error;
        }
        thread::sleep(RETRY);
    }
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
/// Where logind keeps its sessions.
const SESSIONS: &str = "/org/freedesktop/login1/session";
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
    /// The PC is awake: the first word once the Host listens for sleep, then after each sleep.
    Awake,
    /// The PC is about to sleep, with the Host's delay lock when logind granted one: closing it
    /// lets the PC go, so the Host closes it only once it has closed the app's link. Without
    /// one, logind does not wait for the Host, and the PC may sleep before the link is closed.
    Sleeping(Option<OwnedFd>),
}

/// Calls `report` with each change logind announces for the user's display session and for the
/// PC's sleep, until `report` returns false. Its first reports, whether the session is locked
/// and that the PC is awake, come once logind has answered and the Host listens, or once it
/// has failed to. It follows the user's display session as it moves, and holds a sleep delay
/// lock while the PC is awake, with or without a display session, when logind grants one (it
/// asks again each time the PC wakes). Lock and sleep each have a thread and a connection of
/// their own, which the thread drives in `zbus::block_on`, so nothing that goes wrong in following
/// the session can cost the sleep news or the delay lock. Without logind the PC counts as unlocked
/// and awake; the Host tries again every 10 s.
pub fn watch_logind(report: impl Fn(Login) -> bool + Clone + Send + 'static) {
    let lock = report.clone();
    thread::spawn(move || {
        let mut told = ToldLock {
            report: lock,
            locked: None,
        };
        keep_trying(
            "lock news from logind",
            &mut told,
            |told| zbus::block_on(follow_lock(told)).map_err(|e| e.to_string()),
            // Its word that the session unlocked may never come now.
            |told| told.locked(false),
        );
    });
    thread::spawn(move || {
        let mut told = ToldSleep {
            report,
            asleep: None,
        };
        keep_trying(
            "sleep news from logind",
            &mut told,
            |told| zbus::block_on(follow_sleep(told)).map_err(|e| e.to_string()),
            // Its word that the PC woke may never come now.
            |told| told.awake(),
        );
    });
}

/// What the Host has been told of the session's lock.
struct ToldLock<R> {
    report: R,
    /// None before the first word.
    locked: Option<bool>,
}

impl<R: Fn(Login) -> bool> ToldLock<R> {
    /// Tells the Host the lock state unless it already knows it; false when it asked to stop.
    fn locked(&mut self, now: bool) -> bool {
        if self.locked == Some(now) {
            return true;
        }
        self.locked = Some(now);
        (self.report)(Login::Locked(now))
    }
}

/// What the Host has been told of the PC's sleep.
struct ToldSleep<R> {
    report: R,
    /// Whether the PC is about to sleep; None before the first word.
    asleep: Option<bool>,
}

impl<R: Fn(Login) -> bool> ToldSleep<R> {
    /// Tells the Host the PC is about to sleep, handing it the delay lock.
    fn asleep(&mut self, delay: Option<OwnedFd>) -> bool {
        self.asleep = Some(true);
        (self.report)(Login::Sleeping(delay))
    }

    /// Tells the Host the PC is awake, unless it already knows it.
    fn awake(&mut self) -> bool {
        if self.asleep == Some(false) {
            return true;
        }
        self.asleep = Some(false);
        (self.report)(Login::Awake)
    }
}

/// A connection to logind that hears the signals its rules ask for, and logind's answers.
struct Logind {
    bus: Bus,
    dbus: DBusProxy<'static>,
    manager: Proxy<'static>,
    /// The connection that owns logind's name: only its word counts.
    owner: String,
    messages: MessageStream,
}

impl Logind {
    async fn connect() -> zbus::Result<Logind> {
        let bus = zbus::connection::Builder::system()
            .method_timeout(ANSWER)
            .build()
            .await?;
        let dbus = DBusProxy::new(&bus).await?;
        // Listening before each first look, so no change falls between the two.
        let messages = MessageStream::from(&bus);
        dbus.add_match_rule(
            MatchRule::builder()
                .msg_type(Type::Signal)
                .sender(DBUS)
                .interface(DBUS)
                .member("NameOwnerChanged")
                .arg(0, LOGIN1)
                .build()?,
        )
        .await?;
        let owner = dbus.get_name_owner(LOGIN1.try_into()?).await?.to_string();
        let manager = Proxy::new(&bus, LOGIN1, MANAGER_PATH, MANAGER_IFACE).await?;
        Ok(Logind {
            bus,
            dbus,
            manager,
            owner,
            messages,
        })
    }

    /// Hears the signals `rule` matches from now on.
    async fn listen(&self, rule: MatchRule<'_>) -> zbus::Result<()> {
        Ok(self.dbus.add_match_rule(rule).await?)
    }

    /// The next signal or answer from logind, in the order logind sent them; an error once
    /// logind restarts or the bus closes.
    async fn next(&mut self) -> zbus::Result<Message> {
        while let Some(message) = bus::next(&mut self.messages).await {
            let message = message?;
            let header = message.header();
            if header.message_type() == Type::MethodCall {
                continue;
            }
            let (sender, _, _, member) = names(&header);
            if sender == DBUS && member == "NameOwnerChanged" {
                if let Ok((name, _, _)) = message.body().deserialize::<(String, String, String)>()
                    && name == LOGIN1
                {
                    return Err(zbus::Error::Failure("logind restarted".into()));
                }
                continue;
            }
            if sender == self.owner {
                return Ok(message);
            }
        }
        Err(zbus::Error::Failure("the system bus closed".into()))
    }
}

/// A message's sender, path, interface and member, each empty when it has none.
fn names<'h>(header: &'h zbus::message::Header) -> (&'h str, &'h str, &'h str, &'h str) {
    (
        header.sender().map(|s| s.as_str()).unwrap_or_default(),
        header.path().map(|p| p.as_str()).unwrap_or_default(),
        header.interface().map(|i| i.as_str()).unwrap_or_default(),
        header.member().map(|m| m.as_str()).unwrap_or_default(),
    )
}

/// The user's display session as the watcher follows it.
enum Desk {
    /// The user has no display session: then nothing locks.
    Absent,
    /// The session at this path.
    At(OwnedObjectPath),
    /// logind did not say which: the watcher asks again at its next news of any session.
    Unknown,
}

impl Desk {
    /// Asks logind for the user's display session. The watcher hears every session's news from
    /// before it asks, so the news of a session it has just found is never lost.
    async fn find(user: &Proxy<'_>) -> Desk {
        let desk = match user
            .get_property::<(String, OwnedObjectPath)>("Display")
            .await
        {
            // "/" when the user has no display session.
            Ok((_, path)) if path.as_str() == "/" => Desk::Absent,
            Ok((_, path)) => Desk::At(path),
            Err(e) => {
                eprintln!("cockpit-host: logind did not say which session is the display: {e}");
                Desk::Unknown
            }
        };
        eprintln!(
            "cockpit-host: following logind's lock for session {}",
            desk.path()
        );
        desk
    }

    fn path(&self) -> &str {
        match self {
            Desk::At(path) => path.as_str(),
            Desk::Absent => "/",
            Desk::Unknown => "unknown",
        }
    }

    /// Asks logind whether the session is locked: never without one, or when logind does not
    /// say. With the answer comes the serial it replies to, when logind gave one: the signals
    /// queued ahead of that reply, logind sent before it, and they are news after it.
    async fn ask_locked(&self, bus: &Bus) -> (Option<bool>, Option<NonZeroU32>) {
        let Desk::At(path) = self else {
            return (Some(false), None);
        };
        let reply = bus::call(
            bus,
            LOGIN1,
            path.as_str(),
            PROPERTIES_IFACE,
            "Get",
            &(SESSION_IFACE, "LockedHint"),
        )
        .await;
        let (error, serial) = match reply {
            Ok(reply) if reply.message_type() == Type::MethodReturn => {
                let hint = reply
                    .body()
                    .deserialize::<OwnedVariant>()
                    .ok()
                    .and_then(|value| bool::try_from(value).ok());
                return (hint, reply.header().reply_serial());
            }
            // An error reply, which the signals logind sent ahead of it precede, as for an answer.
            Ok(reply) => {
                let serial = reply.header().reply_serial();
                (zbus::Error::from(reply), serial)
            }
            Err(e) => (e, None),
        };
        eprintln!("cockpit-host: logind did not say whether {path} is locked: {error}");
        (None, serial)
    }
}

/// Follows the lock of the user's display session, wherever it moves. A question logind fails
/// to answer costs the watcher no news: it keeps its connection, and with it every signal
/// already on the way.
async fn follow_lock(told: &mut ToldLock<impl Fn(Login) -> bool>) -> zbus::Result<()> {
    let mut logind = Logind::connect().await?;
    // A user service is in no session of its own: the user's display session is the desk's.
    // SAFETY: getuid cannot fail and touches no memory.
    let uid = unsafe { libc::getuid() };
    let user_path: OwnedObjectPath = logind.manager.call("GetUser", &(uid,)).await?;
    let user = uncached(&logind.bus, &user_path, USER_IFACE).await?;
    for rule in [
        properties_rule(user_path.as_str(), USER_IFACE)?,
        // Every session's, since the desk may move to any of them at any moment.
        MatchRule::builder()
            .msg_type(Type::Signal)
            .sender(LOGIN1)
            .path_namespace(SESSIONS)
            .interface(SESSION_IFACE)
            .build()?,
        MatchRule::builder()
            .msg_type(Type::Signal)
            .sender(LOGIN1)
            .path_namespace(SESSIONS)
            .interface(PROPERTIES_IFACE)
            .member("PropertiesChanged")
            .arg(0, SESSION_IFACE)
            .build()?,
    ] {
        logind.listen(rule).await?;
    }
    let mut desk = Desk::find(&user).await;
    let (hint, mut fence) = desk.ask_locked(&logind.bus).await;
    let mut locked = hint.unwrap_or(false);
    // The Host hears the lock state only once the watcher has caught up with logind's reply:
    // a Lock queued ahead of it is newer than the hint.
    if fence.is_none() && !told.locked(locked) {
        return Ok(());
    }
    loop {
        let message = logind.next().await?;
        let header = message.header();
        if header.message_type() != Type::Signal {
            if fence.is_none() || header.reply_serial() != fence {
                continue;
            }
            fence = None;
        } else {
            let (_, path, interface, member) = names(&header);
            if matches!(desk, Desk::Unknown) && path.starts_with(SESSIONS) {
                desk = Desk::find(&user).await;
                let (hint, reply) = desk.ask_locked(&logind.bus).await;
                locked = hint.unwrap_or(false);
                fence = reply;
            }
            match (path, interface, member) {
                (p, PROPERTIES_IFACE, "PropertiesChanged") if p == user_path.as_str() => {
                    if changes(&message, USER_IFACE, "Display") == Change::None {
                        continue;
                    }
                    desk = Desk::find(&user).await;
                    let (hint, reply) = desk.ask_locked(&logind.bus).await;
                    locked = hint.unwrap_or(false);
                    fence = reply;
                }
                (p, SESSION_IFACE, "Lock") if p == desk.path() => locked = true,
                (p, SESSION_IFACE, "Unlock") if p == desk.path() => locked = false,
                (p, PROPERTIES_IFACE, "PropertiesChanged") if p == desk.path() => {
                    match changes(&message, SESSION_IFACE, "LockedHint") {
                        Change::To(value) => {
                            if let Ok(hint) = bool::try_from(value) {
                                locked = hint;
                            }
                        }
                        Change::Unsaid => {
                            let (hint, reply) = desk.ask_locked(&logind.bus).await;
                            locked = hint.unwrap_or(locked);
                            fence = reply;
                        }
                        Change::None => continue,
                    }
                }
                _ => continue,
            }
        }
        if fence.is_none() && !told.locked(locked) {
            return Ok(());
        }
    }
}

/// Follows the PC's sleep, holding a delay lock on it while the PC is awake, when logind grants
/// one.
async fn follow_sleep(told: &mut ToldSleep<impl Fn(Login) -> bool>) -> zbus::Result<()> {
    let mut logind = Logind::connect().await?;
    logind
        .listen(
            MatchRule::builder()
                .msg_type(Type::Signal)
                .sender(LOGIN1)
                .path(MANAGER_PATH)
                .interface(MANAGER_IFACE)
                .member("PrepareForSleep")
                .build()?,
        )
        .await?;
    let mut inhibitor = inhibit(&logind.manager).await;
    // Only now does the Host hear of sleep, so it can close the app's link: before the PC goes
    // with the delay lock, else as soon as it hears.
    if !told.awake() {
        return Ok(());
    }
    eprintln!("cockpit-host: following logind's sleep");
    loop {
        let message = logind.next().await?;
        let header = message.header();
        let (_, path, interface, member) = names(&header);
        if header.message_type() != Type::Signal
            || (path, interface, member) != (MANAGER_PATH, MANAGER_IFACE, "PrepareForSleep")
        {
            continue;
        }
        let Ok(start) = message.body().deserialize::<bool>() else {
            continue;
        };
        let keep_on = if start {
            told.asleep(inhibitor.take())
        } else {
            inhibitor = inhibit(&logind.manager).await;
            told.awake()
        };
        if !keep_on {
            return Ok(());
        }
    }
}

/// Matches logind's PropertiesChanged for `interface` on the object at `path`.
fn properties_rule<'a>(path: &'a str, interface: &'a str) -> zbus::Result<MatchRule<'a>> {
    MatchRule::builder()
        .msg_type(Type::Signal)
        .sender(LOGIN1)
        .path(path)
        .interface(PROPERTIES_IFACE)
        .member("PropertiesChanged")
        .arg(0, interface)
        .build()
}

/// What a PropertiesChanged signal says of one property.
#[derive(Debug, PartialEq)]
enum Change {
    /// It leaves the property alone.
    None,
    /// The property changed to this value.
    To(OwnedVariant),
    /// The property changed; ask for its value.
    Unsaid,
}

/// What a PropertiesChanged `message` for `interface` says of `property`.
fn changes(message: &Message, interface: &str, property: &str) -> Change {
    let Ok((iface, mut changed, invalidated)) =
        message
            .body()
            .deserialize::<(String, HashMap<String, OwnedVariant>, Vec<String>)>()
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
async fn uncached<'a>(
    bus: &Bus,
    path: impl Into<ObjectPath<'a>>,
    interface: &'a str,
) -> zbus::Result<Proxy<'a>> {
    zbus::proxy::Builder::new(bus)
        .destination(LOGIN1)
        .path(path)
        .interface(interface)
        .cache_properties(CacheProperties::No)
        .build()
        .await
}

/// A delay lock on sleep, so the Host can close the app's link before the PC goes; None when
/// logind refuses one, and then the link drops with the USB link instead.
async fn inhibit(manager: &Proxy<'_>) -> Option<OwnedFd> {
    let lock = manager
        .call(
            "Inhibit",
            &(
                "sleep",
                "CockPit",
                "Blacks the tablet out before the PC sleeps",
                "delay",
            ),
        )
        .await;
    match lock {
        Ok(fd) => Some(fd),
        Err(e) => {
            eprintln!("cockpit-host: logind gave no sleep delay lock: {e}");
            None
        }
    }
}
