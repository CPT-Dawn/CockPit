mod support;

use std::time::Duration;

use support::*;

#[test]
fn sends_valid_snapshots_with_ram_and_time_once_the_tablet_is_listed() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.connect();
    rig.tablet_present();

    let snapshot = app.next_snapshot();

    assert_eq!(snapshot["version"], 1);
    assert_eq!(snapshot["system"]["ram"]["total_bytes"], 33_347_502_080u64);
    assert_eq!(
        snapshot["system"]["ram"]["available_bytes"],
        12_595_200_000u64
    );
    assert_eq!(snapshot["system"]["ram"]["used_bytes"], 20_752_302_080u64);
    let generated: jiff::Timestamp = snapshot["generated_at"].as_str().unwrap().parse().unwrap();
    let age = jiff::Timestamp::now().duration_since(generated);
    assert!(
        age.unsigned_abs() < Duration::from_secs(10),
        "generated_at is {age:?} away from now"
    );
}

#[test]
fn sends_nothing_and_opens_no_tunnel_while_the_tablet_is_absent() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.connect();

    app.assert_silent(Duration::from_millis(2500));

    assert_eq!(rig.reverse_calls(), Vec::<String>::new());
}

#[test]
fn reverses_the_tablet_port_to_the_host_port_when_the_tablet_appears() {
    let rig = Rig::new();
    let host = rig.start();
    rig.tablet_present();

    let calls = rig.wait_reverse_calls(1);

    assert_eq!(
        calls,
        vec![format!(
            "-s {SERIAL} reverse tcp:{TABLET_PORT} tcp:{}",
            host.port
        )]
    );
}

#[test]
fn goes_silent_when_the_tablet_leaves_and_reopens_the_tunnel_when_it_returns() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.connect();
    rig.tablet_present();
    app.next_snapshot();
    rig.wait_reverse_calls(1);

    rig.tablet_absent();
    app.drain(Duration::from_millis(300));
    app.assert_silent(Duration::from_millis(2500));

    rig.tablet_present();
    app.next_snapshot();
    let calls = rig.wait_reverse_calls(2);
    assert_eq!(calls.len(), 2, "one tunnel per arrival: {calls:?}");
    assert_eq!(calls[0], calls[1]);
}

#[test]
fn treats_a_tablet_that_is_listed_but_not_ready_as_absent() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.connect();

    rig.set_devices(&[(SERIAL, "unauthorized")]);
    app.assert_silent(Duration::from_millis(2500));
    rig.set_devices(&[(SERIAL, "offline")]);
    app.assert_silent(Duration::from_millis(1500));

    assert_eq!(rig.reverse_calls(), Vec::<String>::new());
}

#[test]
fn ignores_every_other_device_and_never_sends_it_a_command() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.connect();

    rig.set_devices(&[(LAB_PHONE, "device")]);
    app.assert_silent(Duration::from_millis(2500));
    rig.set_devices(&[(LAB_PHONE, "device"), (SERIAL, "device")]);
    app.next_snapshot();
    rig.set_devices(&[(LAB_PHONE, "device")]);
    app.drain(Duration::from_millis(300));
    app.assert_silent(Duration::from_millis(1500));

    let calls = rig.adb_calls();
    assert!(
        calls.iter().all(|c| !c.contains(LAB_PHONE)),
        "the Host addressed the lab's phone: {calls:?}"
    );
}

#[test]
fn reports_cpu_load_from_the_change_between_two_proc_stat_samples() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.connect();
    rig.tablet_present();
    app.next_snapshot();

    rig.write_proc("stat", STAT_B);

    let loads: Vec<f64> = (0..3)
        .filter_map(|_| app.next_snapshot()["system"]["cpu"]["load_percent"].as_f64())
        .collect();
    assert!(
        loads.contains(&75.0),
        "expected a 75 % load among {loads:?}"
    );
}

#[test]
fn leaves_out_a_reading_it_cannot_read_and_keeps_sending() {
    let rig = Rig::new();
    std::fs::remove_file(rig.root().join("proc/meminfo")).unwrap();
    let host = rig.start();
    let mut app = host.connect();
    rig.tablet_present();

    let snapshot = app.next_snapshot();

    assert!(
        snapshot["system"].get("ram").is_none(),
        "ram should be absent: {snapshot}"
    );
    assert!(snapshot["system"].get("cpu").is_some());
}

#[test]
fn reopens_the_tunnel_after_the_adb_server_restarts() {
    let rig = Rig::new();
    let mut host = rig.start();
    rig.tablet_present();
    rig.wait_reverse_calls(1);

    std::fs::write(rig.adb_dir().join("stop-tracking"), "").unwrap();
    host.wait_log("track-devices ended");
    std::fs::remove_file(rig.adb_dir().join("stop-tracking")).unwrap();

    let calls = rig.wait_reverse_calls(2);
    assert_eq!(calls[0], calls[1]);
}

#[test]
fn retries_the_tunnel_until_adb_reverse_succeeds() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.connect();
    std::fs::write(rig.adb_dir().join("reverse-fails"), "").unwrap();
    rig.tablet_present();
    rig.wait_reverse_calls(2);

    std::fs::remove_file(rig.adb_dir().join("reverse-fails")).unwrap();
    let settled = rig.wait_reverse_calls(3).len();
    app.next_snapshot();
    std::thread::sleep(Duration::from_millis(2500));

    assert_eq!(
        rig.reverse_calls().len(),
        settled,
        "the Host kept reversing after it worked"
    );
}

#[test]
fn exits_with_a_message_when_the_config_has_no_serial() {
    let rig = Rig::new();
    rig.write_config("port = 0\n");

    let output = rig.command().output().unwrap();

    assert!(!output.status.success());
    let stderr = String::from_utf8_lossy(&output.stderr);
    assert!(
        stderr.contains("serial"),
        "stderr should name the missing key: {stderr}"
    );
}

#[test]
fn reads_its_config_from_the_xdg_config_dir_by_default() {
    let rig = Rig::new();
    let xdg = rig.dir.path().join("xdg");
    std::fs::create_dir_all(xdg.join("cockpit")).unwrap();
    std::fs::copy(rig.config(), xdg.join("cockpit/host.toml")).unwrap();
    let mut cmd = rig.bare_command();
    cmd.env("XDG_CONFIG_HOME", &xdg);

    let host = rig.spawn(cmd);
    let mut app = host.connect();
    rig.tablet_present();

    app.next_snapshot();
}

#[test]
fn falls_back_to_the_home_config_dir_without_xdg_config_home() {
    let rig = Rig::new();
    let dir = rig.dir.path().join(".config/cockpit");
    std::fs::create_dir_all(&dir).unwrap();
    std::fs::copy(rig.config(), dir.join("host.toml")).unwrap();

    let host = rig.spawn(rig.bare_command());
    let mut app = host.connect();
    rig.tablet_present();

    app.next_snapshot();
}
