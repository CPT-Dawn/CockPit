//! A rig that runs the built Host against a fake /proc tree, a fake adb on PATH and a fake adb
//! server, through which the Host dials the test's app.
#![allow(dead_code)]

use std::fs;
use std::io::{BufRead, BufReader, ErrorKind, Read, Write};
use std::net::TcpStream;
use std::path::{Path, PathBuf};
use std::process::{Child, Command, Stdio};
use std::sync::mpsc::{self, Receiver};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};

use serde_json::Value;
use tempfile::TempDir;

mod adb_server;
mod compositor;
mod logind;
use adb_server::AdbServer;
pub use compositor::*;
pub use logind::*;
pub const SERIAL: &str = "FAKE-TABLET-0001";
pub const LAB_PHONE: &str = "FAKE-LAB-PHONE-0042";
/// The port the app listens on inside the tablet; the contract fixes it.
pub const TABLET_PORT: u16 = 47800;

pub const MEMINFO: &str = "MemTotal:       32565920 kB\nMemFree:         1048576 kB\nMemAvailable:   12300000 kB\nBuffers:          204800 kB\nCached:          8000000 kB\n";
pub const STAT_A: &str = "cpu  1000 0 500 8000 500 0 0 0 0 0\ncpu0 600 0 300 3500 100 0 0 0 0 0\ncpu1 400 0 200 4500 400 0 0 0 0 0\nintr 1\nctxt 2\n";
/// 200 jiffies after STAT_A, 50 of them idle: 75 % load. cpu0 spent all its 100 busy (100 %),
/// cpu1 half of its 100 (50 %).
pub const STAT_B: &str = "cpu  1100 0 550 8020 530 0 0 0 0 0\ncpu0 680 0 320 3500 100 0 0 0 0 0\ncpu1 420 0 230 4520 430 0 0 0 0 0\nintr 1\nctxt 2\n";

/// 31582.54 s up; the second number (idle time over all cores) is never read.
pub const UPTIME_A: &str = "31582.54 590181.84\n";
/// Two seconds after UPTIME_A.
pub const UPTIME_B: &str = "31584.54 590200.00\n";

/// Two physical links (wired and Wi-Fi) and two virtual ones (loopback and docker0).
pub const NET_DEV_A: &str = concat!(
    "Inter-|   Receive                                                |  Transmit\n",
    " face |bytes    packets errs drop fifo frame compressed multicast|bytes    packets errs drop fifo colls carrier compressed\n",
    "    lo:    5000      50    0    0    0     0          0         0     5000      50    0    0    0     0       0          0\n",
    "enp1s0: 1000000    1000    0    0    0     0          0         0   200000     800    0    0    0     0       0          0\n",
    " wlan0:   50000     100    0    0    0     0          0         0    10000      90    0    0    0     0       0          0\n",
    "docker0: 7000000    7000    0    0    0     0          0         0  7000000    7000    0    0    0     0       0          0\n",
);
/// UPTIME_B's two seconds after NET_DEV_A: the physical links took in 4 MB and sent 600 kB,
/// 2 MB/s down and 300 kB/s up; the virtual ones moved far more, which must not count.
pub const NET_DEV_B: &str = concat!(
    "Inter-|   Receive                                                |  Transmit\n",
    " face |bytes    packets errs drop fifo frame compressed multicast|bytes    packets errs drop fifo colls carrier compressed\n",
    "    lo: 9000000      90    0    0    0     0          0         0  9000000      90    0    0    0     0       0          0\n",
    "enp1s0: 4000000    3000    0    0    0     0          0         0   600000    1800    0    0    0     0       0          0\n",
    " wlan0: 1050000     900    0    0    0     0          0         0   210000     190    0    0    0     0       0          0\n",
    "docker0:99000000    9000    0    0    0     0          0         0 99000000    9000    0    0    0     0       0          0\n",
);

/// Three disk filesystems (one under a name with a space, which the kernel escapes), the root
/// partition mounted a second time at /home, and pseudo filesystems that are not disks.
pub const MOUNTS: &str = "proc /proc proc rw,nosuid,nodev,noexec,relatime 0 0
/dev/nvme0n1p2 / ext4 rw,relatime 0 0
tmpfs /tmp tmpfs rw,nosuid,nodev 0 0
/dev/nvme0n1p1 /boot vfat rw,relatime 0 0
/dev/nvme0n1p2 /home ext4 rw,relatime 0 0
/dev/sda1 /mnt/My\\040Disk ext4 rw,relatime 0 0
overlay /var/lib/docker/overlay2/x/merged overlay rw 0 0
";
pub const DISKSTATS_A: &str = "   7       0 loop0 10 0 800 1 0 0 0 0 0 1 1 0 0 0 0 0 0
 259       0 nvme0n1 1000 0 100000 50 2000 0 200000 80 0 100 130 0 0 0 0 0 0
 259       1 nvme0n1p1 10 0 1000 1 0 0 0 0 0 1 1 0 0 0 0 0 0
 259       2 nvme0n1p2 990 0 99000 49 2000 0 200000 80 0 99 129 0 0 0 0 0 0
   8       0 sda 50 0 5000 5 50 0 6000 5 0 10 10 0 0 0 0 0 0
   8       1 sda1 50 0 5000 5 50 0 6000 5 0 10 10 0 0 0 0 0 0
";
/// UPTIME_B's two seconds after DISKSTATS_A: nvme0n1p2 read 4000 sectors of 512 bytes (1 MB/s)
/// and wrote 8000 (2 MB/s); sda1 wrote 1000 (256 kB/s) and read nothing; nvme0n1p1 sat still.
pub const DISKSTATS_B: &str = "   7       0 loop0 99 0 9900 1 0 0 0 0 0 1 1 0 0 0 0 0 0
 259       0 nvme0n1 1100 0 104000 60 2400 0 208000 90 0 120 150 0 0 0 0 0 0
 259       1 nvme0n1p1 10 0 1000 1 0 0 0 0 0 1 1 0 0 0 0 0 0
 259       2 nvme0n1p2 1090 0 103000 59 2400 0 208000 90 0 119 149 0 0 0 0 0 0
   8       0 sda 50 0 5000 5 60 0 7000 6 0 11 11 0 0 0 0 0 0
   8       1 sda1 50 0 5000 5 60 0 7000 6 0 11 11 0 0 0 0 0 0
";

pub struct Rig {
    pub dir: TempDir,
    adb_server: AdbServer,
}

impl Rig {
    pub fn new() -> Rig {
        let dir = tempfile::tempdir().unwrap();
        let adb_dir = dir.path().join("adb");
        fs::create_dir_all(&adb_dir).unwrap();
        let rig = Rig {
            dir,
            adb_server: AdbServer::start(&adb_dir),
        };
        fs::create_dir_all(rig.root().join("proc")).unwrap();
        fs::create_dir_all(rig.bin()).unwrap();
        rig.write_proc("stat", STAT_A);
        rig.write_proc("meminfo", MEMINFO);
        rig.write_proc("uptime", UPTIME_A);
        rig.write_proc("net/dev", NET_DEV_A);
        rig.write_proc("mounts", MOUNTS);
        rig.write_proc("diskstats", DISKSTATS_A);
        for mount_point in ["boot", "home", "mnt/My Disk"] {
            fs::create_dir_all(rig.root().join(mount_point)).unwrap();
        }
        for virtual_link in ["lo", "docker0"] {
            fs::create_dir_all(
                rig.root()
                    .join("sys/devices/virtual/net")
                    .join(virtual_link),
            )
            .unwrap();
        }
        let support = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/support");
        fs::copy(support.join("fake-adb"), rig.bin().join("adb")).unwrap();
        // Never the PC's own PipeWire: the fakes give it no default output until a test does.
        fs::create_dir_all(rig.sound_dir()).unwrap();
        fs::copy(support.join("fake-wpctl"), rig.bin().join("wpctl")).unwrap();
        fs::copy(support.join("fake-pactl"), rig.bin().join("pactl")).unwrap();
        fs::copy(support.join("fake-parec"), rig.bin().join("parec")).unwrap();
        rig.set_devices(&[]);
        rig.write_config(&rig.base_config());
        rig
    }

    pub fn root(&self) -> PathBuf {
        self.dir.path().join("root")
    }
    pub fn bin(&self) -> PathBuf {
        self.dir.path().join("bin")
    }
    pub fn adb_dir(&self) -> PathBuf {
        self.dir.path().join("adb")
    }
    pub fn config(&self) -> PathBuf {
        self.dir.path().join("host.toml")
    }
    /// Where the fake `wpctl` keeps the default output, and logs its calls.
    pub fn sound_dir(&self) -> PathBuf {
        self.dir.path().join("sound")
    }

    /// Gives the PC a default output named `name` at `volume` (as wpctl writes it, such as
    /// "0.40"), muted or not, without telling the subscriber.
    pub fn write_output(&self, name: &str, volume: &str, muted: bool) {
        let dir = self.sound_dir();
        fs::write(dir.join("name"), name).unwrap();
        fs::write(dir.join("volume"), volume).unwrap();
        if muted {
            fs::write(dir.join("muted"), "").unwrap();
        } else {
            let _ = fs::remove_file(dir.join("muted"));
        }
    }

    /// Changes the default output as a change made on the PC does: PipeWire tells its subscribers.
    pub fn change_output(&self, name: &str, volume: &str, muted: bool) {
        self.write_output(name, volume, muted);
        let mut events = fs::OpenOptions::new()
            .append(true)
            .create(true)
            .open(self.sound_dir().join("events"))
            .unwrap();
        writeln!(events, "Event 'change' on sink #59").unwrap();
    }

    /// Turns one of the fake `wpctl`'s flag files on or off: "fail" fails every set, "unreadable"
    /// every read.
    pub fn set_sound_flag(&self, name: &str, on: bool) {
        let path = self.sound_dir().join(name);
        if on {
            fs::write(path, "").unwrap();
        } else {
            let _ = fs::remove_file(path);
        }
    }

    /// Makes each new subscriber start hearing PipeWire only `seconds` after it starts.
    pub fn delay_subscribing(&self, seconds: f64) {
        fs::write(self.sound_dir().join("register-delay"), seconds.to_string()).unwrap();
    }

    /// Makes each set the fake `wpctl` is asked for take `seconds` first.
    pub fn delay_sound_sets(&self, seconds: f64) {
        fs::write(self.sound_dir().join("delay"), seconds.to_string()).unwrap();
    }

    /// Every `wpctl` call so far, as its arguments.
    pub fn wpctl_calls(&self) -> Vec<String> {
        fs::read_to_string(self.sound_dir().join("calls"))
            .unwrap_or_default()
            .lines()
            .map(String::from)
            .collect()
    }

    /// Gives the PC these sources, each its index, its name and whether it is muted, without telling
    /// the subscriber. A capture source's name is `alsa_input.…`; an output's monitor ends in
    /// `.monitor`, as PipeWire names them.
    pub fn write_sources(&self, sources: &[(u32, &str, bool)]) {
        let dir = self.sound_dir();
        let mut list = String::new();
        for (index, name, muted) in sources {
            list.push_str(&format!("{index} {name}\n"));
            let flag = dir.join(format!("source-muted-{name}"));
            if *muted {
                fs::write(flag, "").unwrap();
            } else {
                let _ = fs::remove_file(flag);
            }
        }
        fs::write(dir.join("sources"), list).unwrap();
    }

    /// Changes the PC's sources as a change made on the PC does: PipeWire tells its subscribers.
    pub fn change_sources(&self, sources: &[(u32, &str, bool)]) {
        self.write_sources(sources);
        let mut events = fs::OpenOptions::new()
            .append(true)
            .create(true)
            .open(self.sound_dir().join("events"))
            .unwrap();
        writeln!(
            events,
            "Event 'change' on source #{}",
            sources.first().map_or(0, |s| s.0)
        )
        .unwrap();
    }

    /// Whether the source `name` is muted now.
    pub fn source_muted(&self, name: &str) -> bool {
        self.sound_dir()
            .join(format!("source-muted-{name}"))
            .exists()
    }

    /// Makes the streams recording from the PC's sources these, each its stream's index and its
    /// source's, and tells the subscriber, as PipeWire does when an app starts or stops recording.
    pub fn record_from(&self, streams: &[(u32, u32)]) {
        let dir = self.sound_dir();
        let list: String = streams
            .iter()
            .map(|(index, source)| format!("{index} {source}\n"))
            .collect();
        fs::write(dir.join("source-outputs"), list).unwrap();
        let mut events = fs::OpenOptions::new()
            .append(true)
            .create(true)
            .open(dir.join("events"))
            .unwrap();
        writeln!(
            events,
            "Event 'new' on source-output #{}",
            streams.first().map_or(0, |s| s.0)
        )
        .unwrap();
    }

    /// Makes the node `name` the default output, as choosing another output on the PC does.
    pub fn choose_output(&self, name: &str) {
        fs::write(self.sound_dir().join("node"), name).unwrap();
        let mut events = fs::OpenOptions::new()
            .append(true)
            .create(true)
            .open(self.sound_dir().join("events"))
            .unwrap();
        writeln!(events, "Event 'change' on server").unwrap();
    }

    /// Sets the tenth of a second of sound (s16le, mono, 48 kHz) every output's monitor repeats.
    pub fn write_music(&self, pcm: &[u8]) {
        fs::write(self.sound_dir().join("music"), pcm).unwrap();
    }

    /// Every `parec` start so far, as its arguments.
    pub fn parec_calls(&self) -> Vec<String> {
        fs::read_to_string(self.sound_dir().join("parec-calls"))
            .unwrap_or_default()
            .lines()
            .map(String::from)
            .collect()
    }

    /// The `parec` processes that are there now, a killed one nobody has reaped included.
    pub fn parecs(&self) -> Vec<u32> {
        fs::read_to_string(self.sound_dir().join("parec-pids"))
            .unwrap_or_default()
            .lines()
            .map(|pid| pid.parse().unwrap())
            .filter(|pid| Path::new(&format!("/proc/{pid}")).exists())
            .collect()
    }

    /// Every `pactl` call so far but its probes and subscribers, as its arguments.
    pub fn pactl_calls(&self) -> Vec<String> {
        fs::read_to_string(self.sound_dir().join("pactl-calls"))
            .unwrap_or_default()
            .lines()
            .map(String::from)
            .collect()
    }

    /// How many times the Host has run `pactl info`, asking whether its subscriber hears yet.
    pub fn pactl_probes(&self) -> usize {
        fs::read_to_string(self.sound_dir().join("infos"))
            .unwrap_or_default()
            .lines()
            .count()
    }

    /// How many `pactl subscribe` children the Host has started.
    pub fn subscribers(&self) -> usize {
        fs::read_to_string(self.sound_dir().join("subscribers"))
            .unwrap_or_default()
            .lines()
            .count()
    }

    pub fn factory_dir(&self) -> PathBuf {
        self.dir.path().join("factory")
    }

    /// Puts the fake `factory` on PATH, printing the pretty-printed `bar-feed.json` fixture.
    pub fn use_fake_factory(&self) {
        let support = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/support");
        fs::create_dir_all(self.factory_dir()).unwrap();
        fs::copy(support.join("fake-factory"), self.bin().join("factory")).unwrap();
        fs::copy(
            support.join("bar-feed.json"),
            self.factory_dir().join("feed.json"),
        )
        .unwrap();
    }

    /// How the fake factory's next runs end: "fail", "garbage", "hang", or "" to print the feed.
    pub fn set_factory_mode(&self, mode: &str) {
        fs::write(self.factory_dir().join("mode"), mode).unwrap();
    }

    /// When each `factory` run started, in seconds since the epoch, with its arguments.
    pub fn factory_runs(&self) -> Vec<(f64, String)> {
        fs::read_to_string(self.factory_dir().join("runs"))
            .unwrap_or_default()
            .lines()
            .map(|line| {
                let (at, args) = line.split_once(' ').unwrap();
                (at.parse().unwrap(), args.to_string())
            })
            .collect()
    }

    pub fn wait_factory_runs(&self, count: usize, within: Duration) -> Vec<(f64, String)> {
        let deadline = Instant::now() + within;
        loop {
            let runs = self.factory_runs();
            if runs.len() >= count {
                return runs;
            }
            assert!(
                Instant::now() < deadline,
                "expected {count} factory runs within {within:?}, saw {runs:?}"
            );
            thread::sleep(Duration::from_millis(50));
        }
    }

    /// The rig's config: its serial, the fake tree, and an NVML library that does not exist, so
    /// no test reads the real GPU of the PC it runs on.
    pub fn base_config(&self) -> String {
        format!(
            "serial = \"{SERIAL}\"\nroot = \"{}\"\nnvml_library = \"{}\"\n",
            self.root().display(),
            self.dir.path().join("no-libnvidia-ml.so.1").display()
        )
    }

    pub fn gpu_file(&self) -> PathBuf {
        self.dir.path().join("gpu.json")
    }

    /// Points the Host at the fake GPU reader, which reads `gpu_file` each time it measures.
    pub fn use_fake_gpu(&self) {
        self.write_config(&format!(
            "{}fake_gpu = \"{}\"\n",
            self.base_config(),
            self.gpu_file().display()
        ));
    }

    pub fn write_gpu(&self, json: &str) {
        let tmp = self.dir.path().join(".gpu.json.tmp");
        fs::write(&tmp, json).unwrap();
        fs::rename(tmp, self.gpu_file()).unwrap();
    }

    /// Makes `gpu_file` a named pipe that the rig answers, each time the Host reads it, with a
    /// GPU reading, after holding the read for the milliseconds the returned value holds then;
    /// each slow read resets it to 0. The Host's measuring then takes that long.
    pub fn serve_gpu_slowly(&self) -> Arc<std::sync::atomic::AtomicU64> {
        use std::sync::atomic::{AtomicU64, Ordering};
        let pipe = self.gpu_file();
        let made = Command::new("mkfifo").arg(&pipe).status().unwrap();
        assert!(made.success(), "mkfifo failed");
        let hold = Arc::new(AtomicU64::new(0));
        let held = hold.clone();
        // Lives as long as the test process, blocked on the pipe once the Host is gone.
        thread::spawn(move || {
            loop {
                let Ok(mut reader) = fs::OpenOptions::new().write(true).open(&pipe) else {
                    return;
                };
                thread::sleep(Duration::from_millis(held.swap(0, Ordering::SeqCst)));
                let _ = std::io::Write::write_all(&mut reader, br#"{"load_percent": 5}"#);
                drop(reader);
                // Lets the Host see the end of this reading before the next opens the pipe.
                thread::sleep(Duration::from_millis(50));
            }
        });
        hold
    }

    pub fn write_config(&self, text: &str) {
        fs::write(self.config(), text).unwrap();
    }

    /// Writes one file of a fake hwmon chip, such as ("hwmon3", "temp1_input", "41000").
    pub fn write_hwmon(&self, chip: &str, name: &str, text: &str) {
        let dir = self.root().join("sys/class/hwmon").join(chip);
        fs::create_dir_all(&dir).unwrap();
        let tmp = dir.join(format!(".{name}.tmp"));
        fs::write(&tmp, text).unwrap();
        fs::rename(tmp, dir.join(name)).unwrap();
    }

    /// Where Linuwu-Sense keeps the fan mode on a Predator, under the fake root.
    pub fn fan_speed_file(&self) -> PathBuf {
        self.root().join(
            "sys/module/linuwu_sense/drivers/platform:acer-wmi/acer-wmi/predator_sense/fan_speed",
        )
    }

    /// Gives the PC Linuwu-Sense's fan control, holding `setting` (`0,0` is Auto).
    pub fn write_fan_speed(&self, setting: &str) {
        let path = self.fan_speed_file();
        fs::create_dir_all(path.parent().unwrap()).unwrap();
        fs::write(path, setting).unwrap();
    }

    /// What the fan control holds now.
    pub fn fan_speed(&self) -> String {
        fs::read_to_string(self.fan_speed_file()).unwrap()
    }

    /// The fake USB camera's device folder, as sysfs lists it under the fake root.
    pub fn camera_dir(&self) -> PathBuf {
        self.root().join("sys/bus/usb/devices/3-6")
    }

    /// Plugs a USB camera in, as the kernel shows one: a device with its ids, an `authorized`
    /// file (`1` lets it work, as the kernel sets it at each plug), a `devnum` the bus gives anew
    /// at each plug, and a video interface. A USB keyboard beside it is no camera.
    pub fn plug_camera(&self) {
        let usb = self.root().join("sys/bus/usb/devices");
        let plugs = self.dir.path().join("usb-plugs");
        let plug: u32 = fs::read_to_string(&plugs)
            .ok()
            .and_then(|n| n.trim().parse().ok())
            .unwrap_or(0)
            + 1;
        fs::write(&plugs, plug.to_string()).unwrap();
        for (device, vendor, product, class) in
            [("1-2", "046d", "c31c", "03"), ("3-6", "04f2", "b7d8", "0e")]
        {
            let dir = usb.join(device);
            fs::create_dir_all(dir.join(format!("{device}:1.0"))).unwrap();
            fs::write(dir.join("idVendor"), format!("{vendor}\n")).unwrap();
            fs::write(dir.join("idProduct"), format!("{product}\n")).unwrap();
            fs::write(dir.join("authorized"), "1\n").unwrap();
            fs::write(dir.join("devnum"), format!("{}\n", plug * 2 + 1)).unwrap();
            fs::write(
                dir.join(format!("{device}:1.0/bInterfaceClass")),
                format!("{class}\n"),
            )
            .unwrap();
        }
    }

    /// Unplugs the camera: its device folder goes.
    pub fn unplug_camera(&self) {
        fs::remove_dir_all(self.camera_dir()).unwrap();
    }

    /// Takes the camera's interfaces away, as the kernel does once its `authorized` holds 0.
    pub fn deauthorize_camera_interfaces(&self) {
        fs::remove_dir_all(self.camera_dir().join("3-6:1.0")).unwrap();
    }

    /// What the camera's `authorized` file holds, trimmed.
    pub fn camera_authorized(&self) -> String {
        fs::read_to_string(self.camera_dir().join("authorized"))
            .unwrap()
            .trim()
            .to_string()
    }

    /// What the USB keyboard beside the camera has in its `authorized` file, trimmed.
    pub fn keyboard_authorized(&self) -> String {
        fs::read_to_string(self.root().join("sys/bus/usb/devices/1-2/authorized"))
            .unwrap()
            .trim()
            .to_string()
    }

    /// Waits until the camera's `authorized` file holds `wanted`.
    pub fn wait_camera_authorized(&self, wanted: &str, within: Duration) {
        let deadline = Instant::now() + within;
        loop {
            let now = self.camera_authorized();
            if now == wanted {
                return;
            }
            assert!(
                Instant::now() < deadline,
                "the camera's authorized holds {now}, not {wanted}, after {within:?}"
            );
            thread::sleep(Duration::from_millis(20));
        }
    }

    /// Gives process `pid` an open file `fd` on `device`, such as "/dev/video0", as
    /// /proc/<pid>/fd shows it: a link to the device's path.
    pub fn open_device(&self, pid: u32, fd: u32, device: &str) {
        let dir = self.root().join(format!("proc/{pid}/fd"));
        fs::create_dir_all(&dir).unwrap();
        std::os::unix::fs::symlink(device, dir.join(fd.to_string())).unwrap();
    }

    /// Ends process `pid`: its /proc folder goes.
    pub fn end_process(&self, pid: u32) {
        fs::remove_dir_all(self.root().join(format!("proc/{pid}"))).unwrap();
    }

    /// Gives the PC the `acer` hwmon chip, its CPU fan at `cpu` and its GPU fan at `gpu` RPM.
    pub fn write_acer_fans(&self, cpu: u32, gpu: u32) {
        self.write_hwmon("hwmon7", "name", "acer\n");
        self.write_hwmon("hwmon7", "fan1_input", &format!("{cpu}\n"));
        self.write_hwmon("hwmon7", "fan2_input", &format!("{gpu}\n"));
    }

    /// Writes one file of a fake backlight device, such as ("nvidia_0", "brightness", "37").
    pub fn write_backlight(&self, device: &str, name: &str, text: &str) {
        let dir = self.root().join("sys/class/backlight").join(device);
        fs::create_dir_all(&dir).unwrap();
        let tmp = dir.join(format!(".{name}.tmp"));
        fs::write(&tmp, text).unwrap();
        fs::rename(tmp, dir.join(name)).unwrap();
    }

    pub fn write_proc(&self, name: &str, text: &str) {
        self.write_proc_bytes(name, text.as_bytes());
    }

    pub fn write_proc_bytes(&self, name: &str, text: &[u8]) {
        let path = self.root().join("proc").join(name);
        fs::create_dir_all(path.parent().unwrap()).unwrap();
        let tmp = path.with_extension("tmp");
        fs::write(&tmp, text).unwrap();
        fs::rename(tmp, path).unwrap();
    }

    /// Writes the second sample of counters, then moves the clock on two seconds. The Host
    /// reads the clock before the counters, so it never pairs new counters with the old time.
    pub fn advance(&self, counters: &[(&str, &str)]) {
        for (name, text) in counters {
            self.write_proc(name, text);
        }
        self.write_proc("uptime", UPTIME_B);
    }

    /// Replaces what the fake adb server lists, as (serial, state) pairs.
    pub fn set_devices(&self, devices: &[(&str, &str)]) {
        let text: Vec<String> = devices.iter().map(|(s, st)| format!("{s}\t{st}")).collect();
        let tmp = self.adb_dir().join(".devices.tmp");
        fs::write(&tmp, text.join("\n")).unwrap();
        fs::rename(tmp, self.adb_dir().join("devices")).unwrap();
    }

    pub fn tablet_present(&self) {
        self.set_devices(&[(SERIAL, "device")]);
    }
    pub fn tablet_absent(&self) {
        self.set_devices(&[]);
    }

    /// Every adb call the Host made, one line of arguments each.
    pub fn adb_calls(&self) -> Vec<String> {
        fs::read_to_string(self.adb_dir().join("calls"))
            .unwrap_or_default()
            .lines()
            .map(String::from)
            .collect()
    }

    /// Every request the fake adb server was sent, in order.
    pub fn adb_requests(&self) -> Vec<String> {
        self.adb_server
            .requests
            .lock()
            .unwrap()
            .iter()
            .map(|(_, request)| request.clone())
            .collect()
    }

    /// When the fake adb server heard each dial of the app, oldest first.
    pub fn dial_times(&self) -> Vec<Instant> {
        self.adb_server
            .requests
            .lock()
            .unwrap()
            .iter()
            .filter(|(_, request)| request.starts_with("tcp:"))
            .map(|(at, _)| *at)
            .collect()
    }

    /// The services the Host asked the fake adb server to open on the tablet, such as
    /// "tcp:47800", one per dial that got that far.
    pub fn dials(&self) -> Vec<String> {
        self.adb_requests()
            .into_iter()
            .filter(|r| r.starts_with("tcp:"))
            .collect()
    }

    /// Waits until the fake adb server has heard `count` requests of any kind.
    pub fn wait_adb_requests(&self, count: usize) -> Vec<String> {
        let deadline = Instant::now() + Duration::from_secs(10);
        loop {
            let requests = self.adb_requests();
            if requests.len() >= count {
                return requests;
            }
            assert!(
                Instant::now() < deadline,
                "expected {count} adb requests, the adb server heard {requests:?}"
            );
            thread::sleep(Duration::from_millis(20));
        }
    }

    /// Waits until the Host has dialled the app `count` times, whether or not the app answered.
    pub fn wait_dials(&self, count: usize) -> Vec<String> {
        let deadline = Instant::now() + Duration::from_secs(10);
        loop {
            let dials = self.dials();
            if dials.len() >= count {
                return dials;
            }
            assert!(
                Instant::now() < deadline,
                "expected {count} dials, the adb server heard {:?}",
                self.adb_requests()
            );
            thread::sleep(Duration::from_millis(50));
        }
    }

    /// Gives the tablet these `adb reverse` listeners, such as "tcp:47800", as a Host before
    /// the dial left behind.
    pub fn set_reverses(&self, listeners: &[&str]) {
        let text: String = listeners.iter().map(|l| format!("{l}\n")).collect();
        fs::write(self.adb_dir().join("reverses"), text).unwrap();
    }

    /// The tablet's `adb reverse` listeners.
    pub fn reverses(&self) -> Vec<String> {
        fs::read_to_string(self.adb_dir().join("reverses"))
            .unwrap_or_default()
            .lines()
            .map(String::from)
            .collect()
    }

    /// Sets whether the app listens: while it does not, the adb server fails each dial.
    pub fn set_app_listening(&self, listening: bool) {
        self.set_flag("app-down", !listening);
    }

    /// Turns one of the fake adb server's flag files on or off.
    pub fn set_flag(&self, name: &str, on: bool) {
        let path = self.adb_dir().join(name);
        if on {
            fs::write(path, "").unwrap();
        } else {
            fs::remove_file(path).unwrap();
        }
    }

    /// The Host with its config named on the command line.
    pub fn command(&self) -> Command {
        let mut cmd = self.bare_command();
        cmd.arg("--config").arg(self.config());
        cmd
    }

    /// The Host with no arguments, in a clean environment whose HOME is the rig's directory.
    pub fn bare_command(&self) -> Command {
        let mut cmd = Command::new(env!("CARGO_BIN_EXE_cockpit-host"));
        cmd.env_clear()
            .env("PATH", format!("{}:/usr/bin:/bin", self.bin().display()))
            .env("HOME", self.dir.path())
            .env("FAKE_ADB_DIR", self.adb_dir())
            .env("ANDROID_ADB_SERVER_PORT", self.adb_server.port.to_string())
            .env("FAKE_FACTORY_DIR", self.factory_dir())
            .env("FAKE_SOUND_DIR", self.sound_dir())
            // Never the PC's own system bus: its logind would lock and sleep with the PC.
            .env(
                "DBUS_SYSTEM_BUS_ADDRESS",
                format!(
                    "unix:path={}",
                    self.dir.path().join("no-system-bus").display()
                ),
            )
            // Nor its session bus, whose players would leak into the Snapshots; a test that
            // wants a track gives the Host a private bus (`start_on`).
            .env(
                "DBUS_SESSION_BUS_ADDRESS",
                format!(
                    "unix:path={}",
                    self.dir.path().join("no-session-bus").display()
                ),
            )
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::piped());
        cmd
    }

    pub fn start(&self) -> Host {
        self.spawn(self.command())
    }

    /// The runtime directory the Host is given, where a fake compositor puts its socket.
    pub fn runtime_dir(&self) -> PathBuf {
        self.dir.path().to_path_buf()
    }

    /// A fake Wayland compositor in the rig's runtime directory.
    pub fn compositor(&self) -> Compositor {
        Compositor::start(self.runtime_dir())
    }

    /// The Host with the rig's fake compositor as its Wayland display.
    pub fn start_on_wayland(&self) -> Host {
        self.start_on_desk(Some(()), None)
    }

    /// The Host with `logind`'s bus as its system bus.
    pub fn start_on_logind(&self, logind: &Logind) -> Host {
        self.start_on_desk(None, Some(logind))
    }

    /// The Host on the rig's fake compositor when `wayland` is Some, and on `logind`'s bus.
    pub fn start_on_desk(&self, wayland: Option<()>, logind: Option<&Logind>) -> Host {
        let mut cmd = self.command();
        if wayland.is_some() {
            cmd.env("XDG_RUNTIME_DIR", self.runtime_dir())
                .env("WAYLAND_DISPLAY", WAYLAND_DISPLAY);
        }
        if let Some(logind) = logind {
            cmd.env("DBUS_SYSTEM_BUS_ADDRESS", &logind.bus.address);
        }
        self.spawn(cmd)
    }

    /// The Host on the rig's fake compositor and on the system bus at `address`.
    pub fn start_at_desk(&self, address: &str) -> Host {
        let mut cmd = self.command();
        cmd.env("XDG_RUNTIME_DIR", self.runtime_dir())
            .env("WAYLAND_DISPLAY", WAYLAND_DISPLAY)
            .env("DBUS_SYSTEM_BUS_ADDRESS", address);
        self.spawn(cmd)
    }

    /// The Host with `bus` as its D-Bus session bus.
    pub fn start_on(&self, bus: &Bus) -> Host {
        let mut cmd = self.command();
        cmd.env("DBUS_SESSION_BUS_ADDRESS", &bus.address);
        self.spawn(cmd)
    }

    /// Starts the Host and waits until it watches for the tablet.
    pub fn spawn(&self, mut cmd: Command) -> Host {
        let mut child = cmd.spawn().unwrap();
        let (tx, rx) = mpsc::channel();
        let stderr = child.stderr.take().unwrap();
        thread::spawn(move || {
            for line in BufReader::new(stderr).lines().map_while(Result::ok) {
                if tx.send(line).is_err() {
                    break;
                }
            }
        });
        let mut host = Host {
            child,
            log: rx,
            seen: Vec::new(),
            links: self.adb_server.links.clone(),
        };
        host.wait_log("watching for the tablet");
        host
    }

    /// The pid of the fake `adb track-devices` the Host started, once it has started one.
    pub fn tracker_pid(&self) -> u32 {
        let deadline = Instant::now() + Duration::from_secs(10);
        loop {
            let text = fs::read_to_string(self.adb_dir().join("track-pid")).unwrap_or_default();
            if let Ok(pid) = text.trim().parse() {
                return pid;
            }
            assert!(
                Instant::now() < deadline,
                "the Host never ran adb track-devices"
            );
            thread::sleep(Duration::from_millis(50));
        }
    }
}

/// A private D-Bus session bus, so no test reaches the session of the PC it runs on.
pub struct Bus {
    child: Child,
    pub address: String,
}

impl Bus {
    pub fn start(rig: &Rig) -> Bus {
        Bus::start_at(rig, "bus")
    }

    /// A private bus listening at `name` in the rig's directory.
    pub fn start_at(rig: &Rig, name: &str) -> Bus {
        let mut child = Command::new("dbus-daemon")
            .args(["--session", "--nofork", "--print-address=1"])
            .arg(format!(
                "--address=unix:path={}",
                rig.dir.path().join(name).display()
            ))
            .stdin(Stdio::null())
            .stdout(Stdio::piped())
            .stderr(Stdio::null())
            .spawn()
            .expect("the MPRIS tests need dbus-daemon");
        let mut address = String::new();
        BufReader::new(child.stdout.take().unwrap())
            .read_line(&mut address)
            .unwrap();
        Bus {
            child,
            address: address.trim().to_string(),
        }
    }

    /// A connection to this bus, as `setup` sets it up, built on a thread of its own. A zbus
    /// connection runs on the runtime of the thread that built it, so one whose objects take their
    /// time to answer, as a hung player's do, holds up no other connection of the test's.
    pub fn connect<F>(&self, setup: F) -> zbus::Connection
    where
        F: for<'a> FnOnce(zbus::connection::Builder<'a>) -> zbus::connection::Builder<'a>
            + Send
            + 'static,
    {
        let address = self.address.clone();
        thread::spawn(move || {
            zbus::block_on(setup(zbus::connection::Builder::address(address.as_str())).build())
        })
        .join()
        .expect("the connecting thread panicked")
        .expect("a connection to the test bus")
    }
}

impl Drop for Bus {
    fn drop(&mut self) {
        let _ = self.child.kill();
        let _ = self.child.wait();
    }
}

pub struct Host {
    pub child: Child,
    log: Receiver<String>,
    pub seen: Vec<String>,
    links: Arc<Mutex<Receiver<TcpStream>>>,
}

impl Host {
    pub fn wait_log(&mut self, needle: &str) -> String {
        let deadline = Instant::now() + Duration::from_secs(10);
        loop {
            let left = deadline.saturating_duration_since(Instant::now());
            match self.log.recv_timeout(left) {
                Ok(line) => {
                    self.seen.push(line.clone());
                    if line.contains(needle) {
                        return line;
                    }
                }
                Err(_) => panic!("Host never logged {needle:?}; it logged {:?}", self.seen),
            }
        }
    }

    /// Everything the Host has logged so far.
    pub fn logged(&mut self) -> &[String] {
        while let Ok(line) = self.log.try_recv() {
            self.seen.push(line);
        }
        &self.seen
    }

    /// The most memory the Host has held in RAM so far (its VmHWM), in kB.
    pub fn peak_memory_kb(&self) -> u64 {
        let status = fs::read_to_string(format!("/proc/{}/status", self.child.id())).unwrap();
        status
            .lines()
            .find_map(|line| line.strip_prefix("VmHWM:"))
            .and_then(|kb| kb.trim().trim_end_matches("kB").trim().parse().ok())
            .unwrap_or_else(|| panic!("no VmHWM in the Host's status: {status}"))
    }

    /// The app, listening on the tablet for the links the Host dials.
    pub fn app(&self) -> App {
        App {
            links: self.links.clone(),
            link: None,
        }
    }
}

impl Drop for Host {
    fn drop(&mut self) {
        let _ = self.child.kill();
        let _ = self.child.wait();
    }
}

/// The app on the tablet: it listens for the Host's link and reads Snapshots from it. When the
/// Host closes a link, the app waits for the next one, as the real app does.
pub struct App {
    links: Arc<Mutex<Receiver<TcpStream>>>,
    link: Option<BufReader<TcpStream>>,
}

impl App {
    /// The current link, or the next the Host dials before `deadline`; None when it dials none.
    fn link_by(&mut self, deadline: Instant) -> Option<&mut BufReader<TcpStream>> {
        if self.link.is_none() {
            let left = deadline.saturating_duration_since(Instant::now());
            let stream = self.links.lock().unwrap().recv_timeout(left).ok()?;
            self.link = Some(BufReader::new(stream));
        }
        self.link.as_mut()
    }

    /// The current link, set to give up reading at `deadline`; panics when the Host dials none.
    fn link_until(&mut self, deadline: Instant, what: &str) -> &mut BufReader<TcpStream> {
        let link = self
            .link_by(deadline)
            .unwrap_or_else(|| panic!("the Host dialled no link {what}"));
        let left = deadline.saturating_duration_since(Instant::now());
        link.get_ref()
            .set_read_timeout(Some(left.max(Duration::from_millis(1))))
            .unwrap();
        link
    }

    /// The next Snapshot line within `within`, or None when the Host sent nothing.
    pub fn next_line(&mut self, within: Duration) -> Option<String> {
        let deadline = Instant::now() + within;
        loop {
            let link = self.link_by(deadline)?;
            let left = deadline.saturating_duration_since(Instant::now());
            link.get_ref()
                .set_read_timeout(Some(left.max(Duration::from_millis(1))))
                .unwrap();
            let mut line = String::new();
            match link.read_line(&mut line) {
                // The Host closed the link: the app waits for the next.
                Ok(0) => self.link = None,
                Ok(_) => return Some(line),
                Err(e) if matches!(e.kind(), ErrorKind::WouldBlock | ErrorKind::TimedOut) => {
                    assert!(line.is_empty(), "the Host sent half a line: {line:?}");
                    return None;
                }
                Err(e) if e.kind() == ErrorKind::ConnectionReset => self.link = None,
                Err(e) => panic!("reading from the Host failed: {e}"),
            }
        }
    }

    /// Sends `line` up the current link, as the app sends a Command; waits for a link first.
    pub fn send(&mut self, line: &str) {
        let deadline = Instant::now() + Duration::from_secs(10);
        let link = self
            .link_by(deadline)
            .expect("the Host dialled no link to send on");
        link.get_ref()
            .write_all(format!("{line}\n").as_bytes())
            .expect("the Host's link took no Command");
    }

    /// The next Snapshot, checked against the v1 schema.
    pub fn next_snapshot(&mut self) -> Value {
        let line = self
            .next_line(Duration::from_secs(5))
            .expect("no Snapshot within 5 s");
        check_snapshot(&line)
    }

    /// The next Snapshot and its line as sent, checked against the v1 schema.
    pub fn next_snapshot_line(&mut self) -> (Value, String) {
        let line = self
            .next_line(Duration::from_secs(5))
            .expect("no Snapshot within 5 s");
        (check_snapshot(&line), line)
    }

    /// Reads Snapshots until one satisfies `wanted`, for at most `within`.
    pub fn snapshot_where(&mut self, within: Duration, wanted: impl Fn(&Value) -> bool) -> Value {
        let deadline = Instant::now() + within;
        loop {
            let snapshot = self.next_snapshot();
            if wanted(&snapshot) {
                return snapshot;
            }
            assert!(
                Instant::now() < deadline,
                "no wanted Snapshot within {within:?}; the last was {snapshot}"
            );
        }
    }

    /// Reads whatever arrives within `within`, checking each line against the v1 schema.
    pub fn drain(&mut self, within: Duration) {
        while let Some(line) = self.next_line(within) {
            check_snapshot(&line);
        }
    }

    /// Reads the Snapshots already sent, so that what the app reads next was sent after now:
    /// the Host dials as soon as the tablet is present, so Snapshots wait before a test reads.
    pub fn catch_up(&mut self) {
        self.drain(Duration::from_millis(100));
    }

    /// Closes the app's end of the link, as an app that stops does; waits for a link first.
    pub fn hang_up(&mut self) {
        let deadline = Instant::now() + Duration::from_secs(10);
        assert!(
            self.link_by(deadline).is_some(),
            "the Host dialled no link to hang up"
        );
        self.link = None;
    }

    /// Asserts that the Host closes its link within `within`, sending no more Snapshots first.
    pub fn assert_closed(&mut self, within: Duration) {
        let deadline = Instant::now() + within;
        let link = self.link_until(deadline, "to close");
        let mut line = String::new();
        match link.read_line(&mut line) {
            Ok(0) => {}
            Ok(_) => panic!("the Host sent a Snapshot instead of closing: {line}"),
            Err(e) if e.kind() == ErrorKind::ConnectionReset => {}
            Err(e) => panic!("the Host did not close the link within {within:?}: {e}"),
        }
        self.link = None;
    }

    /// Asserts that the Host closes its link within `within`, reading through whatever it sent
    /// first: each whole line is checked against the v1 schema, and the last may be cut short,
    /// as when the Host shuts a link in the middle of a Snapshot.
    pub fn assert_ends(&mut self, within: Duration) {
        let deadline = Instant::now() + within;
        let mut line = Vec::new();
        let mut chunk = vec![0u8; 1 << 16];
        loop {
            assert!(
                Instant::now() < deadline,
                "the Host did not close the link within {within:?}"
            );
            let link = self.link_until(deadline, "to end");
            let n = match link.read(&mut chunk) {
                Ok(0) => break,
                Ok(n) => n,
                Err(e) if e.kind() == ErrorKind::ConnectionReset => break,
                Err(e) if matches!(e.kind(), ErrorKind::WouldBlock | ErrorKind::TimedOut) => {
                    panic!("the Host did not close the link within {within:?}")
                }
                Err(e) => panic!("reading from the Host failed: {e}"),
            };
            for &byte in &chunk[..n] {
                line.push(byte);
                if byte == b'\n' {
                    check_snapshot(std::str::from_utf8(&line).expect("a Snapshot is UTF-8"));
                    line.clear();
                }
            }
        }
        self.link = None;
    }

    /// Asserts that every Snapshot the Host sends for `quiet`, if any, satisfies `ok`.
    pub fn assert_silent_or(&mut self, quiet: Duration, ok: impl Fn(&Value) -> bool) {
        let deadline = Instant::now() + quiet;
        while let Some(line) = self.next_line(deadline.saturating_duration_since(Instant::now())) {
            let snapshot = check_snapshot(&line);
            assert!(
                ok(&snapshot),
                "the Host sent an unwanted Snapshot: {snapshot}"
            );
            if Instant::now() >= deadline {
                return;
            }
        }
    }

    /// Asserts that no link from the Host reaches the app within `within`: it holds none, and
    /// none that the Host dials opens.
    pub fn assert_unlinked(&mut self, within: Duration) {
        assert!(self.link.is_none(), "the app already holds a link");
        if self.links.lock().unwrap().recv_timeout(within).is_ok() {
            panic!("a link from the Host reached the app");
        }
    }

    /// Asserts that the Host sends nothing for `quiet`.
    pub fn assert_silent(&mut self, quiet: Duration) {
        if let Some(line) = self.next_line(quiet) {
            panic!("the Host sent a Snapshot while it should be silent: {line}");
        }
    }
}

/// Parses one line from the Host and checks it against the v1 schema. JSON allows numbers no
/// f64 holds, such as a bar feed's 1e400, which the test's JSON reader refuses: each is read as
/// the largest finite f64 of its sign, which the schema judges alike.
pub fn check_snapshot(line: &str) -> Value {
    assert!(
        line.ends_with('\n'),
        "a Snapshot line must end with a newline"
    );
    let snapshot: Value = serde_json::from_str(&clamp_numbers(line))
        .unwrap_or_else(|e| panic!("not JSON ({e}): {line}"));
    assert_valid(&snapshot);
    snapshot
}

/// `json` with every number outside a string that no f64 holds, being too large, written as the
/// largest finite f64 of its sign. Strings and every other token stay as they are.
fn clamp_numbers(json: &str) -> String {
    let mut out = String::with_capacity(json.len());
    let mut chars = json.char_indices().peekable();
    let (mut in_string, mut escaped) = (false, false);
    while let Some((at, c)) = chars.next() {
        if in_string {
            if escaped {
                escaped = false;
            } else if c == '\\' {
                escaped = true;
            } else if c == '"' {
                in_string = false;
            }
            out.push(c);
        } else if c == '-' || c.is_ascii_digit() {
            let mut end = at + c.len_utf8();
            while let Some(&(next, n)) = chars.peek() {
                if !(n.is_ascii_digit() || matches!(n, '.' | 'e' | 'E' | '+' | '-')) {
                    break;
                }
                end = next + n.len_utf8();
                chars.next();
            }
            let number = &json[at..end];
            // Only a number JSON allows: anything else stays as written, for the parser to refuse.
            match number.parse::<f64>() {
                Ok(f) if f.is_infinite() && is_json_number(number) => {
                    out.push_str(&format!("{:e}", f.signum() * f64::MAX))
                }
                _ => out.push_str(number),
            }
        } else {
            in_string = c == '"';
            out.push(c);
        }
    }
    out
}

/// True when `token` is a number as JSON writes it: an optional minus, an integer part without
/// leading zeros, an optional fraction with digits, and an optional exponent with digits.
fn is_json_number(token: &str) -> bool {
    let digits = |s: &str| s.bytes().take_while(u8::is_ascii_digit).count();
    let rest = token.strip_prefix('-').unwrap_or(token);
    let whole = digits(rest);
    if whole == 0 || (whole > 1 && rest.starts_with('0')) {
        return false;
    }
    let mut rest = &rest[whole..];
    if let Some(fraction) = rest.strip_prefix('.') {
        let n = digits(fraction);
        if n == 0 {
            return false;
        }
        rest = &fraction[n..];
    }
    if let Some(exponent) = rest.strip_prefix(['e', 'E']) {
        let exponent = exponent.strip_prefix(['+', '-']).unwrap_or(exponent);
        let n = digits(exponent);
        return n > 0 && n == exponent.len();
    }
    rest.is_empty()
}

/// The size and free space of the filesystem that holds `path`, as statvfs reports them:
/// (total, free to anyone, free to unprivileged users), in bytes.
pub fn statvfs(path: &Path) -> (u64, u64, u64) {
    use std::os::unix::ffi::OsStrExt;
    let c_path = std::ffi::CString::new(path.as_os_str().as_bytes()).unwrap();
    let mut stats: libc::statvfs = unsafe { std::mem::zeroed() };
    assert_eq!(unsafe { libc::statvfs(c_path.as_ptr(), &mut stats) }, 0);
    let unit = stats.f_frsize as u64;
    (
        stats.f_blocks as u64 * unit,
        stats.f_bfree as u64 * unit,
        stats.f_bavail as u64 * unit,
    )
}

pub fn contract_dir() -> PathBuf {
    Path::new(env!("CARGO_MANIFEST_DIR")).join("../contract")
}

pub fn schema() -> jsonschema::Validator {
    let text = fs::read_to_string(contract_dir().join("snapshot.v1.schema.json")).unwrap();
    let schema: Value = serde_json::from_str(&text).unwrap();
    jsonschema::options()
        .should_validate_formats(true)
        .build(&schema)
        .unwrap()
}

pub fn assert_valid(doc: &Value) {
    let validator = schema();
    let errors: Vec<String> = validator
        .iter_errors(doc)
        .map(|e| format!("{e} at {}", e.instance_path()))
        .collect();
    assert!(
        errors.is_empty(),
        "not a valid v1 Snapshot: {errors:?}\n{doc}"
    );
}
