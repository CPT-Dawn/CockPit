//! The PC's USB camera (spec #52's sound deck): the Host turns it off or on for real through the
//! USB device's `authorized` file, so no app can open it while it is off. It remembers the owner's
//! last choice under the XDG state dir and reapplies it at its start and whenever the camera
//! reappears after a reboot or a replug, which the kernel lets work again. Between those it leaves
//! a write from outside the CockPit alone (#77). A process holding a video device open makes the
//! camera in use.

use std::fs;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::Duration;

use serde::{Deserialize, Serialize};

/// Where sysfs lists every USB device, under the configured root.
const USB_DEVICES: &str = "sys/bus/usb/devices";

/// The USB interface class of a video device (UVC).
const VIDEO_CLASS: &str = "0e";

/// What a video device's path starts with, as a process's open file links to it.
const VIDEO_DEVICE: &str = "/dev/video";

/// How often the Host looks whether the camera has reappeared: once it does, working after a
/// replug, it is brought back to the owner's choice within this.
const KEEP_EVERY: Duration = Duration::from_secs(1);

/// The camera as a Snapshot carries it.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize)]
pub struct State {
    /// Its `authorized` file lets it work.
    pub on: bool,
    /// Some process holds a video device open; never while the camera is off.
    pub in_use: bool,
}

/// The owner's last choice, as the Host remembers it: on or off, and which camera, by its USB
/// ids (`04f2:b7d8`), so it is found again once off, when the kernel has taken its video
/// interface away, and after a replug, wherever it is plugged.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
struct Choice {
    on: bool,
    device: String,
}

/// The camera switch: the configured root, the file the choice is kept in, and the choice. One
/// lock covers a Command's write and the keeper's, so the two never cross.
pub struct Camera {
    root: PathBuf,
    memory: Option<PathBuf>,
    kept: Mutex<Kept>,
}

/// The owner's choice, and the chosen camera as the keeper saw it at its last look, by the number
/// its bus gave it as it was plugged: a camera it did not see, at the Host's start, after an
/// unplug or under another number (a replug faster than a look), has just appeared. A camera
/// counts as seen only once it holds the owner's choice, so a write it refuses is tried again.
struct Kept {
    choice: Option<Choice>,
    seen: Option<String>,
}

impl Camera {
    /// Reads the owner's last choice and, on a thread of its own, reapplies it now and whenever
    /// the camera reappears.
    pub fn start(root: PathBuf) -> Arc<Camera> {
        let memory = memory_path();
        let choice = memory.as_deref().and_then(recall);
        let camera = Arc::new(Camera {
            root,
            memory,
            kept: Mutex::new(Kept { choice, seen: None }),
        });
        let keeper = camera.clone();
        let started = thread::Builder::new().name("camera".into()).spawn(move || {
            let mut failing = false;
            loop {
                match keeper.keep() {
                    Ok(()) => failing = false,
                    Err(e) => {
                        // Said once, not at every look while it lasts.
                        if !failing {
                            eprintln!("cockpit-host: cannot keep the camera as chosen: {e}");
                        }
                        failing = true;
                    }
                }
                thread::sleep(KEEP_EVERY);
            }
        });
        if let Err(e) = started {
            eprintln!("cockpit-host: cannot keep the camera as chosen: {e}");
        }
        camera
    }

    /// Turns the camera on or off, and remembers that choice once it is done.
    pub fn set(&self, on: bool) -> Result<(), String> {
        let mut kept = self.kept.lock().unwrap_or_else(|e| e.into_inner());
        let device = find(&self.root, kept.choice.as_ref()).ok_or("no camera")?;
        authorize(&device.path, on)?;
        let chosen = Choice {
            on,
            device: device.id,
        };
        if let Some(memory) = &self.memory
            && let Err(e) = remember(memory, &chosen)
        {
            eprintln!("cockpit-host: cannot remember the camera's choice: {e}");
        }
        // The camera written to is one the keeper has seen, so it reapplies nothing until a replug.
        kept.choice = Some(chosen);
        kept.seen = Some(plugged(&device.path));
        Ok(())
    }

    /// Whether the camera is on now; None without one. `in_use` is false here: see [`in_use`].
    pub fn read(&self) -> Option<State> {
        let choice = self
            .kept
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .choice
            .clone();
        let device = find(&self.root, choice.as_ref())?;
        Some(State {
            on: authorized(&device.path)?,
            in_use: false,
        })
    }

    /// Brings the remembered camera back to the owner's choice as it appears, at the Host's start
    /// or after a replug or a reboot, when the kernel lets it work again. A camera that stays has
    /// its `authorized` file left as it is, whoever wrote it last.
    fn keep(&self) -> Result<(), String> {
        let mut kept = self.kept.lock().unwrap_or_else(|e| e.into_inner());
        let Some(chosen) = kept.choice.clone() else {
            return Ok(());
        };
        let device = devices(&self.root).find(|device| device.id == chosen.device);
        let now = device.as_ref().map(|device| plugged(&device.path));
        let appeared = now.is_some() && now != kept.seen;
        if let Some(device) = device.as_ref().filter(|_| appeared)
            && authorized(&device.path) != Some(chosen.on)
        {
            // Not seen until the write lands: a refusal (udev not yet done) is tried next look.
            authorize(&device.path, chosen.on)?;
        }
        kept.seen = now;
        Ok(())
    }
}

/// Whether any process holds a video device open, by the links in each `/proc/<pid>/fd`. A
/// process the Host may not look into counts for nothing.
pub fn in_use(root: &Path) -> bool {
    let Ok(processes) = fs::read_dir(root.join("proc")) else {
        return false;
    };
    processes
        .filter_map(Result::ok)
        .filter(|process| process.file_name().to_str().is_some_and(is_pid))
        .filter_map(|process| fs::read_dir(process.path().join("fd")).ok())
        .flatten()
        .filter_map(Result::ok)
        .any(|fd| {
            fs::read_link(fd.path())
                .is_ok_and(|target| target.to_string_lossy().starts_with(VIDEO_DEVICE))
        })
}

fn is_pid(name: &str) -> bool {
    !name.is_empty() && name.bytes().all(|b| b.is_ascii_digit())
}

/// One USB device: its folder and its ids.
struct Device {
    path: PathBuf,
    id: String,
}

/// Every USB device under `root`, by folder name, with its ids; interfaces are left out.
fn devices(root: &Path) -> impl Iterator<Item = Device> {
    let mut paths: Vec<PathBuf> = fs::read_dir(root.join(USB_DEVICES))
        .into_iter()
        .flatten()
        .filter_map(|entry| entry.ok().map(|entry| entry.path()))
        .filter(|path| {
            path.file_name()
                .and_then(|name| name.to_str())
                .is_some_and(|name| !name.contains(':'))
        })
        .collect();
    paths.sort();
    paths.into_iter().filter_map(|path| {
        let read = |name: &str| {
            fs::read_to_string(path.join(name))
                .ok()
                .map(|text| text.trim().to_string())
                .filter(|text| !text.is_empty())
        };
        let id = format!("{}:{}", read("idVendor")?, read("idProduct")?);
        Some(Device { path, id })
    })
}

/// The camera: the one the owner last chose for, else the first USB device with a video interface.
fn find(root: &Path, choice: Option<&Choice>) -> Option<Device> {
    if let Some(choice) = choice
        && let Some(device) = devices(root).find(|device| device.id == choice.device)
    {
        return Some(device);
    }
    devices(root).find(|device| has_video(&device.path))
}

/// Whether the USB device at `path` has a video interface: a folder of its own named
/// `<device>:<config>.<interface>` whose class is video.
fn has_video(path: &Path) -> bool {
    fs::read_dir(path)
        .into_iter()
        .flatten()
        .filter_map(Result::ok)
        .filter(|entry| entry.file_name().to_string_lossy().contains(':'))
        .any(|interface| {
            fs::read_to_string(interface.path().join("bInterfaceClass"))
                .is_ok_and(|class| class.trim() == VIDEO_CLASS)
        })
}

/// The number the device's bus gave it as it was plugged (`devnum`), new at each plug; empty
/// when unreadable, and the camera then appears only after a look without it.
fn plugged(path: &Path) -> String {
    fs::read_to_string(path.join("devnum"))
        .map(|n| n.trim().to_string())
        .unwrap_or_default()
}

/// What the device's `authorized` file says: true when it may work; None when unreadable.
fn authorized(path: &Path) -> Option<bool> {
    match fs::read_to_string(path.join("authorized")).ok()?.trim() {
        "0" => Some(false),
        "" => None,
        _ => Some(true),
    }
}

fn authorize(path: &Path, on: bool) -> Result<(), String> {
    fs::write(path.join("authorized"), if on { "1" } else { "0" })
        .map_err(|_| "cannot write the camera's authorized file".to_string())
}

/// `$XDG_STATE_HOME/cockpit/camera.json`, falling back to `$HOME/.local/state/cockpit/camera.json`;
/// None when neither is set, and the choice is then kept only while the Host runs.
fn memory_path() -> Option<PathBuf> {
    let base = match std::env::var_os("XDG_STATE_HOME").filter(|v| !v.is_empty()) {
        Some(dir) => PathBuf::from(dir),
        None => {
            PathBuf::from(std::env::var_os("HOME").filter(|v| !v.is_empty())?).join(".local/state")
        }
    };
    Some(base.join("cockpit").join("camera.json"))
}

fn recall(path: &Path) -> Option<Choice> {
    serde_json::from_slice(&fs::read(path).ok()?).ok()
}

/// Writes the choice whole, through a file beside it, so a crash never leaves half of one.
fn remember(path: &Path, choice: &Choice) -> std::io::Result<()> {
    if let Some(dir) = path.parent() {
        fs::create_dir_all(dir)?;
    }
    let next = path.with_extension("json.new");
    fs::write(&next, serde_json::to_vec(choice)?)?;
    fs::rename(next, path)
}
