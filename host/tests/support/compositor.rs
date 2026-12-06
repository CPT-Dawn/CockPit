//! A fake Wayland compositor that offers a seat and ext-idle-notify, and says idle or resumed
//! when a test tells it to, so no test depends on the desktop it runs on.

use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::{self, Receiver, Sender};
use std::sync::{Arc, Mutex};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

use wayland_protocols::ext::idle_notify::v1::server::ext_idle_notification_v1::{
    self, ExtIdleNotificationV1,
};
use wayland_protocols::ext::idle_notify::v1::server::ext_idle_notifier_v1::{
    self, ExtIdleNotifierV1,
};
use wayland_server::backend::{ClientData, ClientId, DisconnectReason};
use wayland_server::protocol::wl_seat::{self, WlSeat};
use wayland_server::{
    Client, DataInit, Dispatch, Display, DisplayHandle, GlobalDispatch, ListeningSocket, New,
    Resource,
};

/// The socket's name inside the rig's runtime directory.
pub const WAYLAND_DISPLAY: &str = "wayland-test";

enum Order {
    Idle,
    Resume,
    /// Restarts the compositor, which ends every client's connection.
    DropClients,
    /// Stops answering, as a hung compositor does: clients still connect, nothing replies.
    Freeze,
}

pub struct Compositor {
    orders: Sender<Order>,
    /// The timeout, in milliseconds, of each idle notification a client asked for.
    timeouts: Arc<Mutex<Vec<u32>>>,
    stop: Arc<AtomicBool>,
    thread: Option<JoinHandle<()>>,
}

struct State {
    notifications: Vec<ExtIdleNotificationV1>,
    timeouts: Arc<Mutex<Vec<u32>>>,
}

struct Peer;

impl ClientData for Peer {
    fn initialized(&self, _: ClientId) {}
    fn disconnected(&self, _: ClientId, _: DisconnectReason) {}
}

impl Compositor {
    /// Listens on `WAYLAND_DISPLAY` inside `runtime_dir`.
    pub fn start(runtime_dir: PathBuf) -> Compositor {
        let socket = ListeningSocket::bind_absolute(runtime_dir.join(WAYLAND_DISPLAY)).unwrap();
        let (orders, inbox) = mpsc::channel();
        let timeouts = Arc::new(Mutex::new(Vec::new()));
        let stop = Arc::new(AtomicBool::new(false));
        let state = State {
            notifications: Vec::new(),
            timeouts: timeouts.clone(),
        };
        let stopping = stop.clone();
        let thread = thread::spawn(move || serve(socket, state, inbox, stopping));
        Compositor {
            orders,
            timeouts,
            stop,
            thread: Some(thread),
        }
    }

    /// Tells every client that the seat has gone idle.
    pub fn idle(&self) {
        self.orders.send(Order::Idle).unwrap();
    }

    /// Tells every client that the seat is in use again.
    pub fn resume(&self) {
        self.orders.send(Order::Resume).unwrap();
    }

    pub fn freeze(&self) {
        self.orders.send(Order::Freeze).unwrap();
    }

    pub fn drop_clients(&self) {
        self.orders.send(Order::DropClients).unwrap();
    }

    pub fn timeouts(&self) -> Vec<u32> {
        self.timeouts.lock().unwrap().clone()
    }

    /// Waits until clients have asked for `count` idle notifications in all, and returns their timeouts.
    pub fn wait_notifications(&self, count: usize) -> Vec<u32> {
        self.wait_notifications_within(count, Duration::from_secs(10))
    }

    pub fn wait_notifications_within(&self, count: usize, within: Duration) -> Vec<u32> {
        let deadline = Instant::now() + within;
        loop {
            let timeouts = self.timeouts();
            if timeouts.len() >= count {
                return timeouts;
            }
            assert!(
                Instant::now() < deadline,
                "expected {count} idle notifications, clients asked for {timeouts:?}"
            );
            thread::sleep(Duration::from_millis(20));
        }
    }
}

impl Drop for Compositor {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::SeqCst);
        if let Some(thread) = self.thread.take() {
            let _ = thread.join();
        }
    }
}

fn serve(socket: ListeningSocket, mut state: State, inbox: Receiver<Order>, stop: Arc<AtomicBool>) {
    // Each pass is one run of the compositor: a restart drops it, and every client with it.
    while !stop.load(Ordering::SeqCst) {
        let mut display: Display<State> = Display::new().unwrap();
        let handle = display.handle();
        handle.create_global::<State, WlSeat, ()>(7, ());
        handle.create_global::<State, ExtIdleNotifierV1, ()>(1, ());
        state.notifications.clear();
        let mut restart = false;
        let mut frozen = false;
        while !restart && !stop.load(Ordering::SeqCst) {
            while let Ok(order) = inbox.try_recv() {
                match order {
                    Order::Idle => state.notifications.iter().for_each(|n| n.idled()),
                    Order::Resume => state.notifications.iter().for_each(|n| n.resumed()),
                    Order::DropClients => restart = true,
                    Order::Freeze => frozen = true,
                }
            }
            if frozen {
                thread::sleep(Duration::from_millis(10));
                continue;
            }
            while let Ok(Some(stream)) = socket.accept() {
                handle
                    .clone()
                    .insert_client(stream, Arc::new(Peer))
                    .unwrap();
            }
            let _ = display.dispatch_clients(&mut state);
            let _ = display.flush_clients();
            thread::sleep(Duration::from_millis(10));
        }
    }
}

impl GlobalDispatch<WlSeat, ()> for State {
    fn bind(
        _: &mut State,
        _: &DisplayHandle,
        _: &Client,
        resource: New<WlSeat>,
        _: &(),
        data_init: &mut DataInit<'_, State>,
    ) {
        data_init.init(resource, ());
    }
}

impl Dispatch<WlSeat, ()> for State {
    fn request(
        _: &mut State,
        _: &Client,
        _: &WlSeat,
        _: wl_seat::Request,
        _: &(),
        _: &DisplayHandle,
        _: &mut DataInit<'_, State>,
    ) {
    }
}

impl GlobalDispatch<ExtIdleNotifierV1, ()> for State {
    fn bind(
        _: &mut State,
        _: &DisplayHandle,
        _: &Client,
        resource: New<ExtIdleNotifierV1>,
        _: &(),
        data_init: &mut DataInit<'_, State>,
    ) {
        data_init.init(resource, ());
    }
}

impl Dispatch<ExtIdleNotifierV1, ()> for State {
    fn request(
        state: &mut State,
        _: &Client,
        _: &ExtIdleNotifierV1,
        request: ext_idle_notifier_v1::Request,
        _: &(),
        _: &DisplayHandle,
        data_init: &mut DataInit<'_, State>,
    ) {
        if let ext_idle_notifier_v1::Request::GetIdleNotification { id, timeout, .. } = request {
            state.notifications.push(data_init.init(id, ()));
            state.timeouts.lock().unwrap().push(timeout);
        }
    }
}

impl Dispatch<ExtIdleNotificationV1, ()> for State {
    fn request(
        state: &mut State,
        _: &Client,
        resource: &ExtIdleNotificationV1,
        request: ext_idle_notification_v1::Request,
        _: &(),
        _: &DisplayHandle,
        _: &mut DataInit<'_, State>,
    ) {
        if let ext_idle_notification_v1::Request::Destroy = request {
            state.notifications.retain(|n| n.id() != resource.id());
        }
    }
}
