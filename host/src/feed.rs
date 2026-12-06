//! The bar feed: `factory bar --json`, which the Host runs at most every 30 s and relays as
//! the factory wrote it. The factory stays the only measurer of its own data (ADR 0001).

use std::io::Read;
use std::os::unix::process::CommandExt;
use std::process::{Command, Stdio};
use std::sync::mpsc::{self, RecvTimeoutError};
use std::thread;
use std::time::Duration;

use serde_json::value::RawValue;

/// The bar feed's own cadence: the Host never starts a run sooner than this after the last.
pub const INTERVAL: Duration = Duration::from_secs(30);

/// One run of `factory bar --json`, ended after `timeout`. Ok holds the document with only the
/// whitespace between its tokens taken out, so it fits on one Snapshot line; anything that is
/// not a JSON object is an error.
pub fn run(timeout: Duration) -> Result<Box<RawValue>, String> {
    let mut command = Command::new("factory");
    command
        .args(["bar", "--json"])
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        // Its own process group, so a timeout ends whatever it started too.
        .process_group(0);
    let mut child = command
        .spawn()
        .map_err(|e| format!("cannot run factory bar: {e}"))?;
    let pid = libc::pid_t::try_from(child.id()).expect("pids fit in pid_t");
    let mut stdout = child.stdout.take().expect("stdout is piped");
    let output = thread::spawn(move || {
        let mut bytes = Vec::new();
        stdout.read_to_end(&mut bytes).map(|_| bytes)
    });
    let (done, exited) = mpsc::channel();
    thread::spawn(move || {
        let _ = done.send(child.wait());
    });
    let status = match exited.recv_timeout(timeout) {
        Ok(status) => status,
        Err(RecvTimeoutError::Timeout) => {
            // SAFETY: kill has no memory effects; a negative pid names the run's process group.
            unsafe { libc::kill(-pid, libc::SIGKILL) };
            let _ = exited.recv();
            return Err(format!(
                "factory bar took longer than {} s",
                timeout.as_secs()
            ));
        }
        Err(RecvTimeoutError::Disconnected) => return Err("lost factory bar's exit".into()),
    }
    .map_err(|e| format!("factory bar: {e}"))?;
    if !status.success() {
        return Err(format!("factory bar ended with {status}"));
    }
    let bytes = output
        .join()
        .map_err(|_| "reading factory bar's output panicked".to_string())?
        .map_err(|e| format!("cannot read factory bar's output: {e}"))?;
    let text = String::from_utf8(bytes).map_err(|_| "factory bar printed no UTF-8 text")?;
    match serde_json::from_str::<serde_json::Value>(&text) {
        Ok(serde_json::Value::Object(_)) => {}
        Ok(_) => return Err("factory bar printed JSON that is not a feed".into()),
        Err(e) => return Err(format!("factory bar printed no JSON: {e}")),
    }
    RawValue::from_string(compact(&text)).map_err(|e| format!("factory bar: {e}"))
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
