//! The PC's fans through Linuwu-Sense: the Fan mode its `fan_speed` file holds, which the Host
//! also sets for a `fan_mode` Command, and each fan's speed from the hwmon chip named `acer`.

use std::fs;
use std::path::{Path, PathBuf};

use serde::Serialize;

/// Where Linuwu-Sense hangs its attribute folders, under the configured root.
const SENSE_DIR: &str = "sys/module/linuwu_sense/drivers/platform:acer-wmi/acer-wmi";

/// The Sense interfaces that may hold `fan_speed`, in the order the Host looks.
const INTERFACES: [&str; 2] = ["predator_sense", "nitro_sense"];

/// The hwmon chip that reports the fans' speeds.
const CHIP: &str = "acer";

/// What the Fan mode can be set to: the firmware's own curve, or every fan pinned at full speed.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize)]
#[serde(rename_all = "lowercase")]
pub enum FanMode {
    Auto,
    Max,
}

impl FanMode {
    /// The mode a Command names, or None for any other word.
    pub fn named(name: &str) -> Option<FanMode> {
        match name {
            "auto" => Some(FanMode::Auto),
            "max" => Some(FanMode::Max),
            _ => None,
        }
    }

    /// What `fan_speed` takes for this mode: 0 hands each fan back to the firmware, 100 pins it.
    fn setting(self) -> &'static str {
        match self {
            FanMode::Auto => "0,0",
            FanMode::Max => "100,100",
        }
    }

    /// The mode a `fan_speed` setting means: Auto when every fan is at 0, Max when every fan is
    /// at 100 or more, None for any other setting (a custom speed set elsewhere).
    fn of(setting: &str) -> Option<FanMode> {
        let speeds: Vec<u32> = setting
            .trim()
            .split(',')
            .map(|part| part.trim().parse().ok())
            .collect::<Option<_>>()?;
        if speeds.is_empty() {
            None
        } else if speeds.iter().all(|&speed| speed == 0) {
            Some(FanMode::Auto)
        } else if speeds.iter().all(|&speed| speed >= 100) {
            Some(FanMode::Max)
        } else {
            None
        }
    }
}

/// The fans as a Snapshot carries them.
#[derive(Debug, Serialize)]
pub struct Fans {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub mode: Option<FanMode>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub cpu_rpm: Option<u64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub gpu_rpm: Option<u64>,
}

/// The `fan_speed` file under `root`; None on a PC without Linuwu-Sense's fan control.
fn control(root: &Path) -> Option<PathBuf> {
    INTERFACES
        .iter()
        .map(|interface| root.join(SENSE_DIR).join(interface).join("fan_speed"))
        .find(|path| path.is_file())
}

/// The fans now; None on a PC without a `fan_speed` file.
pub fn read(root: &Path) -> Option<Fans> {
    let control = control(root)?;
    let mode = fs::read_to_string(control)
        .ok()
        .and_then(|setting| FanMode::of(&setting));
    let chip = chip(root);
    let rpm = |input: &str| chip.as_ref().and_then(|chip| whole(&chip.join(input)));
    Some(Fans {
        mode,
        cpu_rpm: rpm("fan1_input"),
        gpu_rpm: rpm("fan2_input"),
    })
}

/// Sets the Fan mode, or says in a few words why it could not.
pub fn set(root: &Path, mode: FanMode) -> Result<(), String> {
    let control = control(root).ok_or("no fan control")?;
    fs::write(control, mode.setting()).map_err(|_| "cannot write fan_speed".to_string())
}

/// The first hwmon chip named `acer`, by its folder's name.
fn chip(root: &Path) -> Option<PathBuf> {
    let mut chips: Vec<PathBuf> = fs::read_dir(root.join("sys/class/hwmon"))
        .ok()?
        .filter_map(|entry| entry.ok().map(|entry| entry.path()))
        .filter(|chip| fs::read_to_string(chip.join("name")).is_ok_and(|name| name.trim() == CHIP))
        .collect();
    chips.sort();
    chips.into_iter().next()
}

fn whole(path: &Path) -> Option<u64> {
    fs::read_to_string(path).ok()?.trim().parse().ok()
}
