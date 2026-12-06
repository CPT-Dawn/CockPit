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

/// Puts the PC in Standby through the fake compositor and returns the first idle Snapshot.
fn go_idle(compositor: &Compositor, app: &mut Client) -> serde_json::Value {
    compositor.wait_notifications(1);
    compositor.idle();
    app.snapshot_where(SOON, |s| presence(s) == "idle")
}

#[test]
fn sends_nothing_while_idle_until_presence_changes() {
    let rig = Rig::new();
    rig.tablet_present();
    let compositor = rig.compositor();
    let host = rig.start_on_wayland();
    let mut app = host.connect();
    go_idle(&compositor, &mut app);
    app.assert_silent(Duration::from_secs(3));
    compositor.resume();
    let back = app
        .next_line(Duration::from_millis(500))
        .expect("no Snapshot right after the PC woke from idle");
    assert_eq!(presence(&check_snapshot(&back)), "active");
    // Active again: about one a second.
    app.next_snapshot();
    app.next_snapshot();
}

#[test]
fn an_app_that_connects_while_idle_gets_a_snapshot_at_once() {
    let rig = Rig::new();
    rig.tablet_present();
    let compositor = rig.compositor();
    let host = rig.start_on_wayland();
    let mut first = host.connect();
    go_idle(&compositor, &mut first);
    let mut second = host.connect();
    let line = second
        .next_line(Duration::from_millis(500))
        .expect("no Snapshot for an app that connected during Standby");
    assert_eq!(presence(&check_snapshot(&line)), "idle");
}
