//! Presence: the Host learns it from Wayland's idle notifications and from logind, sends it in
//! every Snapshot, and sends only on change while the PC is idle or locked.

mod support;

use std::time::Duration;

use support::*;

const SOON: Duration = Duration::from_secs(5);

fn presence(snapshot: &serde_json::Value) -> &str {
    snapshot["presence"].as_str().unwrap_or("missing")
}

#[test]
fn sends_active_presence_while_nothing_says_otherwise() {
    let rig = Rig::new();
    rig.tablet_present();
    let host = rig.start();
    let mut app = host.connect();
    let snapshot = app.next_snapshot();
    assert_eq!(snapshot["presence"], "active");
}

#[test]
fn follows_wayland_idle_and_resume_in_the_presence_it_sends() {
    let rig = Rig::new();
    rig.tablet_present();
    let compositor = rig.compositor();
    let host = rig.start_on_wayland();
    compositor.wait_notifications(1);
    let mut app = host.connect();
    compositor.idle();
    app.snapshot_where(SOON, |s| presence(s) == "idle");
    compositor.resume();
    app.snapshot_where(SOON, |s| presence(s) == "active");
}

#[test]
fn asks_wayland_for_idle_after_five_minutes_by_default() {
    let rig = Rig::new();
    let compositor = rig.compositor();
    let _host = rig.start_on_wayland();
    assert_eq!(compositor.wait_notifications(1), vec![5 * 60 * 1000]);
}

#[test]
fn asks_wayland_for_idle_after_the_minutes_its_config_names() {
    let rig = Rig::new();
    rig.write_config(&format!("{}idle_minutes = 7\n", rig.base_config()));
    let compositor = rig.compositor();
    let _host = rig.start_on_wayland();
    assert_eq!(compositor.wait_notifications(1), vec![7 * 60 * 1000]);
}
