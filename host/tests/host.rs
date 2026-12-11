mod support;

use std::time::Duration;

use serde_json::Value;

use support::*;

#[test]
fn sends_valid_snapshots_with_ram_and_time_once_the_tablet_is_listed() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.app();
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
fn sends_the_pcs_utc_offset_for_the_clock() {
    let rig = Rig::new();
    let mut command = rig.command();
    // POSIX TZ: the offset is written west of UTC, so -5:30 is India's +05:30.
    command.env("TZ", "IST-5:30");
    let host = rig.spawn(command);
    let mut app = host.app();
    rig.tablet_present();

    assert_eq!(app.next_snapshot()["utc_offset_seconds"], 19_800);
}

#[test]
fn sends_no_utc_offset_beyond_18_hours() {
    let rig = Rig::new();
    let mut command = rig.command();
    // 19 hours east of UTC: POSIX allows it, the contract does not.
    command.env("TZ", "XXX-19");
    let host = rig.spawn(command);
    let mut app = host.app();
    rig.tablet_present();

    let snapshot = app.next_snapshot();
    assert!(snapshot.get("utc_offset_seconds").is_none(), "{snapshot}");
}

#[test]
fn sends_nothing_and_dials_nothing_while_the_tablet_is_absent() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.app();

    app.assert_silent(Duration::from_millis(2500));

    assert_eq!(rig.adb_requests(), Vec::<String>::new());
}

#[test]
fn dials_the_apps_port_on_the_tablet_through_the_adb_server() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();

    app.next_snapshot();

    assert_eq!(
        rig.adb_requests(),
        vec![
            // First a look for a leftover adb reverse that would hold the app's port.
            format!("host:transport:{SERIAL}"),
            format!("reverse:killforward:tcp:{TABLET_PORT}"),
            format!("host:transport:{SERIAL}"),
            format!("tcp:{TABLET_PORT}")
        ]
    );
}

#[test]
fn clears_a_leftover_adb_reverse_of_the_apps_port_and_says_so_once() {
    let rig = Rig::new();
    rig.set_reverses(&[&format!("tcp:{TABLET_PORT}"), "tcp:5000"]);
    let mut host = rig.start();
    let mut app = host.app();
    rig.tablet_present();

    app.next_snapshot();
    app.next_snapshot();

    assert_eq!(rig.reverses(), vec!["tcp:5000".to_string()]);
    let said: Vec<_> = host
        .logged()
        .iter()
        .filter(|l| l.contains("adb reverse"))
        .cloned()
        .collect();
    assert_eq!(said.len(), 1, "{said:?}");
    assert!(
        !host.logged().iter().any(|l| l.contains("link ended")),
        "the link flapped: {:?}",
        host.logged()
    );
}

#[test]
fn keeps_its_dial_pace_however_long_the_look_for_a_reverse_takes() {
    let rig = Rig::new();
    std::fs::write(rig.adb_dir().join("reverse-delay"), "0.8").unwrap();
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    rig.wait_dials(1);

    app.hang_up();
    rig.wait_dials(2);

    let times = rig.dial_times();
    assert!(
        times[1] - times[0] >= Duration::from_millis(900),
        "the Host dialled the app again {:?} after its last dial",
        times[1] - times[0]
    );
}

#[test]
fn listens_on_no_port() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    app.next_snapshot();

    let held = sockets_of(host.child.id());
    let listening: Vec<&String> = held.iter().filter(|s| listening().contains(s)).collect();

    assert!(
        !held.is_empty(),
        "the Host holds no socket, not even its link"
    );
    assert!(
        listening.is_empty(),
        "the Host listens on sockets {listening:?}"
    );
}

/// The inodes of the sockets the process `pid` holds open.
fn sockets_of(pid: u32) -> Vec<String> {
    std::fs::read_dir(format!("/proc/{pid}/fd"))
        .unwrap()
        .filter_map(|fd| std::fs::read_link(fd.ok()?.path()).ok())
        .filter_map(|target| {
            let target = target.to_str()?;
            Some(
                target
                    .strip_prefix("socket:[")?
                    .strip_suffix(']')?
                    .to_string(),
            )
        })
        .collect()
}

/// The inodes of every listening socket in this network namespace: TCP over IPv4 and IPv6 in
/// state 0A (LISTEN), and Unix sockets flagged as accepting connections (__SO_ACCEPTCON).
fn listening() -> Vec<String> {
    let table = |name: &str| std::fs::read_to_string(format!("/proc/net/{name}")).unwrap();
    let mut inodes = Vec::new();
    for name in ["tcp", "tcp6"] {
        for line in table(name).lines().skip(1) {
            let fields: Vec<&str> = line.split_whitespace().collect();
            if fields[3] == "0A" {
                inodes.push(fields[9].to_string());
            }
        }
    }
    for line in table("unix").lines().skip(1) {
        let fields: Vec<&str> = line.split_whitespace().collect();
        if u32::from_str_radix(fields[3], 16).unwrap() & 0x0001_0000 != 0 {
            inodes.push(fields[6].to_string());
        }
    }
    inodes
}

#[test]
fn goes_silent_when_the_tablet_leaves_and_dials_again_when_it_returns() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    app.next_snapshot();

    rig.tablet_absent();
    app.assert_ends(Duration::from_secs(5));
    app.assert_silent(Duration::from_millis(2500));

    rig.tablet_present();
    app.next_snapshot();
    let dials = rig.dials();
    assert_eq!(dials.len(), 2, "one dial per arrival: {dials:?}");
}

#[test]
fn treats_a_tablet_that_is_listed_but_not_ready_as_absent() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.app();

    rig.set_devices(&[(SERIAL, "unauthorized")]);
    app.assert_silent(Duration::from_millis(2500));
    rig.set_devices(&[(SERIAL, "offline")]);
    app.assert_silent(Duration::from_millis(1500));

    assert_eq!(rig.adb_requests(), Vec::<String>::new());
}

#[test]
fn ignores_every_other_device_and_never_sends_it_a_command() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.app();

    rig.set_devices(&[(LAB_PHONE, "device")]);
    app.assert_silent(Duration::from_millis(2500));
    rig.set_devices(&[(LAB_PHONE, "device"), (SERIAL, "device")]);
    app.next_snapshot();
    rig.set_devices(&[(LAB_PHONE, "device")]);
    app.drain(Duration::from_millis(300));
    app.assert_silent(Duration::from_millis(1500));

    let calls = [rig.adb_calls(), rig.adb_requests()].concat();
    assert!(
        calls.iter().all(|c| !c.contains(LAB_PHONE)),
        "the Host addressed the lab's phone: {calls:?}"
    );
}

#[test]
fn reports_cpu_load_from_the_change_between_two_proc_stat_samples() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.app();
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
    let mut app = host.app();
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
fn a_reading_too_soon_for_proc_stat_to_move_repeats_the_last_loads() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    app.next_snapshot();

    rig.write_proc("stat", STAT_B);
    let mut snapshot = app.next_snapshot();
    for _ in 0..2 {
        if snapshot["system"]["cpu"]["load_percent"].as_f64() == Some(75.0) {
            break;
        }
        snapshot = app.next_snapshot();
    }
    assert_eq!(
        snapshot["system"]["cpu"]["load_percent"], 75.0,
        "{snapshot}"
    );

    // /proc/stat stays as it was, as it does over the few ms between a beat and the news of a
    // track paused: the loads stay what they were, never absent.
    let next = app.next_snapshot();
    assert_eq!(next["system"]["cpu"]["load_percent"], 75.0, "{next}");
    assert_eq!(
        next["system"]["cpu"]["core_load_percent"],
        serde_json::json!([100.0, 50.0]),
        "{next}"
    );
}

#[test]
fn reports_uptime_in_whole_seconds() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();

    let snapshot = app.next_snapshot();

    assert_eq!(snapshot["system"]["uptime_seconds"], 31582, "{snapshot}");
}

#[test]
fn reports_network_rates_of_the_physical_links_across_two_samples() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.app();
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
    let mut app = host.app();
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
    let mut app = host.app();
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
    let mut app = host.app();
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
    let mut app = host.app();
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
    let mut app = host.app();
    rig.tablet_present();

    let snapshot = app.next_snapshot();

    assert!(
        snapshot["system"]["cpu"]
            .get("temperature_celsius")
            .is_none(),
        "{snapshot}"
    );
}

/// How long a change on the PC may take to reach a Snapshot: a few beats of the default cadence.
const SOON: Duration = Duration::from_secs(10);

fn backlight(snapshot: &Value) -> Value {
    snapshot["system"]["backlight_fraction"].clone()
}

#[test]
fn follows_the_pcs_backlight_as_a_fraction_of_its_maximum() {
    let rig = Rig::new();
    rig.write_backlight("nvidia_0", "type", "raw\n");
    rig.write_backlight("nvidia_0", "max_brightness", "100\n");
    rig.write_backlight("nvidia_0", "brightness", "37\n");
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();

    assert_eq!(backlight(&app.next_snapshot()), 0.37);
    rig.write_backlight("nvidia_0", "brightness", "0\n");
    app.snapshot_where(SOON, |s| backlight(s) == 0.0);
    rig.write_backlight("nvidia_0", "brightness", "100\n");
    app.snapshot_where(SOON, |s| backlight(s) == 1.0);
}

#[test]
fn sends_no_backlight_from_a_pc_without_one() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();

    let snapshot = app.next_snapshot();

    assert!(
        snapshot["system"].get("backlight_fraction").is_none(),
        "{snapshot}"
    );
}

#[test]
fn takes_the_firmware_backlight_over_a_platform_or_raw_one() {
    let rig = Rig::new();
    for (device, kind, level) in [
        ("acpi_video0", "platform", "10"),
        ("intel_backlight", "firmware", "40"),
        ("nvidia_0", "raw", "90"),
    ] {
        rig.write_backlight(device, "type", &format!("{kind}\n"));
        rig.write_backlight(device, "max_brightness", "100\n");
        rig.write_backlight(device, "brightness", &format!("{level}\n"));
    }
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();

    assert_eq!(backlight(&app.next_snapshot()), 0.4);
}

#[test]
fn leaves_out_a_backlight_it_cannot_read_says_so_once_and_keeps_sending() {
    let rig = Rig::new();
    rig.write_backlight("nvidia_0", "type", "raw\n");
    rig.write_backlight("nvidia_0", "max_brightness", "0\n");
    rig.write_backlight("nvidia_0", "brightness", "0\n");
    let mut host = rig.start();
    let mut app = host.app();
    rig.tablet_present();

    for _ in 0..2 {
        let snapshot = app.next_snapshot();
        assert!(
            snapshot["system"].get("backlight_fraction").is_none(),
            "{snapshot}"
        );
        assert!(snapshot["system"].get("ram").is_some(), "{snapshot}");
    }
    let said = host
        .logged()
        .iter()
        .filter(|line| line.contains("/sys/class/backlight/nvidia_0"))
        .count();
    assert_eq!(said, 1, "{:?}", host.logged());

    rig.write_backlight("nvidia_0", "max_brightness", "255\n");
    rig.write_backlight("nvidia_0", "brightness", "51\n");
    app.snapshot_where(SOON, |s| backlight(s) == 0.2);
}

#[test]
fn reads_a_backlight_beyond_its_maximum_as_full() {
    let rig = Rig::new();
    rig.write_backlight("nvidia_0", "max_brightness", "100\n");
    rig.write_backlight("nvidia_0", "brightness", "120\n");
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();

    assert_eq!(backlight(&app.next_snapshot()), 1.0);
}

#[test]
fn reports_gpu_load_vram_and_temperature_from_the_gpu_reader() {
    let rig = Rig::new();
    rig.use_fake_gpu();
    rig.write_gpu(r#"{"load_percent": 37, "vram_used_bytes": 2147483648, "vram_total_bytes": 8589934592, "temperature_celsius": 64}"#);
    let host = rig.start();
    let mut app = host.app();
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
    let mut app = host.app();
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
    let mut app = host.app();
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
fn keeps_every_disk_when_a_mount_point_is_not_utf8() {
    use std::os::unix::ffi::OsStrExt;
    let rig = Rig::new();
    let odd = b"mnt/caf\xff";
    std::fs::create_dir_all(rig.root().join(std::ffi::OsStr::from_bytes(odd))).unwrap();
    let mut mounts = MOUNTS.as_bytes().to_vec();
    mounts.extend_from_slice(b"/dev/sdb1 /mnt/caf\xff ext4 rw,relatime 0 0\n");
    rig.write_proc_bytes("mounts", &mounts);
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();

    let snapshot = app.next_snapshot();

    let mounts: Vec<&str> = snapshot["system"]["disks"]
        .as_array()
        .unwrap_or_else(|| panic!("no disks: {snapshot}"))
        .iter()
        .map(|d| d["mount_point"].as_str().unwrap())
        .collect();
    assert_eq!(mounts, ["/", "/boot", "/mnt/My Disk", "/mnt/caf\u{fffd}"]);
    assert!(
        snapshot["system"]["disks"][3]["total_bytes"]
            .as_u64()
            .unwrap()
            > 0
    );
}

#[test]
fn counts_a_device_mounted_under_two_names_once() {
    let rig = Rig::new();
    let dev = rig.root().join("dev");
    std::fs::create_dir_all(dev.join("mapper")).unwrap();
    std::fs::create_dir_all(dev.join("disk/by-uuid")).unwrap();
    std::fs::write(dev.join("dm-0"), "").unwrap();
    std::os::unix::fs::symlink("../dm-0", dev.join("mapper/home")).unwrap();
    std::os::unix::fs::symlink("../../dm-0", dev.join("disk/by-uuid/0f1e")).unwrap();
    std::fs::create_dir_all(dev.join("disk/by-label")).unwrap();
    std::os::unix::fs::symlink("../../dm-0", dev.join("disk/by-label/Work Disk")).unwrap();
    for dir in ["a", "b", "c", "d"] {
        std::fs::create_dir_all(rig.root().join(dir)).unwrap();
    }
    rig.write_proc(
        "mounts",
        "/dev/mapper/home /a ext4 rw 0 0\n/dev/dm-0 /b ext4 rw 0 0\n/dev/disk/by-uuid/0f1e /c ext4 rw 0 0\n/dev/disk/by-label/Work\\040Disk /d ext4 rw 0 0\n",
    );
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();

    let snapshot = app.next_snapshot();

    let disks = snapshot["system"]["disks"].as_array().unwrap();
    assert_eq!(disks.len(), 1, "{snapshot}");
    assert_eq!(disks[0]["mount_point"], "/a");
}

#[test]
fn gives_no_rate_rather_than_a_wrong_one_when_counters_reset() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    app.next_snapshot();

    // enp1s0 and nvme0n1p2 start again from zero; wlan0 and sda1 move on as usual.
    let net_reset = NET_DEV_B.replace(
        "enp1s0: 4000000    3000    0    0    0     0          0         0   600000",
        "enp1s0:    1000       3    0    0    0     0          0         0      600",
    );
    let disks_reset = DISKSTATS_B.replace(
        "nvme0n1p2 1090 0 103000 59 2400 0 208000",
        "nvme0n1p2 9 0 30 1 20 0 80",
    );
    rig.advance(&[("net/dev", &net_reset), ("diskstats", &disks_reset)]);

    for _ in 0..3 {
        let snapshot = app.next_snapshot();
        let network = &snapshot["system"]["network"];
        assert!(
            network.get("receive_bytes_per_second").is_none()
                && network.get("transmit_bytes_per_second").is_none(),
            "a reset link must not give a partial or zero rate: {network}"
        );
        let root = &snapshot["system"]["disks"][0];
        assert!(
            root.get("read_bytes_per_second").is_none(),
            "a reset device must not show a zero rate: {root}"
        );
    }
}

#[test]
fn gives_no_rate_while_a_link_comes_or_goes() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    app.next_snapshot();

    let with_new_link = format!(
        "{NET_DEV_B}  eth1: 5000000000   9    0    0    0     0          0         0 5000000000    9    0    0    0     0       0          0\n"
    );
    rig.advance(&[("net/dev", &with_new_link)]);

    for _ in 0..3 {
        let network = app.next_snapshot()["system"]["network"].clone();
        assert!(
            network.get("receive_bytes_per_second").is_none(),
            "a sum over some of the links is not the rate: {network}"
        );
    }
}

#[test]
fn finds_the_cpu_sensor_once_it_appears_or_moves() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    assert!(
        app.next_snapshot()["system"]["cpu"]
            .get("temperature_celsius")
            .is_none()
    );

    rig.write_hwmon("hwmon3", "name", "coretemp\n");
    rig.write_hwmon("hwmon3", "temp1_input", "66000\n");
    let seen: Vec<Value> = (0..3)
        .map(|_| app.next_snapshot()["system"]["cpu"]["temperature_celsius"].clone())
        .collect();
    assert!(seen.contains(&66.0.into()), "expected 66 among {seen:?}");

    // The driver reloads and comes back under another number.
    std::fs::remove_dir_all(rig.root().join("sys/class/hwmon/hwmon3")).unwrap();
    rig.write_hwmon("hwmon7", "name", "coretemp\n");
    rig.write_hwmon("hwmon7", "temp1_input", "77000\n");
    let seen: Vec<Value> = (0..3)
        .map(|_| app.next_snapshot()["system"]["cpu"]["temperature_celsius"].clone())
        .collect();
    assert!(seen.contains(&77.0.into()), "expected 77 among {seen:?}");
}

#[test]
fn leaves_out_a_reading_it_cannot_read_and_keeps_sending() {
    let rig = Rig::new();
    std::fs::remove_file(rig.root().join("proc/meminfo")).unwrap();
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();

    let snapshot = app.next_snapshot();

    assert!(
        snapshot["system"].get("ram").is_none(),
        "ram should be absent: {snapshot}"
    );
    assert!(snapshot["system"].get("cpu").is_some());
}

#[test]
fn dials_again_after_the_adb_server_restarts() {
    let rig = Rig::new();
    let mut host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    app.next_snapshot();

    rig.set_flag("stop-tracking", true);
    host.wait_log("track-devices ended");
    rig.set_flag("stop-tracking", false);

    app.snapshot_where(Duration::from_secs(10), |_| rig.dials().len() == 2);
}

#[test]
fn keeps_dialling_until_the_app_listens_then_stops() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.app();
    rig.set_app_listening(false);
    rig.tablet_present();
    let first = rig.wait_dials(2);

    rig.set_app_listening(true);
    app.next_snapshot();
    let settled = rig.dials().len();
    std::thread::sleep(Duration::from_millis(2500));

    assert_eq!(first[0], format!("tcp:{TABLET_PORT}"));
    assert_eq!(
        rig.dials().len(),
        settled,
        "the Host kept dialling once it had a link"
    );
}

#[test]
fn dials_again_soon_after_the_app_drops_the_link() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    app.next_snapshot();

    app.hang_up();

    app.next_line(Duration::from_millis(1500))
        .expect("no Snapshot on a new link soon after the app dropped the last");
    assert_eq!(rig.dials().len(), 2);
}

#[test]
fn exits_with_a_message_when_the_config_has_no_serial() {
    let rig = Rig::new();
    rig.write_config("idle_minutes = 5\n");

    let output = rig.command().output().unwrap();

    assert!(!output.status.success());
    let stderr = String::from_utf8_lossy(&output.stderr);
    assert!(
        stderr.contains("serial"),
        "stderr should name the missing key: {stderr}"
    );
}

#[test]
fn still_starts_on_an_older_config_with_a_port_and_says_it_is_unused() {
    let rig = Rig::new();
    rig.write_config(&format!("{}port = 47800\n", rig.base_config()));

    let mut host = rig.start();
    let mut app = host.app();
    rig.tablet_present();

    app.next_snapshot();
    let logged = host.logged().to_vec();
    assert!(
        logged.iter().any(|l| l.contains("port is no longer used")),
        "the Host did not say the port is unused: {logged:?}"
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
    let mut app = host.app();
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
    let mut app = host.app();
    rig.tablet_present();

    app.next_snapshot();
}

#[test]
fn never_names_the_tablet_in_its_log() {
    let rig = Rig::new();
    let mut host = rig.start();
    // Like adb's, the fake server's error names the device.
    rig.set_flag("transport-fails", true);
    rig.tablet_present();
    host.wait_log("cannot reach the app");
    rig.tablet_absent();
    host.wait_log("tablet gone");

    let logged = host.logged().to_vec();

    assert!(
        logged.iter().any(|l| l.contains("not found")),
        "the failure was not logged with adb's reason: {logged:?}"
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
fn dials_no_more_once_the_tablet_leaves_during_its_retries() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.app();
    rig.set_app_listening(false);
    rig.tablet_present();
    rig.wait_dials(2);

    rig.tablet_absent();
    std::thread::sleep(Duration::from_millis(500));
    let left = rig.dials().len();
    rig.set_app_listening(true);

    app.assert_silent(Duration::from_secs(3));
    assert_eq!(rig.dials().len(), left, "the Host dialled an absent tablet");
}

#[test]
fn opens_no_link_when_the_tablet_leaves_during_a_dial() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.app();
    std::fs::write(rig.adb_dir().join("dial-delay"), "1.5").unwrap();
    rig.tablet_present();
    rig.wait_dials(1);

    rig.tablet_absent();

    app.assert_unlinked(Duration::from_secs(3));
}

#[test]
fn keeps_its_dial_pace_when_the_tablet_returns_at_once() {
    let rig = Rig::new();
    let mut host = rig.start();
    std::fs::write(rig.adb_dir().join("dial-delay"), "1.5").unwrap();
    rig.tablet_present();
    rig.wait_dials(1);

    rig.tablet_absent();
    host.wait_log("tablet gone");
    rig.tablet_present();
    rig.wait_dials(2);

    let times = rig.dial_times();
    assert!(
        times[1] - times[0] >= Duration::from_millis(900),
        "the Host dialled the app again {:?} after its last dial",
        times[1] - times[0]
    );
}

#[test]
fn dials_again_once_its_pace_allows_after_a_late_hangup() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    rig.wait_dials(1);
    let first = rig.dial_times()[0];
    // Most of the second since the dial has passed: the next may start in about 300 ms.
    std::thread::sleep(
        (first + Duration::from_millis(700)).saturating_duration_since(std::time::Instant::now()),
    );

    app.hang_up();
    let dropped = std::time::Instant::now();
    rig.wait_dials(2);
    let second = rig.dial_times()[1];

    assert!(
        second - first >= Duration::from_millis(900),
        "the Host dialled again {:?} after its last dial",
        second - first
    );
    assert!(
        second.saturating_duration_since(dropped) < Duration::from_millis(700),
        "the Host dialled again {:?} after the link dropped",
        second.saturating_duration_since(dropped)
    );
}

#[test]
fn dials_a_link_that_keeps_dropping_at_most_once_a_second() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();

    let started = std::time::Instant::now();
    while started.elapsed() < Duration::from_secs(3) {
        app.hang_up();
    }

    let dials = rig.dials().len();
    assert!(dials <= 5, "{dials} dials in about 3 s");
}

/// The gaps between the next `count` Snapshots, as the app hears them.
fn gaps(app: &mut App, count: usize) -> Vec<Duration> {
    app.next_snapshot();
    let mut last = std::time::Instant::now();
    (0..count)
        .map(|_| {
            app.next_snapshot();
            let gap = last.elapsed();
            last = std::time::Instant::now();
            gap
        })
        .collect()
}

#[test]
fn sends_a_snapshot_every_two_seconds_by_default() {
    let rig = Rig::new();
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    app.next_snapshot();

    let gaps = gaps(&mut app, 3);

    let mean = gaps.iter().sum::<Duration>() / 3;
    assert!(
        mean >= Duration::from_millis(1800) && mean <= Duration::from_millis(2600),
        "Snapshots came {gaps:?} apart"
    );
}

#[test]
fn sends_at_the_cadence_its_config_names() {
    let rig = Rig::new();
    rig.write_config(&format!("{}cadence_ms = 500\n", rig.base_config()));
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    app.next_snapshot();

    let gaps = gaps(&mut app, 4);

    let mean = gaps.iter().sum::<Duration>() / 4;
    assert!(
        mean >= Duration::from_millis(400) && mean <= Duration::from_millis(900),
        "Snapshots came {gaps:?} apart"
    );
}

#[test]
fn sends_nothing_between_beats_of_a_slow_cadence_without_news() {
    let rig = Rig::new();
    rig.use_fake_factory();
    rig.write_config(&format!("{}cadence_ms = 45000\n", rig.base_config()));
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    app.snapshot_where(Duration::from_secs(10), |s| s.get("bar_feed").is_some());
    app.catch_up();

    // The feed's second run, 30 s after its first, brings the same feed: no news.
    app.assert_silent(Duration::from_secs(35));

    assert_eq!(rig.factory_runs().len(), 2, "{:?}", rig.factory_runs());
}

#[test]
fn a_slow_measurement_brings_the_next_beat_no_closer() {
    let rig = Rig::new();
    rig.write_config(&format!(
        "{}fake_gpu = \"{}\"\ncadence_ms = 1000\n",
        rig.base_config(),
        rig.gpu_file().display()
    ));
    let slow = rig.serve_gpu_slowly();
    let host = rig.start();
    let mut app = host.app();
    rig.tablet_present();
    app.next_snapshot();
    app.next_snapshot();

    // The next beat takes 700 ms to measure; the ones after it are quick again.
    slow.store(700, std::sync::atomic::Ordering::SeqCst);
    let gaps = gaps(&mut app, 3);

    assert!(
        gaps.iter().all(|gap| *gap >= Duration::from_millis(900)),
        "Snapshots came {gaps:?} apart at a 1 s cadence"
    );
}

#[test]
fn refuses_a_cadence_under_a_tenth_of_a_second() {
    let rig = Rig::new();
    rig.write_config(&format!("{}cadence_ms = 50\n", rig.base_config()));
    let out = rig.command().output().unwrap();
    assert!(!out.status.success());
    let stderr = String::from_utf8_lossy(&out.stderr);
    assert!(stderr.contains("cadence_ms must be"), "{stderr}");
}
