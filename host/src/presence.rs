//! Whether someone is at the PC: idle from Wayland's ext-idle-notify, locked and asleep from
//! logind. Each source runs on its own thread, blocked on its socket, and reports changes only.

use std::rc::Rc;
use std::thread;
use std::time::Duration;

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
