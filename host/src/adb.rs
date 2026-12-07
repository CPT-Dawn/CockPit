//! The tablet's presence, from `adb track-devices`, and the Host's link to the app, dialled
//! through the adb server.

use std::io::{self, Read, Write};
use std::net::{Ipv4Addr, Ipv6Addr, SocketAddr, TcpStream};
use std::os::unix::process::CommandExt;
use std::process::{Command, Stdio};
use std::sync::Mutex;
use std::thread;
use std::time::{Duration, Instant};

const RETRY: Duration = Duration::from_secs(1);
/// The adb server's port when ANDROID_ADB_SERVER_PORT names none, as adb itself has it.
const DEFAULT_SERVER_PORT: u16 = 5037;
/// How long reaching the adb server, and each of its answers, may take.
const DIAL_TIMEOUT: Duration = Duration::from_secs(5);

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

/// Opens a stream to `port` on the tablet's loopback, where the app listens, through the adb
/// server, as `adb forward` does inside: `host:transport:<serial>` picks the tablet, then
/// `tcp:<port>` opens the stream, which the server then carries both ways. No listening socket
/// opens on the PC for it: the adb server's own port, there for any use of adb, is the only one.
/// The server is the one adb itself uses: on localhost, at ANDROID_ADB_SERVER_PORT or 5037.
pub fn dial(serial: &str, port: u16, call: &Call) -> Result<TcpStream, String> {
    call.start()?;
    let mut stream = transport(serial, call)?;
    request(&mut stream, &format!("tcp:{port}")).map_err(|e| mask(serial, e))?;
    // From here the stream is the app's: no read gives up, and the Host sets its own writes.
    stream
        .set_read_timeout(None)
        .map_err(|e| format!("cannot set up the app's link: {e}"))?;
    Ok(stream)
}

/// Removes a leftover `adb reverse` of `port` from the tablet: true when there was one. Hosts
/// before the dial set one up, and adbd's listener for it holds the app's port on the tablet,
/// so every dial would reach adbd, which hangs up at once, instead of the app.
/// Like a dial, it is called off with `call`, after which it asks the tablet nothing more.
pub fn clear_reverse(serial: &str, port: u16, call: &Call) -> Result<bool, String> {
    let mask = |e: String| mask(serial, e);
    let mut stream = transport(serial, call)?;
    // adbd answers twice: once it has opened the service, then for the removal itself.
    let service = format!("reverse:killforward:tcp:{port}");
    request(&mut stream, &service).map_err(mask)?;
    let mut status = [0u8; 4];
    stream
        .read_exact(&mut status)
        .map_err(|e| format!("the adb server did not answer reverse: {e}"))?;
    match &status {
        b"OKAY" => Ok(true),
        b"FAIL" => {
            let reason = read_message(&mut stream)
                .map_err(|e| format!("the adb server did not answer reverse: {e}"))?
                .unwrap_or_default();
            if reason.contains("not found") {
                Ok(false)
            } else {
                Err(mask(format!(
                    "the adb server refused reverse: {}",
                    reason.trim()
                )))
            }
        }
        _ => Err(format!(
            "the adb server answered reverse with {:?}",
            String::from_utf8_lossy(&status)
        )),
    }
}

/// adb names the device in its errors; the serial stays out of the journal.
fn mask(serial: &str, error: String) -> String {
    error.replace(serial, "<tablet>")
}

/// A link to the adb server that `call` holds, its reads and writes giving up after
/// DIAL_TIMEOUT, on which the server has picked the tablet: what follows goes to it.
fn transport(serial: &str, call: &Call) -> Result<TcpStream, String> {
    let server = std::env::var("ANDROID_ADB_SERVER_PORT")
        .ok()
        .and_then(|p| p.parse().ok())
        .unwrap_or(DEFAULT_SERVER_PORT);
    let mut stream = connect(server).map_err(|e| format!("cannot reach the adb server: {e}"))?;
    call.hold(&stream)?;
    let setup = (|| {
        stream.set_read_timeout(Some(DIAL_TIMEOUT))?;
        stream.set_write_timeout(Some(DIAL_TIMEOUT))?;
        io::Result::Ok(())
    })();
    setup.map_err(|e| format!("cannot set up the adb server's link: {e}"))?;
    request(&mut stream, &format!("host:transport:{serial}")).map_err(|e| mask(serial, e))?;
    Ok(stream)
}

/// A dial the Host can call off from another thread, at any point: before it reaches the adb
/// server, while it waits on the server, or once it has opened the link and the Host has not yet
/// taken it in. Calling it off shuts the dial's stream, so the server opens nothing on the tablet,
/// or closes what it opened.
#[derive(Default)]
pub struct Call {
    state: Mutex<CallState>,
}

#[derive(Default)]
struct CallState {
    off: bool,
    /// When the dial itself started, once any look for a reverse was over.
    started: Option<Instant>,
    /// A handle on the dial's stream: shutting it shuts the stream for every handle.
    stream: Option<TcpStream>,
}

impl Call {
    /// Calls the dial off; returns when the dial itself started, if it had.
    pub fn call_off(&self) -> Option<Instant> {
        let mut state = self.state.lock().unwrap_or_else(|e| e.into_inner());
        state.off = true;
        if let Some(stream) = state.stream.take() {
            let _ = stream.shutdown(std::net::Shutdown::Both);
        }
        state.started
    }

    /// When the dial itself started, if it has.
    pub fn started(&self) -> Option<Instant> {
        self.state.lock().unwrap_or_else(|e| e.into_inner()).started
    }

    /// Notes that the dial itself starts now; an error once called off, so a dial the Host no
    /// longer counts on never starts.
    fn start(&self) -> Result<(), String> {
        let mut state = self.state.lock().unwrap_or_else(|e| e.into_inner());
        if state.off {
            return Err("the dial was called off".into());
        }
        state.started = Some(Instant::now());
        Ok(())
    }

    /// Keeps a handle on `stream`, the dial's link to the adb server; an error once called off.
    fn hold(&self, stream: &TcpStream) -> Result<(), String> {
        let mut state = self.state.lock().unwrap_or_else(|e| e.into_inner());
        if state.off {
            return Err("the dial was called off".into());
        }
        let handle = stream
            .try_clone()
            .map_err(|e| format!("cannot keep a handle on the dial: {e}"))?;
        state.stream = Some(handle);
        Ok(())
    }
}

/// The adb server on localhost: IPv4 first, as adb itself tries.
fn connect(port: u16) -> io::Result<TcpStream> {
    let v4 = SocketAddr::from((Ipv4Addr::LOCALHOST, port));
    TcpStream::connect_timeout(&v4, DIAL_TIMEOUT).or_else(|e| {
        let v6 = SocketAddr::from((Ipv6Addr::LOCALHOST, port));
        TcpStream::connect_timeout(&v6, DIAL_TIMEOUT).map_err(|_| e)
    })
}

/// Sends one request of adb's smart-socket protocol (4 hex digits of length, then the request)
/// and reads the server's answer: OKAY, or FAIL and its reason.
fn request(stream: &mut TcpStream, request: &str) -> Result<(), String> {
    let service = request.split(':').next().unwrap_or(request);
    let failed = |e: io::Error| format!("the adb server did not answer {service}: {e}");
    stream
        .write_all(format!("{:04x}{request}", request.len()).as_bytes())
        .map_err(failed)?;
    let mut status = [0u8; 4];
    stream.read_exact(&mut status).map_err(failed)?;
    match &status {
        b"OKAY" => Ok(()),
        b"FAIL" => {
            let reason = read_message(stream).map_err(failed)?.unwrap_or_default();
            Err(format!(
                "the adb server refused {service}: {}",
                reason.trim()
            ))
        }
        _ => Err(format!(
            "the adb server answered {service} with {:?}",
            String::from_utf8_lossy(&status)
        )),
    }
}
