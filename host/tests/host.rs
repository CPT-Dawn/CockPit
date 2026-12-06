mod support;

use std::time::Duration;

use serde_json::Value;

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
fn reports_each_cores_load_from_two_proc_stat_samples() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.connect();
    rig.tablet_present();
    let first = app.next_snapshot();
    assert!(
        first["system"]["cpu"].get("core_load_percent").is_none(),
        "one sample has no per-core load yet: {first}"
    );

    rig.write_proc("stat", STAT_B);

    let cores: Vec<Value> = (0..3)
        .map(|_| app.next_snapshot()["system"]["cpu"]["core_load_percent"].clone())
        .collect();
    assert!(
        cores.contains(&serde_json::json!([100.0, 50.0])),
        "expected cores at 100 % and 50 % among {cores:?}"
    );
}

#[test]
fn reports_uptime_in_whole_seconds() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.connect();
    rig.tablet_present();

    let snapshot = app.next_snapshot();

    assert_eq!(snapshot["system"]["uptime_seconds"], 31582, "{snapshot}");
}

#[test]
fn reports_network_rates_of_the_physical_links_across_two_samples() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.connect();
    rig.tablet_present();
    let first = app.next_snapshot();
    assert!(
        first["system"]["network"]
            .get("receive_bytes_per_second")
            .is_none(),
        "one sample has no rate yet: {first}"
    );

    rig.advance(&[("net/dev", NET_DEV_B)]);

    let networks: Vec<Value> = (0..3)
        .map(|_| app.next_snapshot()["system"]["network"].clone())
        .collect();
    let expected = serde_json::json!({
        "receive_bytes_per_second": 2_000_000.0,
        "transmit_bytes_per_second": 300_000.0,
    });
    assert!(
        networks.contains(&expected),
        "expected {expected} among {networks:?}"
    );
}

#[test]
fn reports_each_disk_filesystem_once_with_its_usage() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.connect();
    rig.tablet_present();

    let snapshot = app.next_snapshot();

    let disks = snapshot["system"]["disks"]
        .as_array()
        .expect("a disks list");
    let mounts: Vec<&str> = disks
        .iter()
        .map(|d| d["mount_point"].as_str().unwrap())
        .collect();
    assert_eq!(mounts, ["/", "/boot", "/mnt/My Disk"], "{snapshot}");
    // The fake mount points are folders of the test's own filesystem, so their size is its size.
    let (total, _, _) = statvfs(&rig.root());
    for disk in disks {
        assert_eq!(disk["total_bytes"], total, "{disk}");
        let used = disk["used_bytes"].as_u64().unwrap();
        let available = disk["available_bytes"].as_u64().unwrap();
        assert!(used > 0 && used + available <= total, "{disk}");
    }
}

#[test]
fn reports_each_disks_io_rate_across_two_samples() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.connect();
    rig.tablet_present();
    let first = app.next_snapshot();
    assert!(
        first["system"]["disks"][0]
            .get("read_bytes_per_second")
            .is_none(),
        "one sample has no rate yet: {first}"
    );

    rig.advance(&[("diskstats", DISKSTATS_B)]);

    let rates = |snapshot: &Value| -> Vec<(Value, Value)> {
        snapshot["system"]["disks"]
            .as_array()
            .unwrap()
            .iter()
            .map(|d| {
                (
                    d["read_bytes_per_second"].clone(),
                    d["write_bytes_per_second"].clone(),
                )
            })
            .collect()
    };
    let seen: Vec<Vec<(Value, Value)>> = (0..3).map(|_| rates(&app.next_snapshot())).collect();
    let expected: Vec<(Value, Value)> = [(1_024_000.0, 2_048_000.0), (0.0, 0.0), (0.0, 256_000.0)]
        .into_iter()
        .map(|(r, w)| (r.into(), w.into()))
        .collect();
    assert!(
        seen.contains(&expected),
        "expected {expected:?} among {seen:?}"
    );
}

#[test]
fn reports_the_cpu_package_temperature_from_hwmon_each_second() {
    let rig = Rig::new();
    // Other chips come first and the CPU's sits at hwmon10, after hwmon2 in number order.
    rig.write_hwmon("hwmon0", "name", "acpitz\n");
    rig.write_hwmon("hwmon0", "temp1_input", "50000\n");
    rig.write_hwmon("hwmon2", "name", "nvme\n");
    rig.write_hwmon("hwmon2", "temp1_label", "Composite\n");
    rig.write_hwmon("hwmon2", "temp1_input", "40000\n");
    rig.write_hwmon("hwmon10", "name", "coretemp\n");
    rig.write_hwmon("hwmon10", "temp2_label", "Core 0\n");
    rig.write_hwmon("hwmon10", "temp2_input", "70000\n");
    rig.write_hwmon("hwmon10", "temp1_label", "Package id 0\n");
    rig.write_hwmon("hwmon10", "temp1_input", "88000\n");
    let host = rig.start();
    let mut app = host.connect();
    rig.tablet_present();

    assert_eq!(
        app.next_snapshot()["system"]["cpu"]["temperature_celsius"],
        88.0
    );
    rig.write_hwmon("hwmon10", "temp1_input", "91500\n");

    let temperatures: Vec<Value> = (0..3)
        .map(|_| app.next_snapshot()["system"]["cpu"]["temperature_celsius"].clone())
        .collect();
    assert!(
        temperatures.contains(&91.5.into()),
        "expected 91.5 among {temperatures:?}"
    );
}

#[test]
fn takes_an_amd_cpus_first_temperature_when_none_is_labelled() {
    let rig = Rig::new();
    rig.write_hwmon("hwmon1", "name", "k10temp\n");
    rig.write_hwmon("hwmon1", "temp3_input", "61000\n");
    rig.write_hwmon("hwmon1", "temp1_input", "55250\n");
    let host = rig.start();
    let mut app = host.connect();
    rig.tablet_present();

    let snapshot = app.next_snapshot();

    assert_eq!(snapshot["system"]["cpu"]["temperature_celsius"], 55.25);
}

#[test]
fn leaves_out_the_cpu_temperature_without_a_cpu_sensor() {
    let rig = Rig::new();
    rig.write_hwmon("hwmon0", "name", "acpitz\n");
    rig.write_hwmon("hwmon0", "temp1_input", "50000\n");
    let host = rig.start();
    let mut app = host.connect();
    rig.tablet_present();

    let snapshot = app.next_snapshot();

    assert!(
        snapshot["system"]["cpu"]
            .get("temperature_celsius")
            .is_none(),
        "{snapshot}"
    );
}

#[test]
fn reports_gpu_load_vram_and_temperature_from_the_gpu_reader() {
    let rig = Rig::new();
    rig.use_fake_gpu();
    rig.write_gpu(r#"{"load_percent": 37, "vram_used_bytes": 2147483648, "vram_total_bytes": 8589934592, "temperature_celsius": 64}"#);
    let host = rig.start();
    let mut app = host.connect();
    rig.tablet_present();

    assert_eq!(
        app.next_snapshot()["system"]["gpu"],
        serde_json::json!({
            "load_percent": 37.0,
            "vram_used_bytes": 2_147_483_648u64,
            "vram_total_bytes": 8_589_934_592u64,
            "temperature_celsius": 64.0,
        })
    );
    rig.write_gpu(r#"{"load_percent": 99, "vram_used_bytes": 8000000000, "vram_total_bytes": 8589934592, "temperature_celsius": 83}"#);

    let loads: Vec<Value> = (0..3)
        .map(|_| app.next_snapshot()["system"]["gpu"]["load_percent"].clone())
        .collect();
    assert!(loads.contains(&99.0.into()), "expected 99 among {loads:?}");
}

#[test]
fn leaves_out_the_gpu_and_keeps_sending_without_an_nvidia_gpu() {
    let rig = Rig::new();
    let mut host = rig.start();
    let mut app = host.connect();
    rig.tablet_present();

    for _ in 0..3 {
        let snapshot = app.next_snapshot();
        assert!(snapshot["system"].get("gpu").is_none(), "{snapshot}");
        assert!(snapshot["system"].get("ram").is_some(), "{snapshot}");
    }
    let notes: Vec<String> = host
        .logged()
        .iter()
        .filter(|l| l.contains("GPU"))
        .cloned()
        .collect();
    assert_eq!(notes.len(), 1, "one note about the missing GPU: {notes:?}");
    assert!(host.child.try_wait().unwrap().is_none(), "the Host exited");
}

#[test]
fn runs_no_helper_program_to_measure() {
    let rig = Rig::new();
    let ran = rig.dir.path().join("helpers-ran");
    for helper in ["nvidia-smi", "sensors", "df", "ip", "uptime"] {
        let path = rig.bin().join(helper);
        std::fs::write(
            &path,
            format!("#!/bin/sh\necho {helper} >> '{}'\n", ran.display()),
        )
        .unwrap();
        let mut permissions = std::fs::metadata(&path).unwrap().permissions();
        std::os::unix::fs::PermissionsExt::set_mode(&mut permissions, 0o755);
        std::fs::set_permissions(&path, permissions).unwrap();
    }
    let host = rig.start();
    let mut app = host.connect();
    rig.tablet_present();

    for _ in 0..3 {
        app.next_snapshot();
    }

    assert!(
        !ran.exists(),
        "the Host ran {}",
        std::fs::read_to_string(&ran).unwrap_or_default()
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

#[test]
fn never_names_the_tablet_in_its_log() {
    let rig = Rig::new();
    let mut host = rig.start();
    std::fs::write(rig.adb_dir().join("reverse-fails"), "").unwrap();
    rig.tablet_present();
    rig.wait_reverse_calls(2);
    rig.tablet_absent();
    host.wait_log("tablet gone");

    let logged = host.logged().to_vec();

    assert!(
        logged.iter().any(|l| l.contains("adb reverse")),
        "the failure was not logged: {logged:?}"
    );
    assert!(
        logged.iter().all(|l| !l.contains(SERIAL)),
        "the log names the tablet: {logged:?}"
    );
}

#[test]
fn a_config_error_does_not_echo_the_serial() {
    let rig = Rig::new();
    rig.write_config(&format!("serial = \"{SERIAL}\" port = 1\n"));

    let output = rig.command().output().unwrap();

    assert!(!output.status.success());
    let stderr = String::from_utf8_lossy(&output.stderr);
    assert!(
        stderr.contains("host.toml"),
        "stderr should name the file: {stderr}"
    );
    assert!(
        !stderr.contains(SERIAL),
        "stderr names the tablet: {stderr}"
    );
}

#[test]
fn its_device_tracker_ends_with_it() {
    let rig = Rig::new();
    let mut host = rig.start();
    let tracker = rig.tracker_pid();

    host.child.kill().unwrap();
    host.child.wait().unwrap();

    let gone = (0..60).any(|_| {
        std::thread::sleep(Duration::from_millis(50));
        !std::path::Path::new(&format!("/proc/{tracker}")).exists()
    });
    assert!(gone, "adb track-devices (pid {tracker}) outlived the Host");
}

#[test]
fn sends_nothing_when_the_tablet_leaves_during_a_tunnel_retry() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.connect();
    std::fs::write(rig.adb_dir().join("reverse-fails"), "").unwrap();
    std::fs::write(rig.adb_dir().join("reverse-delay"), "1.5").unwrap();
    rig.tablet_present();
    rig.wait_reverse_calls(2);

    rig.tablet_absent();

    app.assert_silent(Duration::from_secs(3));
}

#[test]
fn measures_nothing_when_the_tablet_leaves_while_the_tunnel_opens() {
    let rig = Rig::new();
    let mut host = rig.start();
    let mut app = host.connect();
    std::fs::write(rig.adb_dir().join("reverse-delay"), "1.5").unwrap();
    rig.tablet_present();
    rig.wait_reverse_calls(1);

    std::fs::remove_file(rig.root().join("proc/stat")).unwrap();
    std::fs::remove_file(rig.root().join("proc/meminfo")).unwrap();
    rig.tablet_absent();

    app.assert_silent(Duration::from_secs(3));
    let logged = host.logged().to_vec();
    assert!(
        logged.iter().all(|l| !l.contains("cannot read")),
        "the Host measured while the tablet was gone: {logged:?}"
    );
}
