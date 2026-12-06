//! The tablet's presence, from `adb track-devices`, and the `adb reverse` tunnel.

use std::io::{self, Read};
use std::os::unix::process::CommandExt;
use std::process::{Command, Stdio};
use std::thread;
use std::time::Duration;

use crate::config::TABLET_PORT;

const RETRY: Duration = Duration::from_secs(1);

/// Watches the adb server's device list for `serial` and calls `report` with `true` when it
/// becomes ready and `false` when it goes, on its own thread, until `report` returns false.
/// The list streams from one long-lived `adb track-devices`, so nothing is polled.
pub fn track(serial: String, report: impl Fn(bool) -> bool + Send + 'static) {
    thread::spawn(move || {
        loop {
            let mut present = false;
            let outcome = track_once(&serial, &mut |now| {
                if now != present {
                    present = now;
                    return report(now);
                }
                true
            });
            if present && !report(false) {
                return;
            }
            match outcome {
                Ok(true) => eprintln!("cockpit-host: adb track-devices ended; starting it again"),
                Ok(false) => return,
                Err(e) => {
                    eprintln!("cockpit-host: adb track-devices failed: {e}; starting it again")
                }
            }
            thread::sleep(RETRY);
        }
    });
}

/// Runs one `adb track-devices` until it ends. Returns Ok(false) once `on_list` asks to stop.
fn track_once(serial: &str, on_list: &mut dyn FnMut(bool) -> bool) -> io::Result<bool> {
    let mut command = Command::new("adb");
    command
        .arg("track-devices")
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null());
    // The tracker must not outlive the Host, however the Host ends: the kernel stops it.
    // If the Host died before the signal was armed, the child has a new parent (init or a
    // subreaper such as the systemd user manager), so compare with the Host's own pid.
    let host_pid = libc::pid_t::try_from(std::process::id()).expect("pids fit in pid_t");
    // SAFETY: the closure runs in the forked child before exec and only calls prctl and
    // getppid, which are async-signal-safe.
    unsafe {
        command.pre_exec(move || {
            if libc::prctl(libc::PR_SET_PDEATHSIG, libc::SIGTERM) == -1 {
                return Err(io::Error::last_os_error());
            }
            if libc::getppid() != host_pid {
                return Err(io::Error::other("the Host ended before adb started"));
            }
            Ok(())
        });
    }
    let mut child = command.spawn()?;
    let mut stdout = child.stdout.take().expect("stdout is piped");
    let result = (|| loop {
        let Some(list) = read_message(&mut stdout)? else {
            return Ok(true);
        };
        if !on_list(lists_ready(&list, serial)) {
            return Ok(false);
        }
    })();
    let _ = child.kill();
    let _ = child.wait();
    result
}

/// One message of adb's device-tracking stream: 4 hex digits of length, then the whole list.
fn read_message(input: &mut impl Read) -> io::Result<Option<String>> {
    let mut header = [0u8; 4];
    match input.read_exact(&mut header) {
        Ok(()) => {}
        Err(e) if e.kind() == io::ErrorKind::UnexpectedEof => return Ok(None),
        Err(e) => return Err(e),
    }
    let len = std::str::from_utf8(&header)
        .ok()
        .and_then(|h| usize::from_str_radix(h, 16).ok())
        .ok_or_else(|| {
            io::Error::new(
                io::ErrorKind::InvalidData,
                format!("bad length header {header:?}"),
            )
        })?;
    let mut body = vec![0u8; len];
    input.read_exact(&mut body)?;
    Ok(Some(String::from_utf8_lossy(&body).into_owned()))
}

/// True when the list shows `serial` in the `device` state, the one that takes commands.
fn lists_ready(list: &str, serial: &str) -> bool {
    list.lines().any(|line| {
        let mut fields = line.split_whitespace();
        fields.next() == Some(serial) && fields.next() == Some("device")
    })
}

/// Points the tablet's app port at the Host's port. Re-running it replaces the old tunnel.
pub fn reverse(serial: &str, host_port: u16) -> Result<(), String> {
    let output = Command::new("adb")
        .args([
            "-s",
            serial,
            "reverse",
            &format!("tcp:{TABLET_PORT}"),
            &format!("tcp:{host_port}"),
        ])
        .stdin(Stdio::null())
        .output()
        .map_err(|e| format!("cannot run adb: {e}"))?;
    if output.status.success() {
        Ok(())
    } else {
        // adb names the device in its errors; the serial stays out of the journal.
        let stderr = String::from_utf8_lossy(&output.stderr).replace(serial, "<tablet>");
        Err(format!(
            "adb reverse exited with {}: {}",
            output.status,
            stderr.trim()
        ))
    }
}
