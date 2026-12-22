//! The Pulse: how loud the PC's own output is in eight bands, about 30 times a second, so the
//! tablet's picture can move with the music (ADR 0005). A thread of its own runs `parec` on the
//! output's monitor while the Host asks for it, and turns what it hears into lines of nine numbers.
//! The sound itself is never kept, logged or sent.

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
                "--channels=1",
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
/// The bands whose sudden rise is a drum's.
const DRUM_BANDS: usize = 2;
/// How much each Pulse moves the recent mean of the rise: about a second's worth.
const MEAN_SHARE: f32 = 0.04;
/// An onset rises this many times the recent mean, and this much more.
const ONSET_TIMES: f32 = 1.5;
const ONSET_LEAST: f32 = 0.12;
/// The rise past that at which a kick is as hard as it gets: about a hit as loud as the loudest
/// band of late.
const ONSET_FULL: f32 = 0.8;
/// For this many Pulses (100 ms) after a kick only a harder rise, the same hit coming fully into
/// the window, is another.
const ONSET_REST: u32 = 3;

/// One Pulse: how loud each band is, lowest first, and how hard a drum hits in it.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
struct Beat {
    bands: [u8; BANDS],
    kick: u8,
}

impl Beat {
    /// The Pulse as its line on the Link.
    fn line(&self) -> Arc<str> {
        let [a, b, c, d, e, f, g, h] = self.bands;
        format!(
            "{{\"pulse\":{{\"bands\":[{a},{b},{c},{d},{e},{f},{g},{h}],\"kick\":{}}}}}\n",
            self.kick
        )
        .into()
    }
}

/// Turns 16-bit mono samples into Pulses. It holds the last 43 ms of sound and no more.
struct Analyser {
    /// The last WINDOW samples, oldest first.
    samples: Vec<f32>,
    /// How many of them came since the last Pulse.
    fresh: usize,
    /// The first byte of a sample whose second has yet to come.
    half: Option<u8>,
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
            samples: vec![0.0; WINDOW],
            fresh: 0,
            half: None,
            hann: (0..WINDOW)
                .map(|i| 0.5 - 0.5 * (turn * i as f32).cos())
                .collect(),
            fft: Fft::new(WINDOW),
            peak: QUIETEST_PEAK,
            drums: Drums {
                before: vec![0.0; bins(DRUM_BANDS - 1).end - bins(0).start],
                mean_rise: 0.0,
                last_kick: 0.0,
                since_kick: ONSET_REST,
            },
        }
    }

    /// Takes in `bytes` as they came, cut anywhere, and hands `tell` each Pulse they complete.
    fn hear(&mut self, bytes: &[u8], mut tell: impl FnMut(Beat)) {
        for &byte in bytes {
            let Some(low) = self.half.take() else {
                self.half = Some(byte);
                continue;
            };
            if self.fresh == 0 {
                self.samples.copy_within(HOP.., 0);
            }
            self.samples[WINDOW - HOP + self.fresh] =
                f32::from(i16::from_le_bytes([low, byte])) / 32768.0;
            self.fresh += 1;
            if self.fresh == HOP {
                self.fresh = 0;
                tell(self.beat());
            }
        }
    }

    fn beat(&mut self) -> Beat {
        let power = self.fft.power(&self.samples, &self.hann);
        let mut levels = [0.0; BANDS];
        for (band, level) in levels.iter_mut().enumerate() {
            *level = decibels(power[bins(band)].iter().sum());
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
        let low = &power[bins(0).start..bins(DRUM_BANDS - 1).end];
        let kick = self.drums.hit(low, self.peak);
        Beat { bands, kick }
    }
}

/// Finds the drums in the low bins, from one Pulse to the next.
struct Drums {
    /// Each bin's amplitude in the last Pulse.
    before: Vec<f32>,
    mean_rise: f32,
    /// How far the last kick rose, and how many Pulses ago.
    last_kick: f32,
    since_kick: u32,
}

impl Drums {
    /// How hard a drum hits in this Pulse: the rise of the low bins' `power` since the last one
    /// (their spectral flux), under the gain that `peak` sets, over its recent mean.
    fn hit(&mut self, power: &[f32], peak: f32) -> u8 {
        let gain = 10f32.powf(-peak / 20.0);
        let mut rise = 0.0;
        for (before, power) in self.before.iter_mut().zip(power) {
            let now = power.sqrt();
            rise += (now - *before).max(0.0) * gain;
            *before = now;
        }
        let over = rise - (ONSET_TIMES * self.mean_rise + ONSET_LEAST);
        self.mean_rise += (rise - self.mean_rise) * MEAN_SHARE;
        self.since_kick = self.since_kick.saturating_add(1);
        if over <= 0.0 || (self.since_kick <= ONSET_REST && rise <= self.last_kick) {
            return 0;
        }
        self.since_kick = 0;
        self.last_kick = rise;
        (1.0 + (over / ONSET_FULL).min(1.0) * 254.0) as u8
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

/// A radix-2 Fourier transform of a fixed power of two. The Host needs one size 30 times a second,
/// some microseconds each, which is not worth a crate.
struct Fft {
    size: usize,
    /// e^(-2πik/size) for k below size/2.
    twiddles: Vec<(f32, f32)>,
    work: Vec<(f32, f32)>,
    power: Vec<f32>,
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
            power: vec![0.0; size / 2],
        }
    }

    /// The mean square each bin below the Nyquist frequency adds to `samples` seen through the
    /// Hann window `hann`: a sine of amplitude a comes to a²/2 over the bins around it.
    fn power(&mut self, samples: &[f32], hann: &[f32]) -> &[f32] {
        let shift = usize::BITS - self.size.trailing_zeros();
        for (i, (sample, weight)) in samples.iter().zip(hann).enumerate() {
            self.work[i.reverse_bits() >> shift] = (sample * weight, 0.0);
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
        for (power, (re, im)) in self.power.iter_mut().zip(&self.work) {
            *power = (re * re + im * im) * scale;
        }
        &self.power
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Every Pulse of `seconds` of the sound `wave` gives at each time in seconds.
    fn beats(seconds: f32, wave: impl Fn(f32) -> f32) -> Vec<Beat> {
        let mut beats = Vec::new();
        Analyser::new().hear(&pcm(seconds, wave), |beat| beats.push(beat));
        beats
    }

    fn pcm(seconds: f32, wave: impl Fn(f32) -> f32) -> Vec<u8> {
        (0..(seconds * RATE as f32) as usize)
            .flat_map(|i| ((wave(i as f32 / RATE as f32) * 32767.0) as i16).to_le_bytes())
            .collect()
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
        };
        assert_eq!(
            &*beat.line(),
            "{\"pulse\":{\"bands\":[0,1,20,255,4,5,6,7],\"kick\":9}}\n"
        );
    }

    #[test]
    fn a_second_of_sound_makes_thirty_pulses_however_its_bytes_are_cut() {
        let bytes = pcm(1.0, sine(200.0, 0.5));
        let whole = beats(1.0, sine(200.0, 0.5));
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
    fn the_transform_agrees_with_the_sum_it_stands_for() {
        let size = 64;
        let samples: Vec<f32> = (0..size)
            .map(|i| ((i * i * 7 + 3) % 23) as f32 / 23.0)
            .collect();
        let flat = vec![1.0; size];
        let mut fft = Fft::new(size);
        let scale = 2.0 / (0.375 * (size * size) as f32);
        for (k, power) in fft.power(&samples, &flat).iter().enumerate() {
            let (mut re, mut im) = (0.0, 0.0);
            for (i, sample) in samples.iter().enumerate() {
                let (sin, cos) =
                    (-std::f32::consts::TAU * (k * i % size) as f32 / size as f32).sin_cos();
                re += sample * cos;
                im += sample * sin;
            }
            let wanted = (re * re + im * im) * scale;
            assert!(
                (power - wanted).abs() < 1e-4,
                "bin {k}: {power} is not {wanted}"
            );
        }
    }
}
