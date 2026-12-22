//! The PC's sound through PipeWire (spec #52's sound deck): the default output's name, volume and
//! mute, which the Host reads and sets with WirePlumber's `wpctl`, and the mic (every capture
//! source's mute, and whether any app records), which it reads and sets with `pactl`. It learns of
//! a change from one long-lived subscriber (`pactl subscribe`). Nothing polls a process at the beat.

use std::io::{self, BufRead, BufReader, Read};
use std::os::unix::process::CommandExt;
use std::process::{Child, Command, Stdio};
use std::sync::Mutex;
use std::sync::mpsc::{self, RecvTimeoutError};
use std::thread;
use std::time::{Duration, Instant};

use serde::Serialize;

/// What `wpctl` calls the default output.
const DEFAULT_OUTPUT: &str = "@DEFAULT_AUDIO_SINK@";

/// The loudest the Host ever sets the output: 1 is 100 %.
const LOUDEST: f64 = 1.0;

/// How long one `wpctl` or `pactl info` call may take before the Host gives up on it.
const CALL_TIMEOUT: Duration = Duration::from_secs(2);

/// How often the Host looks whether such a call has ended.
const CALL_POLL: Duration = Duration::from_millis(5);

/// How often the Host asks a new subscriber whether it hears PipeWire yet.
const PROBE_EVERY: Duration = Duration::from_millis(250);

/// How long a new subscriber may take to hear PipeWire before the Host gives up on it.
const HEAR_WITHIN: Duration = Duration::from_secs(5);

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

/// The mic as a Snapshot carries it: every capture source at once.
#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct Mic {
    /// True only while every capture source is muted.
    pub muted: bool,
    /// True while any app records from a capture source, muted or not.
    pub recording: bool,
}

/// The default output and the mic as one read found them (None without one), numbered in the
/// order the reads ended, so of two reads made on different threads the later one tells.
#[derive(Debug, Default)]
pub struct Reading {
    pub output: Option<Output>,
    pub mic: Option<Mic>,
    /// The source that carries what the default output plays, for the Pulse: its monitor, never a
    /// mic. None without an output.
    pub monitor: Option<String>,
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

/// The PC's sound as a Snapshot carries it; None when it has no output, mic or camera.
#[derive(Debug, Serialize)]
pub struct Sound<'a> {
    #[serde(skip_serializing_if = "Option::is_none")]
    output: Option<&'a Output>,
    #[serde(skip_serializing_if = "Option::is_none")]
    mic: Option<&'a Mic>,
    #[serde(skip_serializing_if = "Option::is_none")]
    camera: Option<crate::camera::State>,
}

impl<'a> Sound<'a> {
    pub fn of(reading: &'a Reading, camera: Option<crate::camera::State>) -> Option<Sound<'a>> {
        (reading.output.is_some() || reading.mic.is_some() || camera.is_some()).then_some(Sound {
            output: reading.output.as_ref(),
            mic: reading.mic.as_ref(),
            camera,
        })
    }
}

/// Follows the default output and the mic on a thread of its own: reports a reading once its
/// subscriber hears PipeWire, and again each time PipeWire says something about them changed, until
/// `report` returns false. A burst of changes, such as a drag on the PC's own slider, is read once
/// it has been heard out.
pub fn watch(report: impl Fn(Reading) -> bool + Send + 'static) {
    thread::spawn(move || {
        loop {
            if let Ok(mut subscriber) = Subscriber::start() {
                let heard = subscriber.follow(&report);
                let _ = subscriber.child.kill();
                let _ = subscriber.child.wait();
                if heard.is_err() {
                    return;
                }
            }
            // No subscriber, or it ended (PipeWire restarted, say): what it missed is read now.
            if !report(read()) {
                return;
            }
            thread::sleep(RESUBSCRIBE);
        }
    });
}

/// A running `pactl subscribe`, owned and reaped by the watcher's thread.
struct Subscriber {
    child: Child,
    /// A note for each line it prints: true for one about an output or the server (where the
    /// default output is chosen); disconnected once it has ended.
    lines: mpsc::Receiver<bool>,
}

impl Subscriber {
    fn start() -> io::Result<Subscriber> {
        let mut command = Command::new("pactl");
        command
            .arg("subscribe")
            .env("LC_ALL", "C")
            .stdin(Stdio::null())
            .stdout(Stdio::piped())
            .stderr(Stdio::null());
        // The subscriber must not outlive the Host, however the Host ends: the kernel stops it.
        // SAFETY: the closure runs in the forked child before exec and only calls prctl, which
        // is async-signal-safe.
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
        let (heard, lines) = mpsc::channel();
        let reader = thread::Builder::new().spawn(move || {
            for line in BufReader::new(stdout).lines().map_while(Result::ok) {
                if heard.send(about_sound(&line)).is_err() {
                    break;
                }
            }
        });
        if let Err(e) = reader {
            let _ = child.kill();
            let _ = child.wait();
            return Err(e);
        }
        Ok(Subscriber { child, lines })
    }

    /// Reports the output once the subscriber hears PipeWire, then on each change it hears, until
    /// it ends (Ok) or `report` returns false (Err). The subscriber never says when it starts
    /// hearing, so the Host asks: each `pactl info` it runs is a client coming and going, which a
    /// subscriber that hears prints. Only then is the output read, so no change can fall between
    /// that read and the first one heard. One still deaf after HEAR_WITHIN is given up on.
    fn follow(&mut self, report: &impl Fn(Reading) -> bool) -> Result<(), ()> {
        let deadline = Instant::now() + HEAR_WITHIN;
        loop {
            let left = deadline.saturating_duration_since(Instant::now());
            if left.is_zero() {
                return Ok(());
            }
            let _ = run("pactl", &["info"]);
            match self.lines.recv_timeout(PROBE_EVERY.min(left)) {
                Ok(_) => break,
                Err(RecvTimeoutError::Timeout) => {}
                Err(RecvTimeoutError::Disconnected) => return Ok(()),
            }
        }
        loop {
            while self.lines.try_recv().is_ok() {}
            if !report(read()) {
                return Err(());
            }
            // Clients coming and going, our own `wpctl` calls among them, change no output.
            loop {
                match self.lines.recv() {
                    Ok(true) => break,
                    Ok(false) => {}
                    Err(_) => return Ok(()),
                }
            }
        }
    }
}

/// Whether a `pactl subscribe` line, such as "Event 'change' on sink #59", may change the
/// default output or the mic: an event on a sink, on the server (which names the default), on a
/// source (a mute) or on a source output (an app starting or stopping to record).
fn about_sound(line: &str) -> bool {
    [
        " on sink #",
        " on server",
        " on source #",
        " on source-output #",
    ]
    .iter()
    .any(|about| line.contains(about))
}

/// Reads the default output and the mic now, after any read under way on another thread.
pub fn read() -> Reading {
    let mut reads = READS.lock().unwrap_or_else(|e| e.into_inner());
    let (output, monitor) = output().unzip();
    let mic = mic();
    *reads += 1;
    Reading {
        output,
        mic,
        monitor: monitor.flatten(),
        number: *reads,
    }
}

/// The mic now: whether every capture source is muted, and whether any app records from one.
/// None without a capture source, or when `pactl` cannot say.
fn mic() -> Option<Mic> {
    let sources = capture_sources()?;
    if sources.is_empty() {
        return None;
    }
    let mut muted = true;
    for (_, name) in &sources {
        muted &= mute_of(&pactl(&["get-source-mute", name]).ok()?)?;
    }
    // `pactl list short source-outputs`: a line per stream that records, "<index>\t<source>\t…".
    let streams = pactl(&["list", "short", "source-outputs"]).ok()?;
    let recording = streams
        .lines()
        .filter_map(|line| line.split('\t').nth(1)?.trim().parse::<u32>().ok())
        .any(|source| sources.iter().any(|(index, _)| *index == source));
    Some(Mic { muted, recording })
}

/// The PC's capture sources, each its index and name, from `pactl list short sources`
/// ("<index>\t<name>\t…"): every source but an output's monitor, whose name ends in `.monitor`
/// and which hears the PC, not the owner. None when `pactl` cannot say.
fn capture_sources() -> Option<Vec<(u32, String)>> {
    let list = pactl(&["list", "short", "sources"]).ok()?;
    Some(
        list.lines()
            .filter_map(|line| {
                let mut fields = line.split('\t');
                let index = fields.next()?.trim().parse().ok()?;
                let name = fields.next()?.trim();
                (!name.is_empty() && !name.ends_with(".monitor")).then(|| (index, name.to_string()))
            })
            .collect(),
    )
}

/// The mute in `pactl get-source-mute`'s answer, "Mute: yes" or "Mute: no".
fn mute_of(answer: &str) -> Option<bool> {
    match answer.trim().strip_prefix("Mute:")?.trim() {
        "yes" => Some(true),
        "no" => Some(false),
        _ => None,
    }
}

/// Mutes or unmutes every capture source, or says in a few words why it could not. It tries
/// every one, so a source that fails leaves no other unset.
pub fn set_mic_muted(muted: bool) -> Result<(), String> {
    let failed = || {
        if muted {
            "cannot mute the mic"
        } else {
            "cannot unmute the mic"
        }
        .to_string()
    };
    let sources = capture_sources().ok_or_else(failed)?;
    if sources.is_empty() {
        return Err("no mic".to_string());
    }
    let flag = if muted { "1" } else { "0" };
    let mut result = Ok(());
    for (_, name) in &sources {
        if pactl(&["set-source-mute", name, flag]).is_err() {
            result = Err(failed());
        }
    }
    result
}

/// The default output now, and its monitor's name; None without one, or when `wpctl` cannot say.
/// Its name, volume and mute all come from one node: the default as `inspect` found it, by its id,
/// even when the default changes between the two calls (which itself brings another read).
fn output() -> Option<(Output, Option<String>)> {
    let details = wpctl(&["inspect", DEFAULT_OUTPUT]).ok()?;
    let id = id_of(&details)?;
    let level = wpctl(&["get-volume", &id.to_string()]).ok()?;
    let (volume, muted) = level_of(&level)?;
    let output = Output {
        name: name_of(&details)?,
        volume,
        muted,
    };
    // PipeWire's Pulse server names an output's monitor after its node.
    let monitor = property(&details, "node.name").map(|node| format!("{node}.monitor"));
    Some((output, monitor))
}

/// What a sound Command sets, which the reading after it must show.
#[derive(Clone, Copy, Debug)]
pub enum Part {
    Output,
    Mic,
}

impl Part {
    /// Ok when `reading` shows this part, so a Snapshot made from it shows the Command done or not.
    pub fn shown_in(self, reading: &Reading) -> Result<(), String> {
        match self {
            Part::Output if reading.output.is_none() => Err("cannot read the output".to_string()),
            Part::Mic if reading.mic.is_none() => Err("cannot read the mic".to_string()),
            _ => Ok(()),
        }
    }
}

/// Sets `part` with `set`, then reads the sound again, so the Snapshot that answers shows it as
/// the Command left it: Ok only when both worked.
pub fn set_and_read(
    part: Part,
    set: impl FnOnce() -> Result<(), String>,
) -> (Result<(), String>, Reading) {
    let result = set();
    let reading = read();
    let result = result.and_then(|()| part.shown_in(&reading));
    (result, reading)
}

/// The node id at the head of `wpctl inspect`'s answer, such as "id 59, type PipeWire:Interface:Node".
fn id_of(details: &str) -> Option<u32> {
    details
        .lines()
        .next()?
        .strip_prefix("id ")?
        .split(',')
        .next()?
        .trim()
        .parse()
        .ok()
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
    ["node.nick", "node.description", "node.name"]
        .into_iter()
        .find_map(|key| property(details, key))
}

/// The property `key` in `wpctl inspect`'s answer; None when it is missing or blank.
fn property(details: &str, key: &str) -> Option<String> {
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
}

/// Runs `wpctl` with `args` and returns what it printed; Err when it fails, or has not ended
/// within CALL_TIMEOUT, which ends it.
fn wpctl(args: &[&str]) -> Result<String, ()> {
    run("wpctl", args)
}

/// Runs `pactl` with `args` as `run` does.
fn pactl(args: &[&str]) -> Result<String, ()> {
    run("pactl", args)
}

/// Runs `program` with `args` in the C locale, whose numbers and "yes" and "no" the Host reads,
/// and returns what it printed; Err when it fails, or has not ended within CALL_TIMEOUT, which ends it.
fn run(program: &str, args: &[&str]) -> Result<String, ()> {
    let mut child = Command::new(program)
        .args(args)
        .env("LC_ALL", "C")
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .spawn()
        .map_err(|_| ())?;
    let mut stdout = child.stdout.take().expect("stdout is piped");
    let (done, printed) = mpsc::channel();
    let reader = thread::Builder::new().spawn(move || {
        let mut text = String::new();
        let _ = done.send(stdout.read_to_string(&mut text).map(|_| text));
    });
    // The child stays this thread's to reap, so a kill never reaches a process that took its pid.
    let deadline = Instant::now() + CALL_TIMEOUT;
    let status = loop {
        match child.try_wait() {
            Ok(Some(status)) if reader.is_ok() => break status,
            Ok(None) if reader.is_ok() && Instant::now() < deadline => thread::sleep(CALL_POLL),
            _ => {
                let _ = child.kill();
                let _ = child.wait();
                return Err(());
            }
        }
    };
    let left = deadline.saturating_duration_since(Instant::now());
    match printed.recv_timeout(left) {
        Ok(Ok(text)) if status.success() => Ok(text),
        _ => Err(()),
    }
}
