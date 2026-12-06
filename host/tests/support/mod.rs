//! A rig that runs the built Host against a fake /proc tree and a fake adb on PATH.
#![allow(dead_code)]

use std::fs;
use std::io::{BufRead, BufReader, ErrorKind};
use std::net::TcpStream;
use std::path::{Path, PathBuf};
use std::process::{Child, Command, Stdio};
use std::sync::mpsc::{self, Receiver};
use std::thread;
use std::time::{Duration, Instant};

use serde_json::Value;
use tempfile::TempDir;

pub const SERIAL: &str = "FAKE-TABLET-0001";
pub const LAB_PHONE: &str = "FAKE-LAB-PHONE-0042";
/// The port the app listens on inside the tablet; the contract fixes it.
pub const TABLET_PORT: u16 = 47800;

pub const MEMINFO: &str = "MemTotal:       32565920 kB\nMemFree:         1048576 kB\nMemAvailable:   12300000 kB\nBuffers:          204800 kB\nCached:          8000000 kB\n";
pub const STAT_A: &str =
    "cpu  1000 0 500 8000 500 0 0 0 0 0\ncpu0 1000 0 500 8000 500 0 0 0 0 0\nintr 1\nctxt 2\n";
/// 200 jiffies after STAT_A, 50 of them idle: 75 % load.
pub const STAT_B: &str =
    "cpu  1100 0 550 8020 530 0 0 0 0 0\ncpu0 1100 0 550 8020 530 0 0 0 0 0\nintr 1\nctxt 2\n";

pub struct Rig {
    pub dir: TempDir,
}

impl Rig {
    pub fn new() -> Rig {
        let dir = tempfile::tempdir().unwrap();
        let rig = Rig { dir };
        fs::create_dir_all(rig.root().join("proc")).unwrap();
        fs::create_dir_all(rig.adb_dir()).unwrap();
        fs::create_dir_all(rig.bin()).unwrap();
        rig.write_proc("stat", STAT_A);
        rig.write_proc("meminfo", MEMINFO);
        let fake = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/support/fake-adb");
        fs::copy(fake, rig.bin().join("adb")).unwrap();
        rig.set_devices(&[]);
        rig.write_config(&format!(
            "serial = \"{SERIAL}\"\nport = 0\nroot = \"{}\"\n",
            rig.root().display()
        ));
        rig
    }

    pub fn root(&self) -> PathBuf {
        self.dir.path().join("root")
    }
    pub fn bin(&self) -> PathBuf {
        self.dir.path().join("bin")
    }
    pub fn adb_dir(&self) -> PathBuf {
        self.dir.path().join("adb")
    }
    pub fn config(&self) -> PathBuf {
        self.dir.path().join("host.toml")
    }

    pub fn write_config(&self, text: &str) {
        fs::write(self.config(), text).unwrap();
    }

    pub fn write_proc(&self, name: &str, text: &str) {
        let tmp = self.root().join("proc").join(format!(".{name}.tmp"));
        fs::write(&tmp, text).unwrap();
        fs::rename(tmp, self.root().join("proc").join(name)).unwrap();
    }

    /// Replaces what the fake adb server lists, as (serial, state) pairs.
    pub fn set_devices(&self, devices: &[(&str, &str)]) {
        let text: Vec<String> = devices.iter().map(|(s, st)| format!("{s}\t{st}")).collect();
        let tmp = self.adb_dir().join(".devices.tmp");
        fs::write(&tmp, text.join("\n")).unwrap();
        fs::rename(tmp, self.adb_dir().join("devices")).unwrap();
    }

    pub fn tablet_present(&self) {
        self.set_devices(&[(SERIAL, "device")]);
    }
    pub fn tablet_absent(&self) {
        self.set_devices(&[]);
    }

    /// Every adb call the Host made, one line of arguments each.
    pub fn adb_calls(&self) -> Vec<String> {
        fs::read_to_string(self.adb_dir().join("calls"))
            .unwrap_or_default()
            .lines()
            .map(String::from)
            .collect()
    }

    pub fn reverse_calls(&self) -> Vec<String> {
        self.adb_calls()
            .into_iter()
            .filter(|c| c.contains("reverse"))
            .collect()
    }

    /// The Host with its config named on the command line.
    pub fn command(&self) -> Command {
        let mut cmd = self.bare_command();
        cmd.arg("--config").arg(self.config());
        cmd
    }

    /// The Host with no arguments, in a clean environment whose HOME is the rig's directory.
    pub fn bare_command(&self) -> Command {
        let mut cmd = Command::new(env!("CARGO_BIN_EXE_cockpit-host"));
        cmd.env_clear()
            .env("PATH", format!("{}:/usr/bin:/bin", self.bin().display()))
            .env("HOME", self.dir.path())
            .env("FAKE_ADB_DIR", self.adb_dir())
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::piped());
        cmd
    }

    pub fn start(&self) -> Host {
        self.spawn(self.command())
    }

    /// Starts the Host and waits until it listens.
    pub fn spawn(&self, mut cmd: Command) -> Host {
        let mut child = cmd.spawn().unwrap();
        let (tx, rx) = mpsc::channel();
        let stderr = child.stderr.take().unwrap();
        thread::spawn(move || {
            for line in BufReader::new(stderr).lines().map_while(Result::ok) {
                if tx.send(line).is_err() {
                    break;
                }
            }
        });
        let mut host = Host {
            child,
            log: rx,
            seen: Vec::new(),
            port: 0,
        };
        let line = host.wait_log("listening on 127.0.0.1:");
        host.port = line.rsplit(':').next().unwrap().trim().parse().unwrap();
        host
    }

    /// Waits until the Host has asked adb to reverse the tablet's port `count` times.
    /// The pid of the fake `adb track-devices` the Host started, once it has started one.
    pub fn tracker_pid(&self) -> u32 {
        let deadline = Instant::now() + Duration::from_secs(10);
        loop {
            let text = fs::read_to_string(self.adb_dir().join("track-pid")).unwrap_or_default();
            if let Ok(pid) = text.trim().parse() {
                return pid;
            }
            assert!(
                Instant::now() < deadline,
                "the Host never ran adb track-devices"
            );
            thread::sleep(Duration::from_millis(50));
        }
    }

    pub fn wait_reverse_calls(&self, count: usize) -> Vec<String> {
        let deadline = Instant::now() + Duration::from_secs(10);
        loop {
            let calls = self.reverse_calls();
            if calls.len() >= count {
                return calls;
            }
            assert!(
                Instant::now() < deadline,
                "expected {count} reverse calls, adb saw {:?}",
                self.adb_calls()
            );
            thread::sleep(Duration::from_millis(50));
        }
    }
}

pub struct Host {
    pub child: Child,
    log: Receiver<String>,
    pub seen: Vec<String>,
    pub port: u16,
}

impl Host {
    pub fn wait_log(&mut self, needle: &str) -> String {
        let deadline = Instant::now() + Duration::from_secs(10);
        loop {
            let left = deadline.saturating_duration_since(Instant::now());
            match self.log.recv_timeout(left) {
                Ok(line) => {
                    self.seen.push(line.clone());
                    if line.contains(needle) {
                        return line;
                    }
                }
                Err(_) => panic!("Host never logged {needle:?}; it logged {:?}", self.seen),
            }
        }
    }

    /// Everything the Host has logged so far.
    pub fn logged(&mut self) -> &[String] {
        while let Ok(line) = self.log.try_recv() {
            self.seen.push(line);
        }
        &self.seen
    }

    pub fn connect(&self) -> Client {
        let stream = TcpStream::connect(("127.0.0.1", self.port)).unwrap();
        Client {
            reader: BufReader::new(stream),
        }
    }
}

impl Drop for Host {
    fn drop(&mut self) {
        let _ = self.child.kill();
        let _ = self.child.wait();
    }
}

pub struct Client {
    reader: BufReader<TcpStream>,
}

impl Client {
    /// The next Snapshot line within `within`, or None when the Host sent nothing.
    pub fn next_line(&mut self, within: Duration) -> Option<String> {
        self.reader
            .get_ref()
            .set_read_timeout(Some(within))
            .unwrap();
        let mut line = String::new();
        match self.reader.read_line(&mut line) {
            Ok(0) => panic!("the Host closed the connection"),
            Ok(_) => Some(line),
            Err(e) if matches!(e.kind(), ErrorKind::WouldBlock | ErrorKind::TimedOut) => {
                assert!(line.is_empty(), "the Host sent half a line: {line:?}");
                None
            }
            Err(e) => panic!("reading from the Host failed: {e}"),
        }
    }

    /// The next Snapshot, checked against the v1 schema.
    pub fn next_snapshot(&mut self) -> Value {
        let line = self
            .next_line(Duration::from_secs(5))
            .expect("no Snapshot within 5 s");
        check_snapshot(&line)
    }

    /// Reads whatever arrives within `within`, checking each line against the v1 schema.
    pub fn drain(&mut self, within: Duration) {
        while let Some(line) = self.next_line(within) {
            check_snapshot(&line);
        }
    }

    /// Asserts that the Host sends nothing for `quiet`.
    pub fn assert_silent(&mut self, quiet: Duration) {
        if let Some(line) = self.next_line(quiet) {
            panic!("the Host sent a Snapshot while the tablet was absent: {line}");
        }
    }
}

/// Parses one line from the Host and checks it against the v1 schema.
pub fn check_snapshot(line: &str) -> Value {
    assert!(
        line.ends_with('\n'),
        "a Snapshot line must end with a newline"
    );
    let snapshot: Value =
        serde_json::from_str(line).unwrap_or_else(|e| panic!("not JSON ({e}): {line}"));
    assert_valid(&snapshot);
    snapshot
}

pub fn contract_dir() -> PathBuf {
    Path::new(env!("CARGO_MANIFEST_DIR")).join("../contract")
}

pub fn schema() -> jsonschema::Validator {
    let text = fs::read_to_string(contract_dir().join("snapshot.v1.schema.json")).unwrap();
    let schema: Value = serde_json::from_str(&text).unwrap();
    jsonschema::options()
        .should_validate_formats(true)
        .build(&schema)
        .unwrap()
}

pub fn assert_valid(doc: &Value) {
    let validator = schema();
    let errors: Vec<String> = validator
        .iter_errors(doc)
        .map(|e| format!("{e} at {}", e.instance_path()))
        .collect();
    assert!(
        errors.is_empty(),
        "not a valid v1 Snapshot: {errors:?}\n{doc}"
    );
}
