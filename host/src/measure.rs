//! Readings from `/proc`, under the configured root.

use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::time::{Duration, Instant};

use serde::Serialize;

use crate::gpu::{Gpu, GpuReader, GpuSource};

/// Cumulative CPU time from one `cpu` line of `/proc/stat`, in jiffies.
#[derive(Clone, Copy, Debug)]
struct CpuTimes {
    idle: u64,
    total: u64,
}

/// One `/proc/stat` sample: the aggregate line and each core's line, in the file's order, and
/// when it was taken.
#[derive(Clone, Debug)]
struct CpuSample {
    all: CpuTimes,
    cores: Vec<(String, CpuTimes)>,
    at: Instant,
}

/// The shortest window a load or a rate is taken over. A reading the Host takes out of turn, for
/// news such as a track paused, can come milliseconds after the last: the kernel's counters move
/// in ticks of 10 ms, so over such a window a load is nothing or one tick's worth and a rate a
/// spike. Such a reading gives the last window's loads and rates and leaves the baseline as it
/// was. Below the shortest cadence, so every beat closes a window.
const MIN_WINDOW: Duration = Duration::from_millis(80);

/// The loads over the last closed window: the whole CPU's and each core's.
#[derive(Default)]
struct CpuLoads {
    all: Option<f64>,
    cores: Option<Vec<f64>>,
}

/// The rates over the last closed window: the network's (in, out) and each block device's (read,
/// written), by device.
#[derive(Default)]
struct LastRates {
    network: Option<(f64, f64)>,
    disks: HashMap<String, (f64, f64)>,
}

#[derive(Debug, Default, Serialize)]
pub struct System {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub cpu: Option<Cpu>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub ram: Option<Ram>,
    /// Absent without an NVIDIA GPU.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub gpu: Option<Gpu>,
    /// Absent when the Host could not read `/proc/mounts`.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub disks: Option<Vec<Disk>>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub network: Option<Network>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub uptime_seconds: Option<u64>,
    /// The display backlight's brightness over its maximum, from 0 to 1; absent without one.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub backlight_fraction: Option<f64>,
}

/// One filesystem on a block device: its space, and the device's I/O since the last sample.
#[derive(Debug, Serialize)]
pub struct Disk {
    pub mount_point: String,
    pub total_bytes: u64,
    pub used_bytes: u64,
    /// What unprivileged users may still write, as `df` shows it.
    pub available_bytes: u64,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub read_bytes_per_second: Option<f64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub write_bytes_per_second: Option<f64>,
}

/// Bytes a second over the physical network links, summed; absent until two samples exist.
#[derive(Debug, Serialize)]
pub struct Network {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub receive_bytes_per_second: Option<f64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub transmit_bytes_per_second: Option<f64>,
}

/// Cumulative byte counters by name (a link or a block device): (in or read, out or written).
type Counters = HashMap<String, (u64, u64)>;

/// When a sample was taken: seconds since boot from `/proc/uptime` when it could be read, so
/// rates follow the kernel's own clock, and the Host's monotonic clock as a fallback.
#[derive(Clone, Copy, Debug)]
struct Clock {
    uptime: Option<f64>,
    instant: Instant,
}

impl Clock {
    fn seconds_since(self, before: Clock) -> f64 {
        match (before.uptime, self.uptime) {
            (Some(a), Some(b)) => b - a,
            _ => self.instant.duration_since(before.instant).as_secs_f64(),
        }
    }
}

/// The counters a rate is taken from, as of the last sample that moved the clock on.
struct Baseline {
    at: Clock,
    net: Option<Counters>,
    disks: Option<Counters>,
}

#[derive(Debug, Serialize)]
pub struct Cpu {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub load_percent: Option<f64>,
    /// Each core's load, in `/proc/stat` order; absent until two samples list the same cores.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub core_load_percent: Option<Vec<f64>>,
    /// The CPU package's temperature from hwmon; absent without a known CPU sensor.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub temperature_celsius: Option<f64>,
}

#[derive(Debug, Serialize)]
pub struct Ram {
    pub total_bytes: u64,
    pub used_bytes: u64,
    pub available_bytes: u64,
}

pub struct Meter {
    root: PathBuf,
    proc_dir: PathBuf,
    sys_dir: PathBuf,
    last_cpu: Option<CpuSample>,
    loads: CpuLoads,
    /// The hwmon file with the CPU's temperature, found once when measuring starts.
    cpu_sensor: Option<PathBuf>,
    gpu: GpuReader,
    baseline: Option<Baseline>,
    rates: LastRates,
    /// The files whose last read failed, so each failure is logged once.
    failing: HashSet<String>,
}

impl Meter {
    /// Starts measuring: takes the first CPU sample, so the next reading has a load.
    pub fn start(root: &Path, gpu: &GpuSource) -> Meter {
        let mut meter = Meter {
            root: root.to_path_buf(),
            proc_dir: root.join("proc"),
            sys_dir: root.join("sys"),
            last_cpu: None,
            loads: CpuLoads::default(),
            cpu_sensor: None,
            gpu: GpuReader::open(gpu),
            baseline: None,
            rates: LastRates::default(),
            failing: HashSet::new(),
        };
        meter.last_cpu = meter.cpu_times();
        let uptime = meter.uptime();
        meter.counters(uptime);
        meter
    }

    pub fn read(&mut self) -> System {
        let temperature_celsius = self.cpu_temperature();
        let cpu = match self.cpu_times() {
            Some(now) => {
                // A window too short, or one the kernel's counters never moved in, says nothing.
                let closes = self.last_cpu.as_ref().is_none_or(|b| {
                    now.at.duration_since(b.at) >= MIN_WINDOW && now.all.total != b.all.total
                });
                if closes {
                    let before = self.last_cpu.replace(now.clone());
                    self.loads = CpuLoads {
                        all: before.as_ref().and_then(|b| load_percent(b.all, now.all)),
                        cores: before
                            .as_ref()
                            .and_then(|b| core_loads(&b.cores, &now.cores)),
                    };
                }
                Some(Cpu {
                    load_percent: self.loads.all,
                    core_load_percent: self.loads.cores.clone(),
                    temperature_celsius,
                })
            }
            None => temperature_celsius.map(|t| Cpu {
                load_percent: None,
                core_load_percent: None,
                temperature_celsius: Some(t),
            }),
        };
        // The clock first: a counter read after it is never older than it.
        let uptime = self.uptime();
        let rates = self.counters(uptime);
        System {
            cpu,
            ram: self.ram(),
            gpu: self.gpu.read(),
            disks: rates.disks,
            network: rates.network,
            uptime_seconds: uptime.map(|s| s as u64),
            backlight_fraction: self.backlight(),
        }
    }

    /// The display backlight under `/sys/class/backlight`, as a fraction: its `brightness` over
    /// its `max_brightness`. With several devices, the kernel's ABI advises firmware over
    /// platform over raw; among equals the first by name. A PC without one has none; a device
    /// whose files cannot be read, or whose maximum is 0, gives none and is logged.
    fn backlight(&mut self) -> Option<f64> {
        let class = self.sys_dir.join("class/backlight");
        let mut devices: Vec<(usize, PathBuf)> = std::fs::read_dir(&class)
            .ok()?
            .filter_map(|entry| {
                let path = entry.ok()?.path();
                let kind = std::fs::read_to_string(path.join("type")).unwrap_or_default();
                let rank = BACKLIGHT_TYPES
                    .iter()
                    .position(|t| *t == kind.trim())
                    .unwrap_or(BACKLIGHT_TYPES.len());
                Some((rank, path))
            })
            .collect();
        devices.sort();
        let (_, device) = devices.into_iter().next()?;
        let read = |name: &str| -> Result<u64, String> {
            let text = std::fs::read_to_string(device.join(name)).map_err(|e| e.to_string())?;
            text.trim()
                .parse()
                .map_err(|_| format!("{name} is not a whole number: {:?}", text.trim()))
        };
        let fraction = read("max_brightness").and_then(|max| {
            if max == 0 {
                return Err("max_brightness is 0".to_string());
            }
            // The kernel keeps brightness within its maximum; a value beyond it reads as full.
            Ok((read("brightness")? as f64 / max as f64).min(1.0))
        });
        let shown = format!(
            "/sys/class/backlight/{}",
            device.file_name()?.to_string_lossy()
        );
        self.note_file(&shown, fraction.as_ref().map(|_| ()).map_err(Clone::clone));
        fraction.ok()
    }

    /// Reads the byte counters and turns them into rates against the baseline. A sample less
    /// than [`MIN_WINDOW`] after the baseline gives the last window's rates and leaves the
    /// baseline as it was.
    fn counters(&mut self, uptime: Option<f64>) -> Rates {
        let now = Baseline {
            at: Clock {
                uptime,
                instant: Instant::now(),
            },
            net: self.net_counters(),
            disks: self.disk_counters(),
        };
        let elapsed = self
            .baseline
            .as_ref()
            .map(|before| now.at.seconds_since(before.at));
        let before = match elapsed {
            Some(seconds) if seconds >= MIN_WINDOW.as_secs_f64() => {
                self.baseline.take().map(|b| (b, seconds))
            }
            _ => None,
        };
        // Only a window that closed moves the rates on; any other sample repeats the last.
        let closes = before.is_some() || self.baseline.is_none();
        let net_rates = if closes {
            let rates = before.as_ref().and_then(|(before, seconds)| {
                total_rate(before.net.as_ref()?, now.net.as_ref()?, *seconds)
            });
            self.rates.network = rates;
            rates
        } else {
            self.rates.network
        };
        let disks = self.disks();
        let last = &mut self.rates.disks;
        if closes {
            last.clear();
        }
        let disks = disks.map(|disks| {
            disks
                .into_iter()
                .map(|(device, mut disk)| {
                    let io = if closes {
                        let io = before.as_ref().and_then(|(before, seconds)| {
                            one_rate(
                                before.disks.as_ref()?,
                                now.disks.as_ref()?,
                                &device,
                                *seconds,
                            )
                        });
                        if let Some(io) = io {
                            last.insert(device.clone(), io);
                        }
                        io
                    } else {
                        last.get(&device).copied()
                    };
                    disk.read_bytes_per_second = io.map(|r| r.0);
                    disk.write_bytes_per_second = io.map(|r| r.1);
                    disk
                })
                .collect()
        });
        let network = now.net.as_ref().map(|_| Network {
            receive_bytes_per_second: net_rates.map(|r| r.0),
            transmit_bytes_per_second: net_rates.map(|r| r.1),
        });
        if self.baseline.is_none() {
            self.baseline = Some(now);
        }
        Rates { disks, network }
    }

    /// Each filesystem on a block device in `/proc/mounts`, with the name its device has in
    /// `/proc/diskstats`. A device mounted twice (a bind mount, a btrfs subvolume, or under two
    /// names such as `/dev/mapper/home` and `/dev/dm-0`) counts once, at the first mount point
    /// listed; loop devices (snaps, images) are not disks. Mount points are bytes, not text.
    fn disks(&mut self) -> Option<Vec<(String, Disk)>> {
        use std::os::unix::ffi::OsStrExt;
        let text = self.read_proc_bytes("mounts")?;
        let mut seen = HashSet::new();
        let mut disks = Vec::new();
        for line in text.split(|b| *b == b'\n') {
            let mut fields = line
                .split(|b| b.is_ascii_whitespace())
                .filter(|f| !f.is_empty());
            let (Some(source), Some(mount_point)) = (fields.next(), fields.next()) else {
                continue;
            };
            // Both fields carry the kernel's octal escapes (a label with a space, say).
            let source = String::from_utf8_lossy(&unescape_mount(source)).into_owned();
            if !source.starts_with("/dev/") || source.starts_with("/dev/loop") {
                continue;
            }
            let device = self.device_name(&source);
            if !seen.insert(device.clone()) {
                continue;
            }
            let mount_point = unescape_mount(mount_point);
            let relative = mount_point.strip_prefix(b"/").unwrap_or(&mount_point);
            let Some((total, used, available)) =
                space(&self.root.join(std::ffi::OsStr::from_bytes(relative)))
            else {
                continue;
            };
            disks.push((
                device,
                Disk {
                    mount_point: String::from_utf8_lossy(&mount_point).into_owned(),
                    total_bytes: total,
                    used_bytes: used,
                    available_bytes: available,
                    read_bytes_per_second: None,
                    write_bytes_per_second: None,
                },
            ));
        }
        Some(disks)
    }

    /// The kernel's name for a device node, as `/proc/diskstats` lists it: `/dev/mapper/home`
    /// is a link to `/dev/dm-0`, so it is `dm-0`.
    fn device_name(&self, source: &str) -> String {
        let node = self.root.join(source.trim_start_matches('/'));
        let resolved = std::fs::canonicalize(&node).unwrap_or(node);
        resolved
            .file_name()
            .map(|n| n.to_string_lossy().into_owned())
            .unwrap_or_default()
    }

    /// Bytes read and written by each block device in `/proc/diskstats`.
    fn disk_counters(&mut self) -> Option<Counters> {
        let text = self.read_proc("diskstats")?;
        Some(
            text.lines()
                .filter_map(|line| {
                    let fields: Vec<&str> = line.split_whitespace().collect();
                    let sectors = |i: usize| fields.get(i)?.parse::<u64>().ok();
                    // major minor name, then reads merged sectors-read ms, writes merged sectors-written.
                    let (read, written) = (sectors(5)?, sectors(9)?);
                    Some((fields[2].to_string(), (read * 512, written * 512)))
                })
                .collect(),
        )
    }

    /// Byte counters of each physical link in `/proc/net/dev`; a link with an entry under
    /// `/sys/devices/virtual/net` (loopback, bridges, containers, VPNs) is left out.
    fn net_counters(&mut self) -> Option<Counters> {
        let text = self.read_proc("net/dev")?;
        let virtual_links = self.sys_dir.join("devices/virtual/net");
        let counters: Counters = text
            .lines()
            .filter_map(|line| {
                let (name, rest) = line.split_once(':')?;
                let name = name.trim();
                let fields: Vec<u64> = rest
                    .split_whitespace()
                    .map(|f| f.parse().ok())
                    .collect::<Option<_>>()?;
                Some((name.to_string(), (*fields.first()?, *fields.get(8)?)))
            })
            .filter(|(name, _)| !virtual_links.join(name).exists())
            .collect();
        Some(counters)
    }

    fn cpu_times(&mut self) -> Option<CpuSample> {
        let text = self.read_proc("stat")?;
        let parsed = parse_stat(&text);
        self.note(
            "stat",
            parsed
                .is_some()
                .then_some(())
                .ok_or("no aggregate cpu line".to_string()),
        );
        parsed
    }

    fn ram(&mut self) -> Option<Ram> {
        let text = self.read_proc("meminfo")?;
        let field = |key: &str| {
            text.lines()
                .find_map(|l| l.strip_prefix(key)?.strip_prefix(':'))
                .and_then(|rest| rest.split_whitespace().next()?.parse::<u64>().ok())
                .map(|kib| kib * 1024)
        };
        let ram = match (field("MemTotal"), field("MemAvailable")) {
            (Some(total), Some(available)) => Some(Ram {
                total_bytes: total,
                used_bytes: total.saturating_sub(available),
                available_bytes: available,
            }),
            _ => None,
        };
        self.note(
            "meminfo",
            ram.as_ref()
                .map(|_| ())
                .ok_or("no MemTotal or MemAvailable".to_string()),
        );
        ram
    }

    /// The CPU's temperature. The sensor is looked for again whenever it gives no reading: it
    /// may not have been there when measuring started, or its driver came back under another
    /// hwmon number.
    fn cpu_temperature(&mut self) -> Option<f64> {
        if let Some(celsius) = self.cpu_sensor.as_deref().and_then(read_celsius) {
            return Some(celsius);
        }
        self.cpu_sensor = find_cpu_sensor(&self.sys_dir.join("class/hwmon"));
        self.cpu_sensor.as_deref().and_then(read_celsius)
    }

    /// Seconds since boot from `/proc/uptime`.
    fn uptime(&mut self) -> Option<f64> {
        let text = self.read_proc("uptime")?;
        let seconds = text
            .split_whitespace()
            .next()
            .and_then(|s| s.parse::<f64>().ok())
            .filter(|s| s.is_finite() && *s >= 0.0);
        self.note("uptime", seconds.map(|_| ()).ok_or("no uptime".to_string()));
        seconds
    }

    /// A `/proc` file as text; bytes that are not UTF-8 (a mount point can hold any) become U+FFFD
    /// rather than failing the whole file.
    fn read_proc(&mut self, name: &str) -> Option<String> {
        let bytes = self.read_proc_bytes(name)?;
        Some(String::from_utf8_lossy(&bytes).into_owned())
    }

    fn read_proc_bytes(&mut self, name: &str) -> Option<Vec<u8>> {
        let result = std::fs::read(self.proc_dir.join(name));
        match result {
            Ok(bytes) => Some(bytes),
            Err(e) => {
                self.note(name, Err(e.to_string()));
                None
            }
        }
    }

    /// Logs a reading that starts or stops failing, once per change rather than once a second.
    fn note(&mut self, name: &str, outcome: Result<(), String>) {
        self.note_file(&format!("/proc/{name}"), outcome);
    }

    fn note_file(&mut self, path: &str, outcome: Result<(), String>) {
        match outcome {
            Err(why) => {
                if self.failing.insert(path.to_string()) {
                    eprintln!("cockpit-host: cannot read {path}: {why}; leaving it out");
                }
            }
            Ok(()) => {
                if self.failing.remove(path) {
                    eprintln!("cockpit-host: {path} readable again");
                }
            }
        }
    }
}

/// Backlight types, preferred first, as the kernel's sysfs-class-backlight ABI advises.
const BACKLIGHT_TYPES: [&str; 3] = ["firmware", "platform", "raw"];

/// hwmon drivers that report the CPU's own temperature: Intel's, then AMD's two.
const CPU_CHIPS: [&str; 3] = ["coretemp", "k10temp", "zenpower"];
/// Channel labels of the whole CPU, best first: Intel's package, AMD's die, AMD's control value.
const CPU_LABELS: [&str; 3] = ["Package id", "Tdie", "Tctl"];

/// The temperature input of the first CPU chip under `hwmon` (in number order, so hwmon10
/// comes after hwmon2): its best-labelled channel, else its lowest-numbered one. hwmon numbers
/// change across boots, so the chips are found by name.
fn find_cpu_sensor(hwmon: &Path) -> Option<PathBuf> {
    let mut chips: Vec<PathBuf> = std::fs::read_dir(hwmon)
        .ok()?
        .filter_map(|entry| Some(entry.ok()?.path()))
        .collect();
    chips.sort_by_key(|chip| trailing_number(chip));
    chips.into_iter().find_map(|chip| {
        let name = std::fs::read_to_string(chip.join("name")).ok()?;
        if !CPU_CHIPS.contains(&name.trim()) {
            return None;
        }
        let mut inputs: Vec<(u64, PathBuf)> = std::fs::read_dir(&chip)
            .ok()?
            .filter_map(|entry| {
                let file = entry.ok()?.file_name().into_string().ok()?;
                let channel = file.strip_prefix("temp")?.strip_suffix("_input")?;
                Some((channel.parse().ok()?, chip.join(&file)))
            })
            .collect();
        inputs.sort();
        let label = |channel: u64| {
            std::fs::read_to_string(chip.join(format!("temp{channel}_label"))).unwrap_or_default()
        };
        CPU_LABELS
            .iter()
            .find_map(|wanted| {
                inputs
                    .iter()
                    .find(|(channel, _)| label(*channel).trim().starts_with(wanted))
            })
            .or(inputs.first())
            .map(|(_, path)| path.clone())
    })
}

/// A hwmon temperature input, in millidegrees, as degrees.
fn read_celsius(path: &Path) -> Option<f64> {
    let text = std::fs::read_to_string(path).ok()?;
    let millidegrees: i64 = text.trim().parse().ok()?;
    Some(millidegrees as f64 / 1000.0)
}

fn trailing_number(path: &Path) -> u64 {
    let name = path.file_name().unwrap_or_default().to_string_lossy();
    let digits = name.trim_start_matches(|c: char| !c.is_ascii_digit());
    digits.parse().unwrap_or(u64::MAX)
}

/// What one sample of the byte counters gives.
struct Rates {
    disks: Option<Vec<Disk>>,
    network: Option<Network>,
}

/// A mount point as `/proc/mounts` writes it, with space, tab, newline and backslash escaped
/// as three octal digits.
fn unescape_mount(bytes: &[u8]) -> Vec<u8> {
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        let octal = bytes
            .get(i + 1..i + 4)
            .filter(|d| bytes[i] == b'\\' && d.iter().all(|c| (b'0'..=b'7').contains(c)));
        match octal {
            Some(d) => {
                out.push((d[0] - b'0') * 64 + (d[1] - b'0') * 8 + (d[2] - b'0'));
                i += 4;
            }
            None => {
                out.push(bytes[i]);
                i += 1;
            }
        }
    }
    out
}

/// (total, used, available to unprivileged users) of the filesystem holding `path`, in bytes.
fn space(path: &Path) -> Option<(u64, u64, u64)> {
    use std::os::unix::ffi::OsStrExt;
    let c_path = std::ffi::CString::new(path.as_os_str().as_bytes()).ok()?;
    // SAFETY: statvfs fills the zeroed struct and reads only the NUL-terminated path.
    let mut stats: libc::statvfs = unsafe { std::mem::zeroed() };
    if unsafe { libc::statvfs(c_path.as_ptr(), &mut stats) } != 0 {
        return None;
    }
    let unit = stats.f_frsize as u64;
    let total = stats.f_blocks as u64 * unit;
    let free = stats.f_bfree as u64 * unit;
    Some((
        total,
        total.saturating_sub(free),
        stats.f_bavail as u64 * unit,
    ))
}

/// The summed rates, in and out, over every name. None unless both samples list the same names
/// and every counter moved forward: a link that came, went or was reset would make the sum
/// wrong, and a wrong rate is worse than none.
fn total_rate(before: &Counters, now: &Counters, seconds: f64) -> Option<(f64, f64)> {
    if before.len() != now.len() {
        return None;
    }
    let (mut inward, mut outward) = (0u64, 0u64);
    for (name, counters) in now {
        let (i, o) = delta(*before.get(name)?, *counters)?;
        inward += i;
        outward += o;
    }
    Some((inward as f64 / seconds, outward as f64 / seconds))
}

/// The rates, in and out, of one name; None when a sample lacks it or its counters went back.
fn one_rate(before: &Counters, now: &Counters, name: &str, seconds: f64) -> Option<(f64, f64)> {
    let (i, o) = delta(*before.get(name)?, *now.get(name)?)?;
    Some((i as f64 / seconds, o as f64 / seconds))
}

fn delta(before: (u64, u64), now: (u64, u64)) -> Option<(u64, u64)> {
    Some((now.0.checked_sub(before.0)?, now.1.checked_sub(before.1)?))
}

fn parse_stat(text: &str) -> Option<CpuSample> {
    let all = text
        .lines()
        .find(|l| l.starts_with("cpu "))
        .and_then(parse_cpu_line)?;
    let cores = text
        .lines()
        .filter(|l| l.starts_with("cpu") && !l.starts_with("cpu "))
        .filter_map(|l| {
            let name = l.split_whitespace().next()?.to_string();
            Some((name, parse_cpu_line(l)?))
        })
        .collect();
    Some(CpuSample {
        all,
        cores,
        at: Instant::now(),
    })
}

/// Each core's load between two samples, or None when the samples do not list the same cores
/// (one went offline or came back) or a counter went backwards.
fn core_loads(before: &[(String, CpuTimes)], now: &[(String, CpuTimes)]) -> Option<Vec<f64>> {
    if before.len() != now.len() || now.is_empty() {
        return None;
    }
    before
        .iter()
        .zip(now)
        .map(|((a, b), (c, d))| if a == c { load_percent(*b, *d) } else { None })
        .collect()
}

fn parse_cpu_line(line: &str) -> Option<CpuTimes> {
    let fields: Vec<u64> = line
        .split_whitespace()
        .skip(1)
        .take(8)
        .map(|f| f.parse().ok())
        .collect::<Option<_>>()?;
    if fields.len() < 4 {
        return None;
    }
    // user nice system idle iowait irq softirq steal; guest time is already inside user.
    let idle = fields[3] + fields.get(4).copied().unwrap_or(0);
    Some(CpuTimes {
        idle,
        total: fields.iter().sum(),
    })
}

fn load_percent(before: CpuTimes, now: CpuTimes) -> Option<f64> {
    let total = now.total.checked_sub(before.total)?;
    let idle = now.idle.checked_sub(before.idle)?;
    if total == 0 || idle > total {
        return None;
    }
    Some((total - idle) as f64 * 100.0 / total as f64)
}
