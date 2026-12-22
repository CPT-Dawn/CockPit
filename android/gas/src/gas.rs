//! The flow itself: what pushes it, and how it goes on by itself.

use crate::carry::{Flow, Ink, Stream};
use crate::grid::{Grid, Piece, Size};
use crate::lanes::{Four, Half, fused, inverse_root};
use crate::motes::{Motes, Spray};
use crate::pack;
use crate::pressure::Pressure;

/// A real flow over the 1280 x 800 of the design. What moves through it pushes it, and it swirls,
/// parts round what is solid and settles by itself. It carries how far each place has been dragged
/// from home, by which the nebula's clouds are bent, coloured light, and motes.
///
/// After Stam's "Stable Fluids": each step pushes, makes the flow keep its volume, then carries
/// everything along it, which stays calm however hard it is pushed. Positions and speeds come in as
/// design pixels and pixels a second.
///
/// The light may lie on a finer grid than the flow that carries it. The eye follows the light's
/// threads, which a coarser flow draws just as thin, and the flow is most of the work.
pub struct Gas {
    /// The flow's grid, the light's, and how many of the light's cells one of the flow's is across.
    grid: Grid,
    light: Grid,
    broad: usize,
    flow: Flow,
    ink: Ink,
    curl: Vec<f32>,
    pressure: Pressure,
    /// Whether a row of the flow, or one beside it, meets a body: the others are solved the short way.
    bodied: Vec<bool>,
    circles: Vec<f32>,
    /// How the broad currents pull on each column.
    currents: Vec<f32>,
    temper: Temper,
    time: f64,
    motes: Motes,
}

/// How the gas goes on by itself: see [`Gas::temper`].
#[derive(Clone, Copy)]
struct Temper {
    ink: f32,
    speed: f32,
    swirl: f32,
    lift: f32,
}

/// The parts [`Gas::at`] reads: 0 and 1 are the speed, from here the drift, and from here the ink.
pub const DRIFT: usize = 2;
pub const INK: usize = 4;

impl Gas {
    /// A still, dark gas whose light lies on `wide` by `high` cells, and its flow on cells `broad` (1 or 2) of those
    /// across. Each side is made up to what the solver can halve: a multiple of 8 across and of 2 down, 32 at least.
    pub fn new(wide: usize, high: usize, broad: usize) -> Self {
        let broad = broad.clamp(1, 2);
        let light = Grid::new(
            wide.clamp(32, 1280).next_multiple_of(8),
            high.clamp(32, 800).next_multiple_of(2),
        );
        let grid = Grid::new(light.size.wide / broad, light.size.high / broad);
        let cells = grid.open.len();
        Gas {
            broad,
            flow: Flow::new(grid.size),
            ink: Ink::new(light.size),
            curl: vec![0.0; cells],
            pressure: Pressure::new(grid.size.wide, grid.size.high),
            bodied: vec![false; grid.size.high],
            circles: Vec::new(),
            currents: vec![0.0; grid.size.wide],
            temper: Temper {
                ink: INK_LASTS,
                speed: SPEED_LASTS,
                swirl: SWIRL,
                lift: 0.0,
            },
            time: 0.0,
            motes: Motes::new(),
            grid,
            light,
        }
    }

    /// How many cells the light lies on, across and down.
    pub fn light_size(&self) -> (usize, usize) {
        (self.light.size.wide, self.light.size.high)
    }

    /// How many cells the flow and the drift lie on, across and down.
    pub fn flow_size(&self) -> (usize, usize) {
        (self.grid.size.wide, self.grid.size.high)
    }

    /// Pushes the gas round (`x`, `y`), `reach` wide, by (`vx`, `vy`), and lights it by a colour.
    pub fn push(&mut self, x: f32, y: f32, vx: f32, vy: f32, reach: f32, color: [f32; 3]) {
        let (vx, vy) = (speed(vx) / self.grid.cell, speed(vy) / self.grid.cell);
        if vx != 0.0 || vy != 0.0 {
            let (u, v) = (&mut self.flow.u, &mut self.flow.v);
            self.grid
                .bell(x, y, reach, |piece| shove(u, v, &piece, |_, _| (vx, vy)));
        }
        if let Some(light) = light(color) {
            let ink = &mut self.ink.held;
            self.light
                .bell(x, y, reach, |piece| shine(ink, &piece, light));
        }
    }

    /// Blows the gas away from (`x`, `y`) on every side, hardest at `reach` / 2 from it.
    pub fn burst(&mut self, x: f32, y: f32, blow: f32, reach: f32) {
        let blow = speed(blow) / self.grid.cell;
        let (u, v) = (&mut self.flow.u, &mut self.flow.v);
        self.grid
            .bell(x, y, reach, |piece| shove(u, v, &piece, outward(blow)));
    }

    /// Draws the gas in towards (`x`, `y`) by `pull` and round it by `spin`, both in pixels a second.
    pub fn well(&mut self, x: f32, y: f32, pull: f32, spin: f32, reach: f32) {
        let (pull, spin) = (speed(pull) / self.grid.cell, speed(spin) / self.grid.cell);
        let (u, v) = (&mut self.flow.u, &mut self.flow.v);
        self.grid.bell(x, y, reach, |piece| {
            shove(u, v, &piece, |dx, dy| {
                let near = inverse_root(fused(dx, dx, dy * dy).max(1.0));
                (
                    (-dx * pull - dy * spin) * near,
                    (-dy * pull + dx * spin) * near,
                )
            });
        });
    }

    /// Pushes the gas outward by `blow` along a ring round (`x`, `y`), and lights it by a colour: a shock's
    /// front. It is hardest `radius` from the middle, and nothing `width` nearer or further.
    pub fn ring(&mut self, x: f32, y: f32, radius: f32, width: f32, blow: f32, color: [f32; 3]) {
        let blow = speed(blow) / self.grid.cell;
        if blow != 0.0 {
            let (u, v) = (&mut self.flow.u, &mut self.flow.v);
            self.grid.ring(x, y, radius, width, |piece| {
                shove(u, v, &piece, outward(blow))
            });
        }
        if let Some(light) = light(color) {
            let ink = &mut self.ink.held;
            self.light
                .ring(x, y, radius, width, |piece| shine(ink, &piece, light));
        }
    }

    /// From now on: how long `ink` and `speed` last, in seconds (each falls to a third in that time), how much of
    /// the small swirls comes back, and how fast lit gas rises, in pixels a second each second for a light of 1.
    pub fn temper(&mut self, ink: f32, speed: f32, swirl: f32, lift: f32) {
        let sound = |value: f32, least: f32, most: f32, was: f32| {
            if value.is_finite() {
                value.clamp(least, most)
            } else {
                was
            }
        };
        self.temper = Temper {
            ink: sound(ink, 0.05, LONGEST_LASTS, self.temper.ink),
            speed: sound(speed, 0.05, LONGEST_LASTS, self.temper.speed),
            swirl: sound(swirl, 0.0, MOST_SWIRL, self.temper.swirl),
            lift: sound(lift, -MOST_LIFT, MOST_LIFT, self.temper.lift),
        };
    }

    /// Makes round bodies solid, each three floats (x, y, radius), in place of the ones before: the gas parts round them.
    pub fn bodies(&mut self, circles: &[f32]) {
        if circles == self.circles {
            return;
        }
        self.circles = circles.to_vec();
        self.grid.bodies(circles);
        self.light.bodies(circles);
        let Size { wide, high } = self.grid.size;
        for y in 0..high {
            let rows = y.saturating_sub(1) * wide..(y + 2).min(high) * wide;
            self.bodied[y] = self.grid.open[rows].contains(&0.0);
        }
        self.pressure.open(&self.grid.open);
    }

    /// Throws motes: see [`Spray`].
    pub fn spray(&mut self, spray: &Spray) {
        self.motes.spray(spray);
    }

    /// Keeps `count` motes wandering the whole sky, each reborn elsewhere when it ages or leaves. They are
    /// dim until lit gas or fast gas is round them.
    pub fn wander(&mut self, count: usize) {
        self.motes.wander(count);
    }

    /// Learns how much of a mote's light shows, in percent, in each of `wide` by `high` squares `cell` pixels
    /// across from the top left (all of it beyond them), and the `floor` under which motes fade out.
    pub fn shade(&mut self, percent: Vec<u8>, wide: usize, high: usize, cell: f32, floor: f32) {
        self.motes.shade(percent, wide, high, cell, floor);
    }

    /// Lets `seconds` pass, at most [`LONGEST_STEP`].
    pub fn step(&mut self, seconds: f32) {
        let dt = if seconds.is_finite() {
            seconds.clamp(0.0, LONGEST_STEP)
        } else {
            return;
        };
        self.time += f64::from(dt);
        self.stir(dt);
        self.settle();
        self.motes.step(dt, &self.grid, &self.flow.held);
        self.carry(dt);
    }

    /// Slow broad currents, so the gas is never quite still; the small swirls the grid smooths away, given back; and the rise of lit gas.
    fn stir(&mut self, dt: f32) {
        let Size { wide, high } = self.grid.size;
        let inner = wide - 2;
        let pull = CURRENT / self.grid.cell * dt;
        let t = (self.time * 0.11) as f32 % TURNS;
        for (x, down) in self.currents.iter_mut().enumerate() {
            let x = x as f32 * 9.7 / wide as f32;
            *down = pull * 0.8 * ((x - t * 1.3).cos() + 0.6 * (x * 1.9 + t).sin());
        }
        for y in 1..high - 1 {
            let row = y * wide + 1;
            let left = &self.flow.v[row - 1..][..inner];
            let right = &self.flow.v[row + 1..][..inner];
            let above = &self.flow.u[row - wide..][..inner];
            let below = &self.flow.u[row + wide..][..inner];
            let curl = &mut self.curl[row..][..inner];
            for i in 0..inner {
                curl[i] = 0.5 * ((right[i] - left[i]) - (below[i] - above[i]));
            }
        }
        let swirl = self.temper.swirl * dt;
        let lift = -self.temper.lift / self.grid.cell * dt;
        for y in 1..high - 1 {
            let row = y * wide + 1;
            let across = {
                let y = y as f32 * 7.1 / high as f32;
                pull * ((y + t).sin() + 0.6 * (y * 2.3 - t * 1.7).sin())
            };
            let curl = &self.curl[row..][..inner];
            let left = &self.curl[row - 1..][..inner];
            let right = &self.curl[row + 1..][..inner];
            let above = &self.curl[row - wide..][..inner];
            let below = &self.curl[row + wide..][..inner];
            let currents = &self.currents[1..][..inner];
            let u = &mut self.flow.u[row..][..inner];
            let v = &mut self.flow.v[row..][..inner];
            for i in 0..inner {
                let gx = 0.5 * (right[i].abs() - left[i].abs());
                let gy = 0.5 * (below[i].abs() - above[i].abs());
                let push = swirl * curl[i] * inverse_root(fused(gx, gx, fused(gy, gy, 1e-8)));
                u[i] += fused(gy, push, across);
                v[i] += fused(-gx, push, currents[i]);
            }
            if lift != 0.0 {
                for (i, v) in v.iter_mut().enumerate() {
                    let ink = self.ink.held
                        [(y * self.broad) * self.light.size.wide + (i + 1) * self.broad];
                    let [red, green, blue, _] = ink.four().floats();
                    *v = fused(lift, red + green + blue, *v);
                }
            }
        }
    }

    /// Makes the flow keep its volume: solves for the pressure its crowding makes and takes that push off.
    fn settle(&mut self) {
        let Size { wide, high } = self.grid.size;
        let inner = wide - 2;
        for y in 0..high {
            if self.bodied[y] {
                let row = y * wide..(y + 1) * wide;
                let open = &self.grid.open[row.clone()];
                for ((u, v), open) in self.flow.u[row.clone()]
                    .iter_mut()
                    .zip(&mut self.flow.v[row])
                    .zip(open)
                {
                    *u *= open;
                    *v *= open;
                }
            }
        }
        let crowding = self.pressure.crowding();
        for y in 1..high - 1 {
            let row = y * wide + 1;
            spread(
                &self.flow.u,
                &self.flow.v,
                wide,
                y,
                &mut crowding[row..][..inner],
            );
            if self.bodied[y] {
                for (crowding, open) in crowding[row..][..inner]
                    .iter_mut()
                    .zip(&self.grid.open[row..])
                {
                    *crowding *= open;
                }
            }
        }
        self.pressure.solve(CYCLES);
        let p = self.pressure.pressure();
        for y in 1..high - 1 {
            let row = y * wide + 1;
            let here = &p[row..][..inner];
            let left = &p[row - 1..][..inner];
            let right = &p[row + 1..][..inner];
            let above = &p[row - wide..][..inner];
            let below = &p[row + wide..][..inner];
            let u = &mut self.flow.u[row..][..inner];
            let v = &mut self.flow.v[row..][..inner];
            if self.bodied[y] {
                let open = &self.grid.open;
                let (o, ol, or) = (
                    &open[row..][..inner],
                    &open[row - 1..][..inner],
                    &open[row + 1..][..inner],
                );
                let (oa, ob) = (&open[row - wide..][..inner], &open[row + wide..][..inner]);
                for i in 0..inner {
                    // A solid neighbour pushes back as hard as it is pushed.
                    u[i] -=
                        0.5 * o[i] * ((right[i] - here[i]) * or[i] + (here[i] - left[i]) * ol[i]);
                    v[i] -=
                        0.5 * o[i] * ((below[i] - here[i]) * ob[i] + (here[i] - above[i]) * oa[i]);
                }
            } else {
                for i in 0..inner {
                    u[i] = fused(-0.5, right[i] - left[i], u[i]);
                    v[i] = fused(-0.5, below[i] - above[i], v[i]);
                }
            }
        }
        for ((flow, u), v) in self
            .flow
            .held
            .iter_mut()
            .zip(&self.flow.u)
            .zip(&self.flow.v)
        {
            let [_, _, across, down] = flow.floats();
            *flow = Four::new([*u, *v, across, down]);
        }
    }

    /// Carries everything along the flow, and lets it fade.
    fn carry(&mut self, dt: f32) {
        // The ink goes first, on the flow as it is now.
        let stream = Stream {
            u: &self.flow.u,
            v: &self.flow.v,
            size: self.grid.size,
            broad: self.broad,
            dt,
        };
        self.ink.carry(
            &stream,
            Four::all((-dt / self.temper.ink).exp()),
            Four::all(MOST_INK),
        );

        let slows = (-dt / self.temper.speed).exp();
        let home = (-dt / DRIFT_LASTS).exp();
        let (most_speed, most_drift) = (MOST_SPEED / self.grid.cell, MOST_DRIFT / self.grid.cell);
        self.flow.carry(
            dt,
            Four::new([slows, slows, home, home]),
            Four::new([most_speed, most_speed, most_drift, most_drift]),
        );
    }

    /// Writes the state as the GPU keeps it: each of the flow's cells' drift in design pixels as two half floats, each
    /// of the light's cells' ink as its square root in ten bits a channel, both row by row from the top, and the
    /// motes that show, [`crate::MOTE_WORDS`] each. Returns how many motes it wrote.
    pub fn pack(&self, drift: &mut [u32], ink: &mut [u32], motes: &mut [u32]) -> usize {
        pack::drift(&self.flow.held, self.grid.cell, drift);
        pack::ink(&self.ink.held, ink);
        self.motes.pack(&self.light, &self.ink.held, motes)
    }

    /// What the cell at (`x`, `y`) holds: `part` 0 and 1 its speed in pixels a second, [`DRIFT`] on its drift in pixels, [`INK`] on its light. For the tests.
    pub fn at(&self, x: f32, y: f32, part: usize) -> f32 {
        let grid = if part < INK { &self.grid } else { &self.light };
        let Size { wide, high } = grid.size;
        let c = ((y / grid.cell) as usize).min(high - 1) * wide
            + ((x / grid.cell) as usize).min(wide - 1);
        match part {
            0 => self.flow.u[c] * grid.cell,
            1 => self.flow.v[c] * grid.cell,
            2 | 3 => self.flow.held[c].floats()[part] * grid.cell,
            _ => self.ink.held[c].four().floats()[part - INK],
        }
    }

    /// How far the flow is from keeping its volume, the mean over the cells: 0 would be perfect. For the tests.
    pub fn leak(&self) -> f32 {
        let Size { wide, high } = self.grid.size;
        let mut row = vec![0.0; wide - 2];
        let mut sum = 0.0;
        for y in 2..high - 2 {
            spread(&self.flow.u, &self.flow.v, wide, y, &mut row);
            sum += row[1..wide - 3].iter().map(|x| x.abs()).sum::<f32>();
        }
        sum / (wide * high) as f32
    }
}

/// Pushes a row's piece of a shape by what `by` makes of how far off each cell lies.
#[inline(always)]
fn shove(u: &mut [f32], v: &mut [f32], piece: &Piece, by: impl Fn(f32, f32) -> (f32, f32)) {
    let count = piece.shares.len();
    let (u, v) = (&mut u[piece.at..][..count], &mut v[piece.at..][..count]);
    for i in 0..count {
        let (du, dv) = by(piece.dx + i as i32 as f32, piece.dy);
        u[i] = fused(du, piece.shares[i], u[i]);
        v[i] = fused(dv, piece.shares[i], v[i]);
    }
}

/// Away from the middle at `blow`, whichever side a cell lies on.
fn outward(blow: f32) -> impl Fn(f32, f32) -> (f32, f32) {
    move |dx, dy| {
        let near = inverse_root(fused(dx, dx, dy * dy).max(1e-6)) * blow;
        (dx * near, dy * near)
    }
}

/// Lights a row's piece of a shape.
#[inline(always)]
fn shine(ink: &mut [Half], piece: &Piece, light: Four) {
    for (ink, share) in ink[piece.at..].iter_mut().zip(piece.shares) {
        *ink = ink.four().and(light, Four::all(*share)).into();
    }
}

/// How much more flows out of each cell of row `y` than into it, the edge's cells left out.
fn spread(u: &[f32], v: &[f32], wide: usize, y: usize, to: &mut [f32]) {
    let inner = wide - 2;
    let row = y * wide + 1;
    let left = &u[row - 1..][..inner];
    let right = &u[row + 1..][..inner];
    let above = &v[row - wide..][..inner];
    let below = &v[row + wide..][..inner];
    let to = &mut to[..inner];
    for i in 0..inner {
        to[i] = 0.5 * ((right[i] - left[i]) + (below[i] - above[i]));
    }
}

/// A push's speed, kept to what a float can add up a whole step long.
fn speed(asked: f32) -> f32 {
    if asked.is_finite() {
        asked.clamp(-1e6, 1e6)
    } else {
        0.0
    }
}

/// A light to add, or none when it adds nothing.
fn light(color: [f32; 3]) -> Option<Four> {
    let [red, green, blue] = color.map(|c| {
        if c.is_finite() {
            c.clamp(0.0, 1e3)
        } else {
            0.0
        }
    });
    (red + green + blue > 0.0).then(|| Four::new([red, green, blue, 0.0]))
}

/// The longest step, in seconds: a stall is let go rather than made up for.
pub const LONGEST_STEP: f32 = 0.07;

/// Trips of the pressure's solving in a step.
const CYCLES: usize = 1;

/// How hard the broad currents pull, in pixels a second each second, and how much of the small swirls comes back.
const CURRENT: f32 = 7.0;
const SWIRL: f32 = 5.0;
const MOST_SWIRL: f32 = 40.0;

/// After this the currents' slow turning starts over, so it stays fine however long the app runs: 20 pi, at which all its waves meet.
const TURNS: f32 = 62.831_853;

/// The hardest lit gas can be told to rise or sink, in pixels a second each second.
const MOST_LIFT: f32 = 4_000.0;

/// How long a push, a drag from home and a light last, in seconds: each falls to a third in that time.
const SPEED_LASTS: f32 = 3.2;
const DRIFT_LASTS: f32 = 6.0;
const INK_LASTS: f32 = 3.4;

/// The longest a light or a push can be told to last, in seconds. The light is kept in half floats, which
/// would round a slower fade away and never go dark.
const LONGEST_LASTS: f32 = 20.0;

/// The fastest the gas ever goes, in pixels a second: the whole sky's width in a sixth of a second.
const MOST_SPEED: f32 = 8_000.0;

/// The furthest a drift is told, in pixels: more than the sky is wide.
const MOST_DRIFT: f32 = 4_000.0;

/// The most light a cell holds in each colour.
pub const MOST_INK: f32 = 1.5;
