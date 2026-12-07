//! A fake adb server on a port of its own, which the Host finds through ANDROID_ADB_SERVER_PORT
//! as adb itself would. It speaks the part of adb's smart-socket protocol the Host dials the app
//! with: `host:transport:<serial>`, then `tcp:<port>`. Each link it opens goes to the test's
//! app, standing in for the app's end on the tablet. It reads the same device list as the fake
//! adb on PATH, and these files in that directory:
//! - `app-down`: the app is not listening, so `tcp:` fails as adb's does, with "closed";
//! - `dial-delay`: seconds to wait before answering `tcp:`;
//! - `transport-delay`: seconds to wait before answering `host:transport:`;
//! - `reverse-delay`: seconds to wait before answering `reverse:killforward:`;
//! - `transport-fails`: `host:transport:` fails, naming the device as adb does;
//! - `reverses`: the tablet's `adb reverse` listeners, one `tcp:<port>` a line. Like adbd's, one
//!   holds its port on the tablet, so a `tcp:` dial of that port reaches adbd, which hangs up at
//!   once, and never the app. `reverse:killforward:tcp:<port>` removes it as adbd does.

use std::fs;
use std::io::{Read, Write};
use std::net::{TcpListener, TcpStream};
use std::path::Path;
use std::sync::mpsc::{self, Receiver, Sender};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};

pub struct AdbServer {
    pub port: u16,
    /// The links the server opened to the app, oldest first.
    pub links: Arc<Mutex<Receiver<TcpStream>>>,
    /// Every request the server was sent, in order, with when it heard it.
    pub requests: Arc<Mutex<Vec<(Instant, String)>>>,
}

impl AdbServer {
    pub fn start(dir: &Path) -> AdbServer {
        let listener = TcpListener::bind(("127.0.0.1", 0)).unwrap();
        let port = listener.local_addr().unwrap().port();
        let (links, inbox) = mpsc::channel();
        let requests = Arc::new(Mutex::new(Vec::new()));
        let (dir, heard) = (dir.to_path_buf(), requests.clone());
        // Lives as long as the test process: a test never outlasts its rig by much.
        thread::spawn(move || {
            for stream in listener.incoming().flatten() {
                let (dir, heard, links) = (dir.clone(), heard.clone(), links.clone());
                thread::spawn(move || serve(stream, &dir, &heard, &links));
            }
        });
        AdbServer {
            port,
            links: Arc::new(Mutex::new(inbox)),
            requests,
        }
    }
}

fn serve(
    mut stream: TcpStream,
    dir: &Path,
    heard: &Mutex<Vec<(Instant, String)>>,
    links: &Sender<TcpStream>,
) {
    let Some(request) = read_request(&mut stream, heard) else {
        return;
    };
    let Some(serial) = request.strip_prefix("host:transport:") else {
        return fail(&mut stream, &format!("unknown host service {request}"));
    };
    pause(dir, "transport-delay");
    if dir.join("transport-fails").exists() || !ready(dir, serial) {
        return fail(&mut stream, &format!("device '{serial}' not found"));
    }
    stream.write_all(b"OKAY").unwrap();
    let Some(service) = read_request(&mut stream, heard) else {
        return;
    };
    if service.starts_with("tcp:") {
        pause(dir, "dial-delay");
    }
    if let Some(listener) = service.strip_prefix("reverse:killforward:") {
        pause(dir, "reverse-delay");
        // adbd opens the service, then answers the request itself.
        stream.write_all(b"OKAY").unwrap();
        let reverses = reverses(dir);
        if !reverses.iter().any(|r| r == listener) {
            return fail(&mut stream, &format!("listener '{listener}' not found"));
        }
        let left: String = reverses
            .iter()
            .filter(|r| *r != listener)
            .map(|r| format!("{r}\n"))
            .collect();
        fs::write(dir.join("reverses"), left).unwrap();
        let _ = stream.write_all(b"OKAY");
        return;
    }
    if !service.starts_with("tcp:") {
        return fail(&mut stream, &format!("unknown service {service}"));
    }
    if dir.join("app-down").exists() {
        return fail(&mut stream, "closed");
    }
    if reverses(dir).contains(&service) {
        // adbd's reverse listener holds the port: the stream opens, and ends at once.
        let _ = stream.write_all(b"OKAY");
        return;
    }
    // Like adb's, a server whose client has gone opens nothing on the tablet.
    if !waiting(&stream) {
        return;
    }
    if stream.write_all(b"OKAY").is_ok() {
        let _ = links.send(stream);
    }
}

/// True while the client still waits for its answer: it has neither hung up nor shut its end.
fn waiting(stream: &TcpStream) -> bool {
    stream.set_nonblocking(true).unwrap();
    let peeked = stream.peek(&mut [0u8; 1]);
    stream.set_nonblocking(false).unwrap();
    matches!(peeked, Err(e) if e.kind() == std::io::ErrorKind::WouldBlock)
}

/// Waits the seconds the file `name` holds, if it is there.
fn pause(dir: &Path, name: &str) {
    if let Ok(delay) = fs::read_to_string(dir.join(name)) {
        thread::sleep(Duration::from_secs_f64(delay.trim().parse().unwrap()));
    }
}

/// The tablet's `adb reverse` listeners, such as "tcp:47800".
fn reverses(dir: &Path) -> Vec<String> {
    fs::read_to_string(dir.join("reverses"))
        .unwrap_or_default()
        .lines()
        .map(String::from)
        .collect()
}

/// True when the fake device list shows `serial` in the `device` state.
fn ready(dir: &Path, serial: &str) -> bool {
    fs::read_to_string(dir.join("devices"))
        .unwrap_or_default()
        .lines()
        .any(|line| line.split('\t').collect::<Vec<_>>() == [serial, "device"])
}

/// One request: 4 hex digits of length, then the request itself.
fn read_request(stream: &mut TcpStream, heard: &Mutex<Vec<(Instant, String)>>) -> Option<String> {
    let mut header = [0u8; 4];
    // A Host that hangs up mid-request asks for nothing.
    stream.read_exact(&mut header).ok()?;
    let len = usize::from_str_radix(std::str::from_utf8(&header).unwrap(), 16)
        .unwrap_or_else(|_| panic!("bad length header {header:?}"));
    let mut body = vec![0u8; len];
    stream.read_exact(&mut body).ok()?;
    let request = String::from_utf8(body).unwrap();
    heard
        .lock()
        .unwrap()
        .push((Instant::now(), request.clone()));
    Some(request)
}

fn fail(stream: &mut TcpStream, message: &str) {
    let _ = write!(stream, "FAIL{:04x}{message}", message.len());
}
