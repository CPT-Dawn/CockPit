//! The camera switch (spec #52's sound deck): a `camera` Command turns the USB camera off or on for
//! real through its `authorized` file, the Host remembers that choice and keeps to it across its
//! own restarts and the camera's replugs, and a process holding a video device open makes the
//! camera `in_use`. The test plays the app on the link the Host dialed, over a fake sysfs and
//! /proc under the rig's root.

mod support;

use std::time::Duration;

use serde_json::{Value, json};

use support::*;

/// A cadence long enough that a Snapshot within a second of a Command was sent for it.
const SLOW: &str = "cadence_ms = 60000\n";

fn rig_with_camera(config: &str) -> Rig {
    let rig = Rig::new();
    rig.write_config(&(rig.base_config() + config));
    rig.plug_camera();
    rig
}

/// The Host on `rig`, its link dialled, and its first Snapshot that shows the camera.
fn linked(rig: &Rig) -> (Host, App, Value) {
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    let first = app.snapshot_where(Duration::from_secs(5), |s| {
        s["sound"].get("camera").is_some()
    });
    app.catch_up();
    (host, app, first)
}

fn camera(app: &mut App, id: &str, on: bool) -> Value {
    app.send(&format!(
        r#"{{"version":1,"id":"{id}","command":"camera","on":{on}}}"#
    ));
    app.snapshot_where(Duration::from_secs(1), |s| s["answer"]["id"] == id)
}

#[test]
fn a_camera_command_writes_the_cameras_authorized_file_and_the_snapshot_sent_at_once_shows_it() {
    let rig = rig_with_camera(SLOW);
    let (_host, mut app, first) = linked(&rig);
    assert_eq!(
        first["sound"]["camera"],
        json!({ "on": true, "in_use": false })
    );

    let off = camera(&mut app, "k1", false);
    assert_eq!(off["answer"], json!({ "id": "k1", "ok": true }));
    assert_eq!(
        off["sound"]["camera"],
        json!({ "on": false, "in_use": false })
    );
    assert_eq!(rig.camera_authorized(), "0");
    assert_eq!(rig.keyboard_authorized(), "1", "only the camera goes off");

    // Off, the kernel takes the camera's interfaces away; the Host still knows it.
    rig.deauthorize_camera_interfaces();
    let on = camera(&mut app, "k2", true);
    assert_eq!(on["answer"], json!({ "id": "k2", "ok": true }));
    assert_eq!(on["sound"]["camera"]["on"], true);
    assert_eq!(rig.camera_authorized(), "1");
}

#[test]
fn a_pc_without_a_camera_sends_none_and_refuses_the_command() {
    let rig = Rig::new();
    rig.write_config(&(rig.base_config() + SLOW));
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    let first = app.next_snapshot();
    assert!(first["sound"].get("camera").is_none(), "{first}");

    let answered = camera(&mut app, "k1", false);
    assert_eq!(
        answered["answer"],
        json!({ "id": "k1", "ok": false, "error": "no camera" })
    );
}

#[test]
fn a_process_holding_a_video_device_open_makes_the_camera_in_use_at_the_beat() {
    let rig = rig_with_camera("cadence_ms = 200\n");
    // Some other device open elsewhere counts for nothing.
    rig.open_device(311, 3, "/dev/null");
    let (_host, mut app, _) = linked(&rig);
    let idle = app.snapshot_where(Duration::from_secs(2), |s| s["sound"]["camera"].is_object());
    assert_eq!(idle["sound"]["camera"]["in_use"], false);

    rig.open_device(4242, 27, "/dev/video0");
    app.snapshot_where(Duration::from_secs(3), |s| {
        s["sound"]["camera"] == json!({ "on": true, "in_use": true })
    });

    rig.end_process(4242);
    app.snapshot_where(Duration::from_secs(3), |s| {
        s["sound"]["camera"] == json!({ "on": true, "in_use": false })
    });

    // Off, nothing can hold it: it is never in use.
    rig.open_device(4243, 9, "/dev/video0");
    let off = camera(&mut app, "k1", false);
    assert_eq!(
        off["sound"]["camera"],
        json!({ "on": false, "in_use": false })
    );
    app.assert_silent_or(Duration::from_secs(1), |s| {
        s["sound"]["camera"] == json!({ "on": false, "in_use": false })
    });
}

#[test]
fn the_choice_is_reapplied_when_the_host_starts_again() {
    let rig = rig_with_camera(SLOW);
    {
        let (_host, mut app, _) = linked(&rig);
        camera(&mut app, "k1", false);
        assert_eq!(rig.camera_authorized(), "0");
    }
    // The PC reboots: the kernel lets the camera work again.
    rig.unplug_camera();
    rig.plug_camera();
    rig.tablet_absent();

    // The Host keeps the camera off from its start, tablet or none.
    let _host = rig.start();
    rig.wait_camera_authorized("0", Duration::from_secs(3));
}

#[test]
fn the_choice_is_reapplied_whenever_the_camera_reappears() {
    let rig = rig_with_camera(SLOW);
    let (_host, mut app, _) = linked(&rig);
    camera(&mut app, "k1", false);

    // Replugged, the camera comes back working, and the Host turns it off again.
    rig.unplug_camera();
    rig.plug_camera();
    rig.wait_camera_authorized("0", Duration::from_secs(3));
    assert_eq!(rig.keyboard_authorized(), "1");

    // Turned on, it stays on through a replug too.
    camera(&mut app, "k2", true);
    rig.unplug_camera();
    rig.plug_camera();
    // Nothing to wait for: past the keeper's next look (once a second) with the camera still on
    // proves it leaves it on.
    std::thread::sleep(Duration::from_millis(1500));
    assert_eq!(rig.camera_authorized(), "1");
}

#[test]
fn an_outside_write_is_left_alone_until_the_camera_reappears() {
    let rig = rig_with_camera(SLOW);
    let (_host, mut app, _) = linked(&rig);
    camera(&mut app, "k1", false);

    // Something else on the PC turns the camera back on: the Host leaves it be.
    std::fs::write(rig.camera_dir().join("authorized"), "1\n").unwrap();
    // Past the keeper's next look (once a second) with the camera still on proves it.
    std::thread::sleep(Duration::from_millis(1500));
    assert_eq!(rig.camera_authorized(), "1");

    // Replugged, it is the CockPit's choice that comes back.
    rig.unplug_camera();
    rig.plug_camera();
    rig.wait_camera_authorized("0", Duration::from_secs(3));
}

#[test]
fn in_standby_a_process_opening_the_camera_still_makes_it_in_use() {
    let rig = Rig::new();
    rig.plug_camera();
    rig.tablet_present();
    let compositor = rig.compositor();
    let host = rig.start_on_wayland();
    let mut app = host.app();
    compositor.wait_notifications(1);
    compositor.idle();
    let idle = app.snapshot_where(Duration::from_secs(5), |s| {
        s["presence"] == "idle" && s["sound"]["camera"].is_object()
    });
    assert_eq!(idle["sound"]["camera"]["in_use"], false);

    // In Standby only news is sent, and the camera is looked at slowly: no Snapshot may come
    // for a while.
    rig.open_device(4242, 27, "/dev/video0");
    let live = news_where(&mut app, Duration::from_secs(10), |s| {
        s["sound"]["camera"] == json!({ "on": true, "in_use": true })
    });
    assert_eq!(live["presence"], "idle");

    rig.end_process(4242);
    news_where(&mut app, Duration::from_secs(10), |s| {
        s["sound"]["camera"] == json!({ "on": true, "in_use": false })
    });
}

/// The first Snapshot within `within` that `wanted` holds for, however long the quiet before it.
fn news_where(app: &mut App, within: Duration, wanted: impl Fn(&Value) -> bool) -> Value {
    let deadline = std::time::Instant::now() + within;
    loop {
        let left = deadline.saturating_duration_since(std::time::Instant::now());
        let line = app
            .next_line(left)
            .unwrap_or_else(|| panic!("no wanted Snapshot within {within:?}"));
        let snapshot = check_snapshot(&line);
        if wanted(&snapshot) {
            return snapshot;
        }
    }
}

#[test]
fn a_reapply_the_camera_refuses_at_first_is_tried_again_until_it_lands() {
    use std::os::unix::fs::PermissionsExt;
    let rig = rig_with_camera(SLOW);
    {
        let (_host, mut app, _) = linked(&rig);
        camera(&mut app, "k1", false);
    }
    // The PC reboots, and the Host starts before udev has let it write the camera's file.
    rig.unplug_camera();
    rig.plug_camera();
    rig.tablet_absent();
    let authorized = rig.camera_dir().join("authorized");
    std::fs::set_permissions(&authorized, std::fs::Permissions::from_mode(0o444)).unwrap();
    let _host = rig.start();
    // Past the keeper's first looks, which the file refused.
    std::thread::sleep(Duration::from_millis(1500));
    assert_eq!(rig.camera_authorized(), "1");

    // Once udev grants the write, the camera goes off with no replug.
    std::fs::set_permissions(&authorized, std::fs::Permissions::from_mode(0o644)).unwrap();
    rig.wait_camera_authorized("0", Duration::from_secs(3));
}
