//! The bar feed: `factory cockpit --json`, which the Host runs at most every 30 s and relays as
//! the factory wrote it. The factory stays the only measurer of its own data (ADR 0001).

use std::io::Read;
use std::os::unix::process::CommandExt;
use std::process::{Command, Stdio};
use std::sync::mpsc;
use std::thread;
use std::time::{Duration, Instant};

use serde_json::value::RawValue;

/// The bar feed's own cadence: the Host never starts a run sooner than this after the last.
pub const INTERVAL: Duration = Duration::from_secs(30);

/// One run of `factory cockpit --json`, and when it started: no sooner than the factory did.
pub fn run(timeout: Duration) -> (Instant, Result<Box<RawValue>, String>) {
    let mut started = Instant::now();
    let result = run_once(timeout, &mut started);
    (started, result)
}

/// Runs `factory cockpit --json`, ended after `timeout` unless it has exited and closed its output
/// by then; sets `started` once the factory has started. Ok holds the document with only the whitespace between its tokens taken out,
/// so it fits on one Snapshot line; anything that is not a JSON object is an error.
fn run_once(timeout: Duration, started: &mut Instant) -> Result<Box<RawValue>, String> {
    let mut command = Command::new("factory");
    command
        .args(["cockpit", "--json"])
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        // Its own process group, so a timeout ends whatever it started too.
        .process_group(0);
    let mut child = command
        .spawn()
        .map_err(|e| format!("cannot run factory cockpit: {e}"))?;
    *started = Instant::now();
    let deadline = *started + timeout;
    let pid = libc::pid_t::try_from(child.id()).expect("pids fit in pid_t");
    let mut stdout = child.stdout.take().expect("stdout is piped");
    let (read, output) = mpsc::channel();
    let (done, exited) = mpsc::channel();
    let started_threads = thread::Builder::new()
        .spawn(move || {
            let mut bytes = Vec::new();
            let _ = read.send(stdout.read_to_end(&mut bytes).map(|_| bytes));
        })
        .and_then(|_| {
            thread::Builder::new().spawn(move || {
                let _ = done.send(child.wait());
            })
        });
    if let Err(e) = started_threads {
        // Without its threads the run cannot be watched: end it, and reap it.
        // SAFETY: kill and waitpid have no memory effects; a negative pid names the run's group.
        unsafe {
            libc::kill(-pid, libc::SIGKILL);
            libc::waitpid(pid, std::ptr::null_mut(), 0);
        }
        return Err(format!("cannot watch factory cockpit: {e}"));
    }
    // Both by the deadline: a process the run left behind can hold its output open.
    let (Some(status), Some(bytes)) = (
        exited.recv_timeout(left(deadline)).ok(),
        output.recv_timeout(left(deadline)).ok(),
    ) else {
        // SAFETY: kill has no memory effects; a negative pid names the run's process group.
        unsafe { libc::kill(-pid, libc::SIGKILL) };
        return Err(format!(
            "factory cockpit took longer than {} s",
            timeout.as_secs()
        ));
    };
    let status = status.map_err(|e| format!("factory cockpit: {e}"))?;
    if !status.success() {
        return Err(format!("factory cockpit ended with {status}"));
    }
    let bytes = bytes.map_err(|e| format!("cannot read factory cockpit's output: {e}"))?;
    let text = String::from_utf8(bytes).map_err(|_| "factory cockpit printed no UTF-8 text")?;
    // Checked as raw JSON, not read into numbers, so a number no f64 holds is relayed too.
    let raw: &RawValue =
        serde_json::from_str(&text).map_err(|e| format!("factory cockpit printed no JSON: {e}"))?;
    if !raw.get().starts_with('{') {
        return Err("factory cockpit printed JSON that is not a feed".into());
    }
    RawValue::from_string(compact(raw.get())).map_err(|e| format!("factory cockpit: {e}"))
}

fn left(deadline: Instant) -> Duration {
    deadline.saturating_duration_since(Instant::now())
}

/// Valid JSON without the whitespace between tokens; strings, numbers and order stay as written.
fn compact(json: &str) -> String {
    let mut out = String::with_capacity(json.len());
    let (mut in_string, mut escaped) = (false, false);
    for c in json.chars() {
        if in_string {
            out.push(c);
            if escaped {
                escaped = false;
            } else if c == '\\' {
                escaped = true;
            } else if c == '"' {
                in_string = false;
            }
        } else if !matches!(c, ' ' | '\t' | '\n' | '\r') {
            in_string = c == '"';
            out.push(c);
        }
    }
    out
}
