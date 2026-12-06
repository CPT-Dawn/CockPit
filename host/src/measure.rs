//! Readings from `/proc`, under the configured root.

use std::path::{Path, PathBuf};

use serde::Serialize;

/// Cumulative CPU time from the aggregate line of `/proc/stat`, in jiffies.
#[derive(Clone, Copy, Debug)]
pub struct CpuTimes {
    idle: u64,
    total: u64,
}

#[derive(Debug, Default, Serialize)]
pub struct System {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub cpu: Option<Cpu>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub ram: Option<Ram>,
}

#[derive(Debug, Serialize)]
pub struct Cpu {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub load_percent: Option<f64>,
}

#[derive(Debug, Serialize)]
pub struct Ram {
    pub total_bytes: u64,
    pub used_bytes: u64,
    pub available_bytes: u64,
}

pub struct Meter {
    proc_dir: PathBuf,
    last_cpu: Option<CpuTimes>,
    failing: [bool; 2],
}

impl Meter {
    /// Starts measuring: takes the first CPU sample, so the next reading has a load.
    pub fn start(root: &Path) -> Meter {
        let mut meter = Meter {
            proc_dir: root.join("proc"),
            last_cpu: None,
            failing: [false; 2],
        };
        meter.last_cpu = meter.cpu_times();
        meter
    }

    pub fn read(&mut self) -> System {
        let cpu = self.cpu_times().map(|now| {
            let load_percent = self.last_cpu.and_then(|before| load_percent(before, now));
            self.last_cpu = Some(now);
            Cpu { load_percent }
        });
        System {
            cpu,
            ram: self.ram(),
        }
    }

    fn cpu_times(&mut self) -> Option<CpuTimes> {
        let text = self.read_proc(0, "stat")?;
        let parsed = text
            .lines()
            .find(|l| l.starts_with("cpu "))
            .and_then(parse_cpu_line);
        self.note(
            0,
            "stat",
            parsed
                .is_some()
                .then_some(())
                .ok_or("no aggregate cpu line".to_string()),
        );
        parsed
    }

    fn ram(&mut self) -> Option<Ram> {
        let text = self.read_proc(1, "meminfo")?;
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
            1,
            "meminfo",
            ram.as_ref()
                .map(|_| ())
                .ok_or("no MemTotal or MemAvailable".to_string()),
        );
        ram
    }

    fn read_proc(&mut self, slot: usize, name: &str) -> Option<String> {
        let result = std::fs::read_to_string(self.proc_dir.join(name));
        match result {
            Ok(text) => Some(text),
            Err(e) => {
                self.note(slot, name, Err(e.to_string()));
                None
            }
        }
    }

    /// Logs a reading that starts or stops failing, once per change rather than once a second.
    fn note(&mut self, slot: usize, name: &str, outcome: Result<(), String>) {
        match outcome {
            Err(why) if !self.failing[slot] => {
                eprintln!("cockpit-host: cannot read /proc/{name}: {why}; leaving it out");
                self.failing[slot] = true;
            }
            Ok(()) if self.failing[slot] => {
                eprintln!("cockpit-host: /proc/{name} readable again");
                self.failing[slot] = false;
            }
            _ => {}
        }
    }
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
