//! The Pulse: how loud the PC's own output is in eight bands, how hard a drum hits and where each
//! band lies between left and right, about 30 times a second, so the tablet's picture can move with
//! the music (ADR 0005). A thread of its own runs `parec` on the output's monitor while the Host
//! asks for it, and turns what it hears into lines of seventeen numbers. The sound itself is never
//! kept, logged or sent.

use std::collections::VecDeque;
use std::io::{self, Read, Write};
use std::os::fd::{AsRawFd, RawFd};
use std::os::unix::net::UnixStream;
use std::os::unix::process::CommandExt;
use std::process::{Child, ChildStdout, Command, Stdio};
use std::sync::Arc;
use std::sync::mpsc::{self, Receiver, Sender, TryRecvError};
use std::thread;
use std::time::{Duration, Instant};

/// The monitor's sample rate, PipeWire's own default, so it resamples nothing.
const RATE: usize = 48_000;
/// How long a capture may bring no sound before the picture is told to rest.
const STALL: Duration = Duration::from_millis(500);
/// A capture that ran this long worked: the next failure is logged and retried afresh.
const HEALTHY: Duration = Duration::from_secs(10);
/// The longest wait between two tries of a `parec` that keeps failing; the first is a second.
const LONGEST_RETRY: Duration = Duration::from_secs(60);

/// The Host's hold on the capture. Dropping it ends the capture.
pub struct Pulse {
    monitor: Option<String>,
    orders: Sender<Option<String>>,
    /// Wakes the thread, which waits on `parec`'s output and on this at once.
    bell: UnixStream,
}

impl Pulse {
    /// Starts the thread, which captures nothing until `listen` names a monitor. It hands
    /// `report` each line, newline included, which must not block.
    pub fn start(report: impl Fn(Arc<str>) + Send + 'static) -> io::Result<Pulse> {
        let (bell, door) = UnixStream::pair()?;
        bell.set_nonblocking(true)?;
        door.set_nonblocking(true)?;
        let (orders, inbox) = mpsc::channel();
        let worker = Worker {
            inbox,
            door,
            report,
            monitor: None,
            capture: None,
            failures: 0,
            retry: None,
            moving: false,
        };
        thread::Builder::new().spawn(move || worker.run())?;
        Ok(Pulse {
            monitor: None,
            orders,
            bell,
        })
    }

    /// Captures `monitor`, an output's monitor source, from now on, or nothing for None: `parec`
    /// then ends at once, and one line of zeros follows the last. Cheap to repeat, never blocks.
    pub fn listen(&mut self, monitor: Option<&str>) {
        if self.monitor.as_deref() == monitor {
            return;
        }
        self.monitor = monitor.map(String::from);
        let _ = self.orders.send(self.monitor.clone());
        // A full pipe has woken the thread already.
        let _ = self.bell.write(&[1]);
    }
}

/// The thread's side: it owns `parec`, so nothing else can kill or reap it.
struct Worker<R> {
    inbox: Receiver<Option<String>>,
    door: UnixStream,
    report: R,
    monitor: Option<String>,
    capture: Option<Capture>,
    /// How many captures in a row have failed.
    failures: u32,
    /// When to try again after a failure.
    retry: Option<Instant>,
    /// A line has gone out since the last line of zeros.
    moving: bool,
}

impl<R: Fn(Arc<str>)> Worker<R> {
    fn run(mut self) {
        while self.take_orders() {
            let now = Instant::now();
            if self.capture.is_none() && self.retry.is_none_or(|at| now >= at) {
                match self.monitor.as_deref().map(Capture::start) {
                    Some(Ok(capture)) => self.capture = Some(capture),
                    Some(Err(e)) => self.failed(&format!("cannot start parec: {e}")),
                    None => {}
                }
            }
            let patience = match &self.capture {
                Some(_) => self.moving.then_some(STALL),
                None => self
                    .retry
                    .map(|at| at.saturating_duration_since(Instant::now())),
            };
            let sound = self.capture.as_ref().map(|c| c.stdout.as_raw_fd());
            match wait(self.door.as_raw_fd(), sound, patience) {
                Woken::Door => {}
                Woken::Sound => self.hear(),
                Woken::Nobody if self.capture.is_some() => self.rest(),
                Woken::Nobody => {}
            }
        }
    }

    /// Takes in the latest order; false once the Host has let go.
    fn take_orders(&mut self) -> bool {
        let _ = self.door.read(&mut [0; 64]);
        let mut latest = None;
        loop {
            match self.inbox.try_recv() {
                Ok(order) => latest = Some(order),
                Err(TryRecvError::Empty) => break,
                Err(TryRecvError::Disconnected) => return false,
            }
        }
        if let Some(order) = latest.filter(|order| *order != self.monitor) {
            self.capture = None;
            self.retry = None;
            self.monitor = order;
            if self.monitor.is_none() {
                self.rest();
            }
        }
        true
    }

    /// Reads what `parec` has captured and reports each Pulse in it.
    fn hear(&mut self) {
        let Some(capture) = self.capture.as_mut() else {
            return;
        };
        let mut bytes = [0; 8192];
        match capture.stdout.read(&mut bytes) {
            Ok(0) => self.failed("parec ended"),
            Ok(n) => {
                let (report, moving) = (&self.report, &mut self.moving);
                capture.analyser.hear(&bytes[..n], |beat| {
                    report(beat.line());
                    *moving = true;
                });
            }
            Err(e) if e.kind() == io::ErrorKind::Interrupted => {}
            Err(e) => self.failed(&format!("cannot read parec: {e}")),
        }
    }

    /// Ends the capture and plans the next try, twice as far off each time in a row.
    fn failed(&mut self, why: &str) {
        if self
            .capture
            .take()
            .is_some_and(|capture| capture.started.elapsed() >= HEALTHY)
        {
            self.failures = 0;
        }
        self.rest();
        if self.failures == 0 {
            eprintln!("cockpit-host: no pulse from the music: {why}; trying again now and then");
        }
        let wait = Duration::from_secs(1 << self.failures.min(6)).min(LONGEST_RETRY);
        self.failures = self.failures.saturating_add(1);
        self.retry = Some(Instant::now() + wait);
    }

    /// Lays the picture to rest with one line of zeros, unless it rests already.
    fn rest(&mut self) {
        if std::mem::take(&mut self.moving) {
            (self.report)(Beat::default().line());
        }
    }
}

enum Woken {
    Door,
    Sound,
    /// The time was up.
    Nobody,
}

/// Waits until `door` or `sound` has something to read, for at most `patience`; the door first.
fn wait(door: RawFd, sound: Option<RawFd>, patience: Option<Duration>) -> Woken {
    let poll = |fd| libc::pollfd {
        fd,
        events: libc::POLLIN,
        revents: 0,
    };
    // poll passes over a negative descriptor.
    let mut fds = [poll(door), poll(sound.unwrap_or(-1))];
    let millis = patience.map_or(-1, |p| p.as_millis().min(60_000) as libc::c_int + 1);
    // SAFETY: `fds` is a live array of two pollfds, which poll only writes `revents` into.
    let ready = unsafe { libc::poll(fds.as_mut_ptr(), 2, millis) };
    if ready == 0 {
        Woken::Nobody
    } else if ready > 0 && fds[0].revents == 0 {
        Woken::Sound
    } else {
        // Also a poll cut short by a signal: the loop looks again.
        Woken::Door
    }
}

/// A running `parec`, killed and reaped when dropped.
struct Capture {
    child: Child,
    stdout: ChildStdout,
    analyser: Analyser,
    started: Instant,
}

impl Capture {
    fn start(monitor: &str) -> io::Result<Capture> {
        let mut command = Command::new("parec");
        command
            .arg(format!("--device={monitor}"))
            .args([
                "--raw",
                "--format=s16le",
                "--channels=2",
                "--latency-msec=20",
            ])
            .arg(format!("--rate={RATE}"))
            .arg("--client-name=cockpit-host")
            // Were the output to vanish, WirePlumber must end the capture rather than link it to
            // another source, a microphone say; nor may anyone move it to one, or a remembered
            // move bring it there.
            .args([
                "--property=node.dont-fallback=true",
                "--property=node.dont-reconnect=true",
                "--property=node.dont-move=true",
                "--property=state.restore-target=false",
            ])
            .stdin(Stdio::null())
            .stdout(Stdio::piped())
            .stderr(Stdio::null());
        // It must not outlive the Host, however the Host ends: the kernel stops it.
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
        Ok(Capture {
            child,
            stdout,
            analyser: Analyser::new(),
            started: Instant::now(),
        })
    }
}

impl Drop for Capture {
    fn drop(&mut self) {
        let _ = self.child.kill();
        let _ = self.child.wait();
    }
}

/// How many samples one Pulse looks at: 43 ms, whose 23 Hz steps still tell the two lowest bands
/// apart.
const WINDOW: usize = 2048;
/// How many samples lie between two Pulses: 30 a second.
const HOP: usize = RATE / 30;
const BANDS: usize = 8;
/// The bands' edges in Hz: about an octave each.
const LOWEST: f32 = 40.0;
const HIGHEST: f32 = 12_000.0;
/// How far below the loudest band of late a band reads 0, in dB.
const RANGE: f32 = 36.0;
/// Music falls off towards the treble: each band is lifted this much over the one below, in dB.
const LIFT: f32 = 1.5;
/// Quieter than this, in dB below full scale, is silence.
const SILENCE: f32 = -75.0;
/// The gain turns nothing quieter than this up to the full range, in dB below full scale.
const QUIETEST_PEAK: f32 = -55.0;
/// How fast the gain rises again once the music is quieter, in dB a second.
const GAIN_RISE: f32 = 2.0;
/// How many frames are averaged into one for the drums, which are low: 1500 a second are plenty.
const COARSE: usize = 32;
/// What lies above this, in Hz, is taken out before that, so that it cannot pose as something low.
const DRUM_CUTOFF: f32 = 220.0;
/// The pitches a drum is looked for at, in Hz: they cover the two lowest bands.
const DRUM_PITCHES: [f32; 5] = [45.0, 75.0, 105.0, 135.0, 165.0];
/// How many coarse frames the drums' own window holds: 27 ms, just long enough to hold a bass tone
/// steady.
const DRUM_WINDOW: usize = 40;
/// The share of that window over which it falls to nothing at its newest end. It is short, so a hit
/// counts soon after it came.
const DRUM_EDGE: f32 = 0.3;
/// How many coarse frames lie between two looks for a drum: 1.3 ms, 25 looks a Pulse.
const DRUM_STEP: usize = 2;
/// A hit rises over all that was heard in the 67 ms up to 11 ms ago, in looks. That is long enough
/// for a bass and a drum's tail that cancel for a moment to come back without counting as a hit.
const DRUM_PAST: usize = 50;
const DRUM_LAG: usize = 8;
/// How many looks after a hit is found its strength is told: 4 ms, in which most of it has come.
const DRUM_SETTLE: u32 = 3;
/// For this many looks (80 ms) after a hit no other is looked for.
const DRUM_REST: u32 = 60;
/// How much each look moves the recent mean of the rise: about a second's worth.
const MEAN_SHARE: f32 = 0.0016;
/// A hit rises this many times the recent mean and this much more, as a share of the loudest band
/// of late,
const ONSET_TIMES: f32 = 3.0;
const ONSET_LEAST: f32 = 0.16;
/// and by at least this share of what the low pitches hold now.
const ONSET_SHARE: f32 = 0.12;
/// The rise at which a kick is as hard as it gets: about a hit as loud as the loudest band of late.
const ONSET_FULL: f32 = 1.44;
/// When no band of late was as loud, a hit is held to this share of all that sounds with it instead.
/// Any sudden sound after silence is so a full kick, and a loud part that starts after a quiet one
/// does not make each of its small rises one.
const ONSET_AMID: f32 = 0.7;

/// One Pulse: how loud each band is, lowest first, how hard a drum hits in it, and where each band
/// lies between the channels, from -100, all left, to 100, all right.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
struct Beat {
    bands: [u8; BANDS],
    kick: u8,
    pan: [i8; BANDS],
}

impl Beat {
    /// The Pulse as its line on the Link.
    fn line(&self) -> Arc<str> {
        let [a, b, c, d, e, f, g, h] = self.bands;
        let [i, j, k, l, m, n, o, p] = self.pan;
        format!(
            "{{\"pulse\":{{\"bands\":[{a},{b},{c},{d},{e},{f},{g},{h}],\"kick\":{},\"pan\":[{i},{j},{k},{l},{m},{n},{o},{p}]}}}}\n",
            self.kick
        )
        .into()
    }
}

/// One moment of the sound: the left channel's sample, then the right's.
type Frame = (f32, f32);

/// How many bytes of `parec`'s output make a frame: 16 bits a channel.
const FRAME_BYTES: usize = 4;

/// Turns 16-bit stereo samples into Pulses. It holds the last 43 ms of sound and no more.
struct Analyser {
    /// The last WINDOW frames, oldest first.
    frames: Vec<Frame>,
    /// How many of them came since the last Pulse.
    fresh: usize,
    /// The first bytes of a frame whose others have yet to come, and how many those are.
    part: [u8; FRAME_BYTES],
    parted: usize,
    hann: Vec<f32>,
    fft: Fft,
    /// The loudest band of late, in dB below full scale, which the gain brings to 255.
    peak: f32,
    drums: Drums,
}

impl Analyser {
    fn new() -> Analyser {
        let turn = std::f32::consts::TAU / WINDOW as f32;
        Analyser {
            frames: vec![(0.0, 0.0); WINDOW],
            fresh: 0,
            part: [0; FRAME_BYTES],
            parted: 0,
            hann: (0..WINDOW)
                .map(|i| 0.5 - 0.5 * (turn * i as f32).cos())
                .collect(),
            fft: Fft::new(WINDOW),
            peak: QUIETEST_PEAK,
            drums: Drums::new(),
        }
    }

    /// Takes in `bytes` as they came, cut anywhere, and hands `tell` each Pulse they complete.
    fn hear(&mut self, bytes: &[u8], mut tell: impl FnMut(Beat)) {
        for &byte in bytes {
            self.part[self.parted] = byte;
            self.parted += 1;
            if self.parted < FRAME_BYTES {
                continue;
            }
            self.parted = 0;
            let [a, b, c, d] = self.part;
            let sample = |bytes| f32::from(i16::from_le_bytes(bytes)) / 32768.0;
            let frame = (sample([a, b]), sample([c, d]));
            if self.fresh == 0 {
                self.frames.copy_within(HOP.., 0);
            }
            self.frames[WINDOW - HOP + self.fresh] = frame;
            self.drums.hear(frame);
            self.fresh += 1;
            if self.fresh == HOP {
                self.fresh = 0;
                tell(self.beat());
            }
        }
    }

    fn beat(&mut self) -> Beat {
        let powers = self.fft.powers(&self.frames, &self.hann);
        let mut levels = [0.0; BANDS];
        let mut pan = [0; BANDS];
        for band in 0..BANDS {
            let (left, right) = powers[bins(band)]
                .iter()
                .fold((0.0, 0.0), |(l, r), bin| (l + bin.0, r + bin.1));
            levels[band] = decibels((left + right) / 2.0);
            if levels[band] > SILENCE {
                pan[band] = (100.0 * (right - left) / (right + left)).round() as i8;
            }
        }
        let lifted = |band: usize| levels[band] + LIFT * band as f32;
        let loudest = (0..BANDS)
            .filter(|&band| levels[band] > SILENCE)
            .map(lifted)
            .fold(QUIETEST_PEAK, f32::max);
        self.peak = loudest.max(self.peak - GAIN_RISE * HOP as f32 / RATE as f32);

        let mut bands = [0; BANDS];
        for (band, shown) in bands.iter_mut().enumerate() {
            if levels[band] > SILENCE {
                let share = 1.0 + (lifted(band) - self.peak) / RANGE;
                *shown = (share.clamp(0.0, 1.0) * 255.0).round() as u8;
            }
        }
        let kick = self.drums.tell(self.peak);
        Beat { bands, kick, pan }
    }
}

/// Finds the drums, by a clock of its own that knows nothing of the Pulses: a window of 27 ms looks
/// at a few low pitches every 1.3 ms, and a hit is a sudden rise in them. So a hit is found once,
/// and as hard, wherever it falls between two Pulses.
struct Drums {
    /// Takes the treble out of each channel.
    low_pass: (LowPass, LowPass),
    /// The frames being averaged into the next coarse one: their sum, and how many.
    sum: Frame,
    summed: usize,
    /// The power of the same frames with their treble, added up.
    sum_power: f32,
    /// The last DRUM_WINDOW coarse frames, oldest first.
    coarse: VecDeque<Frame>,
    /// How loud all the sound was in each of them, treble too, as an amplitude.
    loud: VecDeque<f32>,
    /// What each of them counts for in `loud`'s mean.
    weights: Vec<f32>,
    /// How many coarse frames came since the last look.
    fresh: usize,
    /// For each pitch, what each coarse frame of the window counts for: a cosine and a sine.
    waves: [Vec<(f32, f32)>; DRUM_PITCHES.len()],
    /// What the last looks saw, oldest first.
    past: VecDeque<Look>,
    mean_rise: f32,
    /// How many looks ago the last hit was found.
    since_hit: u32,
    /// The hit whose strength has yet to settle.
    rising: Option<Rising>,
    /// The loudest band of late as the last Pulse left it, as an amplitude.
    peak: f32,
    /// The kick the next Pulse tells.
    kick: u8,
}

/// The amplitude at each of the drums' pitches.
type Look = [f32; DRUM_PITCHES.len()];

/// A hit just found.
struct Rising {
    /// What was heard right before it.
    before: Look,
    /// The most it has risen over that so far.
    most: f32,
    looks_left: u32,
}

impl Drums {
    fn new() -> Drums {
        let fall = DRUM_WINDOW as f32 * DRUM_EDGE;
        let weights: Vec<f32> = (0..DRUM_WINDOW)
            .map(|i| {
                let (from_old, to_new) = (i as f32 + 0.5, (DRUM_WINDOW - i) as f32 - 0.5);
                let share = (from_old / (DRUM_WINDOW as f32 - fall)).min(to_new / fall);
                0.5 - 0.5 * (std::f32::consts::PI * share.min(1.0)).cos()
            })
            .collect();
        // A sine then comes to its root mean square, as the bands' power does.
        let total: f32 = weights.iter().sum();
        let scale = std::f32::consts::SQRT_2 / total;
        Drums {
            low_pass: (LowPass::new(DRUM_CUTOFF), LowPass::new(DRUM_CUTOFF)),
            sum: (0.0, 0.0),
            summed: 0,
            sum_power: 0.0,
            coarse: VecDeque::from(vec![(0.0, 0.0); DRUM_WINDOW]),
            loud: VecDeque::from(vec![0.0; DRUM_WINDOW]),
            fresh: 0,
            waves: DRUM_PITCHES.map(|hertz| {
                let turn = std::f32::consts::TAU * hertz * COARSE as f32 / RATE as f32;
                let wave = |(i, weight): (usize, &f32)| {
                    let (sin, cos) = (turn * i as f32).sin_cos();
                    (cos * weight * scale, sin * weight * scale)
                };
                weights.iter().enumerate().map(wave).collect()
            }),
            weights: weights.iter().map(|weight| weight / total).collect(),
            past: VecDeque::from(vec![Look::default(); DRUM_PAST + DRUM_LAG]),
            mean_rise: 0.0,
            since_hit: DRUM_REST,
            rising: None,
            peak: amplitude(QUIETEST_PEAK),
            kick: 0,
        }
    }

    /// Takes in one frame, and looks for a drum when enough have come.
    fn hear(&mut self, frame: Frame) {
        self.sum.0 += self.low_pass.0.pass(frame.0);
        self.sum.1 += self.low_pass.1.pass(frame.1);
        self.sum_power += (frame.0 * frame.0 + frame.1 * frame.1) / 2.0;
        self.summed += 1;
        if self.summed < COARSE {
            return;
        }
        let (left, right) = std::mem::take(&mut self.sum);
        self.summed = 0;
        self.coarse.pop_front();
        self.coarse
            .push_back((left / COARSE as f32, right / COARSE as f32));
        let power = std::mem::take(&mut self.sum_power) / COARSE as f32;
        self.loud.pop_front();
        self.loud.push_back(power.sqrt());
        self.fresh += 1;
        if self.fresh == DRUM_STEP {
            self.fresh = 0;
            let now = self.look();
            self.judge(now);
        }
    }

    /// The kick to tell in this Pulse, 0 for none. `peak` is the loudest band of late, in dB, which
    /// the next hits are held to.
    fn tell(&mut self, peak: f32) -> u8 {
        self.peak = amplitude(peak);
        std::mem::take(&mut self.kick)
    }

    /// How loud each pitch is now, from the mean power of the two channels, as the bands are.
    fn look(&self) -> Look {
        let mut look = Look::default();
        for (loud, wave) in look.iter_mut().zip(&self.waves) {
            let (mut left, mut right) = ((0.0, 0.0), (0.0, 0.0));
            for ((l, r), (cos, sin)) in self.coarse.iter().zip(wave) {
                left = (left.0 + l * cos, left.1 + l * sin);
                right = (right.0 + r * cos, right.1 + r * sin);
            }
            let power = |(re, im): (f32, f32)| re * re + im * im;
            *loud = ((power(left) + power(right)) / 2.0).sqrt();
        }
        look
    }

    /// Finds a hit in what is heard `now`, or follows one until its strength has settled.
    fn judge(&mut self, now: Look) {
        let mut loudest = Look::default();
        for past in self.past.iter().take(DRUM_PAST) {
            for (most, loud) in loudest.iter_mut().zip(past) {
                *most = most.max(*loud);
            }
        }
        let rise = risen(&now, &loudest) / self.peak;
        let whole: f32 = now.iter().sum();
        self.since_hit = self.since_hit.saturating_add(1);
        if let Some(hit) = &mut self.rising {
            hit.most = hit.most.max(risen(&now, &hit.before));
            hit.looks_left -= 1;
            if hit.looks_left == 0 {
                let weighed = self.loud.iter().zip(&self.weights);
                let all: f32 = weighed.map(|(loud, weight)| loud * weight).sum();
                let share = hit.most / self.peak.max(ONSET_AMID * all) / ONSET_FULL;
                self.kick = (1.0 + share.min(1.0) * 254.0) as u8;
                self.rising = None;
            }
        } else if self.since_hit > DRUM_REST
            && rise > ONSET_TIMES * self.mean_rise + ONSET_LEAST
            && rise * self.peak > ONSET_SHARE * whole
        {
            let before = self.past[DRUM_PAST];
            self.since_hit = 0;
            self.rising = Some(Rising {
                before,
                most: risen(&now, &before),
                looks_left: DRUM_SETTLE,
            });
        }
        self.mean_rise += (rise.min(1.0) - self.mean_rise) * MEAN_SHARE;
        self.past.pop_front();
        self.past.push_back(now);
    }
}

/// How much louder `now` is than `before`, summed over the pitches that rose.
fn risen(now: &Look, before: &Look) -> f32 {
    let rises = now
        .iter()
        .zip(before)
        .map(|(now, was)| (now - was).max(0.0));
    rises.sum()
}

/// A second-order Butterworth low-pass filter for one channel.
struct LowPass {
    /// The gains of the newest sample, the one before it and the one before that,
    ahead: [f32; 3],
    /// and of the last two results.
    back: [f32; 2],
    held: [f32; 2],
}

impl LowPass {
    fn new(cutoff: f32) -> LowPass {
        let (sin, cos) = (std::f32::consts::TAU * cutoff / RATE as f32).sin_cos();
        let alpha = sin * std::f32::consts::FRAC_1_SQRT_2;
        let whole = 1.0 + alpha;
        let outer = (1.0 - cos) / 2.0 / whole;
        LowPass {
            ahead: [outer, 2.0 * outer, outer],
            back: [-2.0 * cos / whole, (1.0 - alpha) / whole],
            held: [0.0; 2],
        }
    }

    fn pass(&mut self, sample: f32) -> f32 {
        let passed = self.ahead[0] * sample + self.held[0];
        self.held = [
            self.ahead[1] * sample - self.back[0] * passed + self.held[1],
            self.ahead[2] * sample - self.back[1] * passed,
        ];
        passed
    }
}

/// The spectrum's bins whose frequency lies in `band`.
fn bins(band: usize) -> std::ops::Range<usize> {
    let bin = |edge: usize| {
        let hertz = LOWEST * (HIGHEST / LOWEST).powf(edge as f32 / BANDS as f32);
        (hertz * WINDOW as f32 / RATE as f32).ceil() as usize
    };
    bin(band)..bin(band + 1)
}

/// A mean square in dB below full scale.
fn decibels(mean_square: f32) -> f32 {
    10.0 * mean_square.max(1e-12).log10()
}

/// The amplitude, as a root mean square, of a level in dB below full scale.
fn amplitude(decibels: f32) -> f32 {
    10f32.powf(decibels / 20.0)
}

/// A radix-2 Fourier transform of a fixed power of two. The Host needs one size 30 times a second,
/// some microseconds each, which is not worth a crate.
struct Fft {
    size: usize,
    /// e^(-2πik/size) for k below size/2.
    twiddles: Vec<(f32, f32)>,
    work: Vec<(f32, f32)>,
    powers: Vec<(f32, f32)>,
}

impl Fft {
    fn new(size: usize) -> Fft {
        assert!(size.is_power_of_two() && size > 1);
        Fft {
            size,
            twiddles: (0..size / 2)
                .map(|k| {
                    let (sin, cos) = (-std::f64::consts::TAU * k as f64 / size as f64).sin_cos();
                    (cos as f32, sin as f32)
                })
                .collect(),
            work: vec![(0.0, 0.0); size],
            powers: vec![(0.0, 0.0); size / 2],
        }
    }

    /// The mean square each bin below the Nyquist frequency adds to each channel of `frames` seen
    /// through the Hann window `hann`: a sine of amplitude a comes to a²/2 over the bins around it.
    /// One transform serves both, with the left channel in the real part and the right in the
    /// imaginary one: a real signal's bins mirror each other, which tells the two apart after.
    fn powers(&mut self, frames: &[Frame], hann: &[f32]) -> &[(f32, f32)] {
        let shift = usize::BITS - self.size.trailing_zeros();
        for (i, ((left, right), weight)) in frames.iter().zip(hann).enumerate() {
            self.work[i.reverse_bits() >> shift] = (left * weight, right * weight);
        }
        let mut half = 1;
        while half < self.size {
            let stride = self.size / (2 * half);
            for block in self.work.chunks_exact_mut(2 * half) {
                let (low, high) = block.split_at_mut(half);
                let turns = self.twiddles.iter().step_by(stride);
                for ((a, b), &(cos, sin)) in low.iter_mut().zip(high).zip(turns) {
                    let turned = (b.0 * cos - b.1 * sin, b.0 * sin + b.1 * cos);
                    *b = (a.0 - turned.0, a.1 - turned.1);
                    *a = (a.0 + turned.0, a.1 + turned.1);
                }
            }
            half *= 2;
        }
        // The window's own mean square is 3/8, and the mirrored half holds as much again.
        let scale = 2.0 / (0.375 * (self.size * self.size) as f32);
        for (k, powers) in self.powers.iter_mut().enumerate() {
            let (re, im) = self.work[k];
            let (mirror_re, mirror_im) = self.work[(self.size - k) % self.size];
            // Each channel's bin is half of a sum, so its power is a quarter of the sum's.
            let power = |re: f32, im: f32| (re * re + im * im) * scale / 4.0;
            *powers = (
                power(re + mirror_re, im - mirror_im),
                power(re - mirror_re, im + mirror_im),
            );
        }
        &self.powers
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Every Pulse of `seconds` of the sound `wave` gives at each time in seconds, the same in both
    /// channels.
    fn beats(seconds: f32, wave: impl Fn(f32) -> f32) -> Vec<Beat> {
        beats_of(&pcm(seconds, |t| (wave(t), wave(t))))
    }

    fn beats_of(bytes: &[u8]) -> Vec<Beat> {
        let mut beats = Vec::new();
        Analyser::new().hear(bytes, |beat| beats.push(beat));
        beats
    }

    fn pcm(seconds: f32, wave: impl Fn(f32) -> Frame) -> Vec<u8> {
        let bytes = |sample: f32| ((sample * 32767.0) as i16).to_le_bytes();
        (0..(seconds * RATE as f32) as usize)
            .flat_map(|i| {
                let (left, right) = wave(i as f32 / RATE as f32);
                [bytes(left), bytes(right)].concat()
            })
            .collect()
    }

    /// The last Pulse of a second of a tone in the middle of `band` in the left channel and one in
    /// the middle of `other` in the right, each as loud as its amplitude says.
    fn two_tones(band: usize, left: f32, other: usize, right: f32) -> Beat {
        let (a, b) = (sine(middle(band), left), sine(middle(other), right));
        *beats_of(&pcm(1.0, |t| (a(t), b(t)))).last().unwrap()
    }

    /// A drum struck `since` seconds ago: a thump that falls from 150 Hz to 50 and fades.
    fn drum(since: f32) -> f32 {
        if since < 0.0 {
            return 0.0;
        }
        let turns = 50.0 * since + 100.0 / 30.0 * (1.0 - (-30.0 * since).exp());
        (std::f32::consts::TAU * turns).sin() * (-since * 14.0).exp()
    }

    /// How many seconds of a hit a Pulse needs to hold to tell it: when it stands out, and when a
    /// bass as loud covers its start.
    const ALONE: f32 = 0.010;
    const AMID: f32 = 0.017;

    /// Checks that each hit of `hits`, in seconds, is told once, no later than the first Pulse that
    /// holds `needed` seconds of it, and that nothing else is once the song's own start is past.
    /// Returns the kicks.
    fn assert_one_kick_each(song: &[Beat], hits: &[f32], needed: f32) -> Vec<u8> {
        let hop = HOP as f32 / RATE as f32;
        let mut wanted = Vec::new();
        for (n, hit) in hits.iter().enumerate() {
            let first = (hit / hop + 0.001) as usize;
            let latest = ((hit + needed) / hop + 0.001) as usize;
            let told = (first..=latest).find(|&i| song[i].kick > 0);
            wanted.push(told.unwrap_or_else(|| panic!("hit {n} at {hit} s has no kick in time")));
        }
        for (i, beat) in song.iter().enumerate() {
            if i as f32 * hop > 0.1 && !wanted.contains(&i) {
                assert_eq!(beat.kick, 0, "a kick no drum gave, at {} s", i as f32 * hop);
            }
        }
        wanted.into_iter().map(|i| song[i].kick).collect()
    }

    /// Checks that the kicks differ by at most a quarter of the hardest.
    fn assert_alike(kicks: &[u8]) {
        let (least, most) = (kicks.iter().min().unwrap(), kicks.iter().max().unwrap());
        assert!(
            f32::from(*least) >= 0.75 * f32::from(*most),
            "from {least} to {most}: {kicks:?}"
        );
    }

    fn sine(hertz: f32, amplitude: f32) -> impl Fn(f32) -> f32 {
        move |t| amplitude * (std::f32::consts::TAU * hertz * t).sin()
    }

    /// The middle of `band`, in Hz.
    fn middle(band: usize) -> f32 {
        LOWEST * (HIGHEST / LOWEST).powf((band as f32 + 0.5) / BANDS as f32)
    }

    #[test]
    fn a_line_has_the_shape_the_app_reads() {
        let beat = Beat {
            bands: [0, 1, 20, 255, 4, 5, 6, 7],
            kick: 9,
            pan: [-100, 0, 100, 4, -5, 6, 7, 8],
        };
        assert_eq!(
            &*beat.line(),
            "{\"pulse\":{\"bands\":[0,1,20,255,4,5,6,7],\"kick\":9,\"pan\":[-100,0,100,4,-5,6,7,8]}}\n"
        );
    }

    #[test]
    fn a_second_of_sound_makes_thirty_pulses_however_its_bytes_are_cut() {
        let (left, right) = (sine(200.0, 0.5), sine(700.0, 0.2));
        let bytes = pcm(1.0, |t| (left(t), right(t)));
        let whole = beats_of(&bytes);
        assert_eq!(whole.len(), 30);
        let (mut cut, mut analyser) = (Vec::new(), Analyser::new());
        for piece in bytes.chunks(333) {
            analyser.hear(piece, |beat| cut.push(beat));
        }
        assert_eq!(cut, whole);
    }

    #[test]
    fn silence_is_all_zeros_and_so_is_noise_too_faint_to_hear() {
        for beat in beats(1.0, |_| 0.0) {
            assert_eq!(beat, Beat::default());
        }
        for beat in beats(1.0, sine(1000.0, 0.0001)) {
            assert_eq!(beat, Beat::default());
        }
    }

    #[test]
    fn a_tone_lights_its_own_band_most_loud_or_quiet() {
        for amplitude in [0.9, 0.05, 0.005] {
            for band in 0..BANDS {
                let beat = *beats(1.0, sine(middle(band), amplitude)).last().unwrap();
                assert!(
                    beat.bands[band] >= 200,
                    "band {band} at {amplitude}: {beat:?}"
                );
                for other in (0..BANDS).filter(|&other| other != band) {
                    assert!(
                        beat.bands[other] < beat.bands[band] - 100,
                        "band {band} at {amplitude} leaks into {other}: {beat:?}"
                    );
                }
            }
        }
    }

    #[test]
    fn a_tone_lies_where_its_channels_put_it_loud_or_quiet() {
        for amplitude in [0.9, 0.05, 0.001] {
            for band in 0..BANDS {
                let pan = |left, right| two_tones(band, left, band, right).pan[band];
                assert_eq!(pan(amplitude, 0.0), -100, "band {band} at {amplitude}");
                assert_eq!(pan(0.0, amplitude), 100, "band {band} at {amplitude}");
                assert_eq!(pan(amplitude, amplitude), 0, "band {band} at {amplitude}");
            }
            // Half the amplitude is a quarter of the power: (1 - 4) / (1 + 4).
            let leaning = two_tones(4, amplitude, 4, amplitude / 2.0).pan[4];
            assert!((-62..=-58).contains(&leaning), "{leaning} at {amplitude}");
        }
    }

    #[test]
    fn two_tones_at_once_lie_on_their_own_sides() {
        let beat = two_tones(1, 0.5, 5, 0.3);
        assert_eq!((beat.pan[1], beat.pan[5]), (-100, 100), "{beat:?}");
        let beat = two_tones(6, 0.01, 2, 0.6);
        assert_eq!((beat.pan[6], beat.pan[2]), (-100, 100), "{beat:?}");
    }

    #[test]
    fn a_sound_too_faint_to_hear_lies_in_the_middle() {
        assert_eq!(two_tones(4, 0.0001, 4, 0.0), Beat::default());
    }

    #[test]
    fn one_channel_alone_is_half_the_power_of_both() {
        let level = |left: f32, right: f32| {
            let mut analyser = Analyser::new();
            let tone = sine(middle(4), 1.0);
            let bytes = pcm(1.0, |t| (left * tone(t), right * tone(t)));
            analyser.hear(&bytes, |_| {});
            analyser.peak
        };
        let (both, left, right) = (level(0.5, 0.5), level(0.5, 0.0), level(0.0, 0.5));
        assert!((both - left - 3.01).abs() < 0.05, "{both} and {left}");
        assert!((left - right).abs() < 0.01, "{left} and {right}");
        // The channels' powers are added, so two that cancel each other are as loud as two alike.
        assert!((level(0.5, -0.5) - both).abs() < 0.01);
    }

    #[test]
    fn the_gain_follows_a_quieter_volume_slowly() {
        let turned_down = beats(16.0, |t| sine(500.0, if t < 2.0 { 0.8 } else { 0.08 })(t));
        let band = (0..BANDS)
            .max_by_key(|&b| turned_down[30].bands[b])
            .unwrap();
        let (soon, later) = (turned_down[70].bands[band], turned_down[470].bands[band]);
        assert!((60..200).contains(&soon), "{soon}");
        assert_eq!(later, 255);
    }

    #[test]
    fn a_click_kicks_once_and_silence_after_it_does_not() {
        let clicked = beats(2.0, |t| if (1.0..1.002).contains(&t) { 0.9 } else { 0.0 });
        let kicks: Vec<usize> = (0..clicked.len())
            .filter(|&i| clicked[i].kick > 0)
            .collect();
        // The window takes the click in over one Pulse, or two that follow each other.
        assert!(matches!(kicks[..], [30] | [30, 31]), "{kicks:?}");
    }

    #[test]
    fn a_steady_tone_kicks_only_where_it_starts() {
        let steady = beats(3.0, sine(60.0, 0.7));
        assert!(steady[0].kick.max(steady[1].kick) > 100, "{steady:?}");
        assert!(steady[2..].iter().all(|beat| beat.kick == 0));
    }

    #[test]
    fn each_drum_over_a_bass_line_kicks_and_nothing_between_them_does() {
        // 120 beats a minute: a falling thump twice a second over a held bass and a pad.
        let song = beats(8.0, |t| {
            let since = t % 0.5;
            let thump = 0.6 * (-since * 18.0).exp() * (346.0 * since).sin();
            thump + sine(110.0, 0.08)(t) + sine(880.0, 0.1)(t) + sine(5000.0, 0.03)(t)
        });
        for (i, beat) in song.iter().enumerate().skip(15) {
            let since = i % 15;
            if since == 0 {
                let hit = beat.kick.max(song.get(i + 1).map_or(0, |next| next.kick));
                assert!(hit > 120, "no kick at {i}: {hit}");
            } else if since > 1 {
                assert_eq!(beat.kick, 0, "a kick between drums at {i}");
            }
        }
    }

    #[test]
    fn a_hit_is_one_kick_as_hard_wherever_it_falls_between_two_pulses() {
        for loud in [0.7, 0.35] {
            // Half a second and 50 samples apart, so they come to stand all over the hop.
            let hits: Vec<f32> = (0..HOP / 50)
                .map(|i| 1.0 + i as f32 * (0.5 + 50.0 / RATE as f32))
                .collect();
            let tone = sine(400.0, 0.3);
            let song = beats(18.0, |t| {
                let struck: f32 = hits.iter().map(|hit| drum(t - hit)).sum();
                loud * struck + tone(t)
            });
            let kicks = assert_one_kick_each(&song, &hits, ALONE);
            assert_alike(&kicks);
            assert!(kicks[0] > 80, "{kicks:?}");
        }
    }

    #[test]
    fn the_first_hit_after_silence_is_a_full_kick() {
        for hit in [1.0, 1.008, 1.016, 1.024] {
            let song = beats(1.5, |t| 0.5 * drum(t - hit));
            assert!(assert_one_kick_each(&song, &[hit], ALONE)[0] > 240);
        }
    }

    #[test]
    fn a_softer_hit_is_a_softer_kick() {
        let hits: Vec<f32> = (0..12).map(|i| 1.0 + i as f32 * 0.5).collect();
        let tone = sine(400.0, 0.6);
        let song = beats(8.0, |t| {
            let struck = hits.iter().enumerate();
            let loud = |n: usize| if n.is_multiple_of(2) { 0.4 } else { 0.2 };
            struck.map(|(n, hit)| loud(n) * drum(t - hit)).sum::<f32>() + tone(t)
        });
        let kicks = assert_one_kick_each(&song, &hits, ALONE);
        for pair in kicks.chunks(2) {
            let share = f32::from(pair[1]) / f32::from(pair[0]);
            assert!((0.35..0.7).contains(&share), "{kicks:?}");
        }
    }

    #[test]
    fn a_hit_in_one_channel_kicks_too() {
        let hits = [1.01, 1.52, 2.03, 2.54];
        let struck = |t: f32| 0.7 * hits.iter().map(|hit| drum(t - hit)).sum::<f32>();
        let both = beats(3.0, struck);
        let left = beats_of(&pcm(3.0, |t| (struck(t), 0.0)));
        let both = assert_one_kick_each(&both, &hits, ALONE);
        let left = assert_one_kick_each(&left, &hits, ALONE);
        assert_alike(&[both, left].concat());
    }

    #[test]
    fn a_roll_of_eight_hits_a_second_is_eight_kicks_a_second() {
        let hits: Vec<f32> = (0..64).map(|i| 1.0 + i as f32 * 0.1264).collect();
        let song = beats(10.0, |t| {
            let last = hits.iter().rev().find(|hit| **hit <= t);
            0.8 * last.map_or(0.0, |hit| drum(t - hit))
        });
        let kicks = assert_one_kick_each(&song, &hits, AMID);
        assert_alike(&kicks);
    }

    #[test]
    fn a_hit_over_a_loud_held_bass_is_one_kick_and_the_bass_is_none() {
        for (hertz, drive) in [(43.0, 1.0), (50.0, 1.0), (47.0, 1.5), (55.0, 2.5)] {
            let hits: Vec<f32> = (0..28).map(|i| 1.0 + i as f32 * 0.5014).collect();
            let (low, over) = (sine(hertz, 0.5), sine(2.0 * hertz, 0.1));
            let song = beats(16.0, |t| {
                let struck: f32 = hits.iter().map(|hit| drum(t - hit)).sum();
                (drive * (0.5 * struck + low(t) + over(t))).tanh() * 0.95
            });
            assert_one_kick_each(&song, &hits, AMID);
        }
    }

    #[test]
    fn each_drum_of_a_loud_compressed_master_is_one_kick() {
        for drive in [2.0, 4.0] {
            let hits: Vec<f32> = (0..28).map(|i| 1.0 + i as f32 * 0.5014).collect();
            let (bass, voice) = (sine(55.0, 0.4), sine(330.0, 0.15));
            let (pad, over) = (sine(220.0, 0.06), sine(277.0, 0.06));
            let song = beats(16.0, |t| {
                let since = hits.iter().rev().find(|hit| **hit <= t).map(|hit| t - hit);
                // The bass makes way for each drum, as a mix has it.
                let duck = 1.0 - since.map_or(0.0, |since| 0.6 * (-since * 8.0).exp());
                // Not quite noise, but as bright: a hat eight times a second.
                let hat = 0.12 * (t * t * 9.0e6).sin() * (-(t % 0.125) * 60.0).exp();
                let sung = voice(t) * (0.5 + 0.5 * (4.0 * t).sin());
                let held = duck * (bass(t) + pad(t) + over(t));
                let struck = 0.55 * since.map_or(0.0, drum);
                (drive * (struck + held + hat + sung)).tanh() * 0.97
            });
            let kicks = assert_one_kick_each(&song, &hits, AMID);
            assert!(kicks.iter().all(|&kick| kick > 60), "{kicks:?}");
        }
    }

    #[test]
    fn the_transform_agrees_with_the_sum_it_stands_for() {
        let size = 64;
        let sample = |i: usize, factor: usize| ((i * i * factor + 3) % 23) as f32 / 23.0;
        let frames: Vec<Frame> = (0..size).map(|i| (sample(i, 7), sample(i, 5))).collect();
        let flat = vec![1.0; size];
        let mut fft = Fft::new(size);
        let scale = 2.0 / (0.375 * (size * size) as f32);
        for (k, &(left, right)) in fft.powers(&frames, &flat).iter().enumerate() {
            let sum = |channel: fn(&Frame) -> f32| {
                let (mut re, mut im) = (0.0, 0.0);
                for (i, frame) in frames.iter().enumerate() {
                    let (sin, cos) =
                        (-std::f32::consts::TAU * (k * i % size) as f32 / size as f32).sin_cos();
                    re += channel(frame) * cos;
                    im += channel(frame) * sin;
                }
                (re * re + im * im) * scale
            };
            for (power, wanted) in [(left, sum(|f| f.0)), (right, sum(|f| f.1))] {
                assert!(
                    (power - wanted).abs() < 1e-4,
                    "bin {k}: {power} is not {wanted}"
                );
            }
        }
    }
}
