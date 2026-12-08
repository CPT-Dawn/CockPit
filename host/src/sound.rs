//! The PC's default audio output through PipeWire (spec #52's sound deck): its name, volume and
//! mute, which the Host learns on change from one long-lived subscriber (`pactl subscribe`) and
//! reads and sets with WirePlumber's `wpctl`. Nothing polls a process at the beat.

use std::io::{self, BufRead, BufReader, Read};
use std::os::unix::process::CommandExt;
use std::process::{Command, Stdio};
use std::sync::{Mutex, mpsc};
use std::thread;
use std::time::Duration;

use serde::Serialize;

/// What `wpctl` calls the default output.
const DEFAULT_OUTPUT: &str = "@DEFAULT_AUDIO_SINK@";

/// The loudest the Host ever sets the output: 1 is 100 %.
const LOUDEST: f64 = 1.0;

/// How long one `wpctl` call may take before the Host gives up on it.
const CALL_TIMEOUT: Duration = Duration::from_secs(2);

/// How long the Host waits before starting a subscriber again after one ended.
const RESUBSCRIBE: Duration = Duration::from_secs(5);

/// The default output as a Snapshot carries it.
#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct Output {
    pub name: String,
    /// From 0 to 1; a level above 1 set on the PC shows as 1.
    pub volume: f64,
    pub muted: bool,
}

/// The default output as one read found it (None without one), numbered in the order the reads
/// ended, so of two reads made on different threads the later one tells.
#[derive(Debug, Default)]
pub struct Reading {
    pub output: Option<Output>,
    number: u64,
}

impl Reading {
    /// Whether this read ended after `other`.
    pub fn later_than(&self, other: &Reading) -> bool {
        self.number > other.number
    }
}

/// How many reads have ended; one read runs at a time.
static READS: Mutex<u64> = Mutex::new(0);

/// The PC's sound as a Snapshot carries it.
#[derive(Debug, Serialize)]
pub struct Sound<'a> {
    pub output: &'a Output,
}

/// Follows the default output on a thread of its own: reports a reading at once, and again each
/// time PipeWire says something about outputs changed, until `report` returns false. A burst of
/// changes, such as a drag on the PC's own slider, is read once it has been heard out.
pub fn watch(report: impl Fn(Reading) -> bool + Send + 'static) {
    thread::spawn(move || {
        let tell = &report;
        loop {
            let (heard, changes) = mpsc::channel();
            let subscriber = subscribe(heard);
            if !tell(read()) {
                return;
            }
            if subscriber.is_ok() {
                while changes.recv().is_ok() {
                    while changes.try_recv().is_ok() {}
                    if !tell(read()) {
                        return;
                    }
                }
                // The subscriber ended (PipeWire restarted, say): what it missed is read now.
                if !tell(read()) {
                    return;
                }
            }
            thread::sleep(RESUBSCRIBE);
        }
    });
}

/// Starts `pactl subscribe` and hands `heard` a note for each event about an output or the
/// server (where the default output is chosen), on a thread of its own that ends with it.
fn subscribe(heard: mpsc::Sender<()>) -> io::Result<()> {
    let mut command = Command::new("pactl");
    command
        .arg("subscribe")
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null());
    // The subscriber must not outlive the Host, however the Host ends: the kernel stops it.
    // SAFETY: the closure runs in the forked child before exec and only calls prctl, which is
    // async-signal-safe.
    unsafe {
        command.pre_exec(|| {
            if libc::prctl(libc::PR_SET_PDEATHSIG, libc::SIGTERM) == -1 {
                return Err(io::Error::last_os_error());
            }
            Ok(())
        });
    }
    let mut child = command.spawn()?;
    let stdout = child.stdout.take().expect("stdout is piped");
    thread::Builder::new()
        .spawn(move || {
            for line in BufReader::new(stdout).lines().map_while(Result::ok) {
                if about_outputs(&line) && heard.send(()).is_err() {
                    break;
                }
            }
            let _ = child.kill();
            let _ = child.wait();
        })
        .map(|_| ())
}

/// Whether a `pactl subscribe` line, such as "Event 'change' on sink #59", may change the
/// default output: an event on a sink, or on the server, which names the default.
fn about_outputs(line: &str) -> bool {
    line.contains(" on sink #") || line.contains(" on server")
}

/// Reads the default output now, after any read under way on another thread.
pub fn read() -> Reading {
    let mut reads = READS.lock().unwrap_or_else(|e| e.into_inner());
    let output = output();
    *reads += 1;
    Reading {
        output,
        number: *reads,
    }
}

/// The default output now; None without one, or when `wpctl` cannot say.
fn output() -> Option<Output> {
    let level = wpctl(&["get-volume", DEFAULT_OUTPUT]).ok()?;
    let (volume, muted) = level_of(&level)?;
    let details = wpctl(&["inspect", DEFAULT_OUTPUT]).ok()?;
    Some(Output {
        name: name_of(&details)?,
        volume,
        muted,
    })
}

/// Sets the default output's volume, never above 1, or says in a few words why it could not.
pub fn set_volume(level: f64) -> Result<(), String> {
    let level = level.clamp(0.0, LOUDEST);
    wpctl(&[
        "set-volume",
        "-l",
        &LOUDEST.to_string(),
        DEFAULT_OUTPUT,
        &level.to_string(),
    ])
    .map(|_| ())
    .map_err(|()| "cannot set the volume".to_string())
}

/// Mutes or unmutes the default output, or says in a few words why it could not.
pub fn set_muted(muted: bool) -> Result<(), String> {
    wpctl(&["set-mute", DEFAULT_OUTPUT, if muted { "1" } else { "0" }])
        .map(|_| ())
        .map_err(|()| "cannot mute the output".to_string())
}

/// The volume and mute in `wpctl get-volume`'s answer, such as "Volume: 0.40 [MUTED]".
fn level_of(answer: &str) -> Option<(f64, bool)> {
    let mut words = answer.trim().strip_prefix("Volume:")?.split_whitespace();
    let volume: f64 = words.next()?.parse().ok()?;
    if !volume.is_finite() || volume < 0.0 {
        return None;
    }
    let muted = words.any(|word| word == "[MUTED]");
    Some((volume.min(LOUDEST), muted))
}

/// The output's name from `wpctl inspect`: its short name (`node.nick`, such as "Headphones"),
/// else its description, else its node name.
fn name_of(details: &str) -> Option<String> {
    let property = |key: &str| {
        details.lines().find_map(|line| {
            let line = line.trim_start().trim_start_matches('*').trim_start();
            let value = line
                .strip_prefix(key)?
                .trim_start()
                .strip_prefix('=')?
                .trim();
            let value = value.strip_prefix('"')?.strip_suffix('"')?;
            (!value.trim().is_empty()).then(|| value.trim().to_string())
        })
    };
    ["node.nick", "node.description", "node.name"]
        .into_iter()
        .find_map(property)
}

/// Runs `wpctl` with `args` and returns what it printed; Err when it fails, or has not ended
/// within CALL_TIMEOUT, which ends it.
fn wpctl(args: &[&str]) -> Result<String, ()> {
    let mut child = Command::new("wpctl")
        .args(args)
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .spawn()
        .map_err(|_| ())?;
    let pid = libc::pid_t::try_from(child.id()).expect("pids fit in pid_t");
    let mut stdout = child.stdout.take().expect("stdout is piped");
    let (done, ended) = mpsc::channel();
    let watcher = thread::Builder::new().spawn(move || {
        let mut text = String::new();
        let read = stdout.read_to_string(&mut text).is_ok();
        let succeeded = child.wait().is_ok_and(|status| status.success());
        let _ = done.send((read && succeeded).then_some(text));
    });
    if watcher.is_err() {
        // SAFETY: kill and waitpid have no memory effects; the child is ours and not yet reaped.
        unsafe {
            libc::kill(pid, libc::SIGKILL);
            libc::waitpid(pid, std::ptr::null_mut(), 0);
        }
        return Err(());
    }
    match ended.recv_timeout(CALL_TIMEOUT) {
        Ok(text) => text.ok_or(()),
        Err(_) => {
            // The watcher reaps it once it has ended, so the pid is still the child's.
            // SAFETY: kill has no memory effects.
            unsafe { libc::kill(pid, libc::SIGKILL) };
            Err(())
        }
    }
}
