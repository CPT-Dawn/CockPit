//! The gas's flow, and what it does by itself: it swirls, keeps its volume and is carried along by itself.

use crate::carry::Flow;
use crate::gas::Temper;
use crate::grid::{Grid, Size};
use crate::lanes::{Four, fused, inverse_root};
use crate::pressure::Pressure;

/// The flow on a [`Grid`], one thread's work while the others carry the light.
pub struct Air {
    pub flow: Flow,
    curl: Vec<f32>,
    pressure: Pressure,
    /// Whether a row of the flow, or one beside it, meets a body: the others are solved the short way.
    bodied: Vec<bool>,
    /// How the broad currents pull on each column.
    currents: Vec<f32>,
    /// The cells gas leaves the sky by, and the share of what each holds that does so in a second.
    pub drained: Vec<(usize, f32)>,
    time: f64,
}

impl Air {
    /// Still air.
    pub fn new(size: Size) -> Self {
        let Size { wide, high } = size;
        Air {
            flow: Flow::new(size),
            curl: vec![0.0; wide * high],
            pressure: Pressure::new(wide, high),
            bodied: vec![false; high],
            currents: vec![0.0; wide],
            drained: Vec::new(),
            time: 0.0,
        }
    }

    /// Learns what of the `grid` is solid.
    pub fn meet(&mut self, grid: &Grid) {
        let Size { wide, high } = grid.size;
        for (y, bodied) in self.bodied.iter_mut().enumerate() {
            let rows = y.saturating_sub(1) * wide..(y + 2).min(high) * wide;
            *bodied = grid.open[rows].contains(&0.0);
        }
        self.pressure.open(&grid.open);
    }

    /// Lets `dt` seconds pass. How fast the gas goes once it keeps its volume, before it is carried, is left in `steady`: what goes
    /// along with it by that neither crowds nor thins.
    pub fn go_on(&mut self, grid: &Grid, temper: &Temper, dt: f32, steady: &mut [Vec<f32>; 2]) {
        self.time += f64::from(dt);
        self.stir(grid, temper, dt);
        self.settle(grid);
        steady[0].copy_from_slice(&self.flow.u);
        steady[1].copy_from_slice(&self.flow.v);
        let slows = (-dt / temper.speed).exp();
        let home = (-dt / DRIFT_LASTS).exp();
        let (most_speed, most_drift) = (MOST_SPEED / grid.cell, MOST_DRIFT / grid.cell);
        self.flow.carry(
            dt,
            Four::new([slows, slows, home, home]),
            Four::new([most_speed, most_speed, most_drift, most_drift]),
        );
    }

    /// Slow broad currents, so the gas is never quite still; the small swirls the grid smooths away, given back.
    fn stir(&mut self, grid: &Grid, temper: &Temper, dt: f32) {
        let Size { wide, high } = grid.size;
        let inner = wide - 2;
        let pull = CURRENT / grid.cell * dt;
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
        let swirl = temper.swirl * dt;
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
        }
    }

    /// Makes the flow keep its volume: solves for the pressure its crowding makes and takes that push off.
    fn settle(&mut self, grid: &Grid) {
        let Size { wide, high } = grid.size;
        let inner = wide - 2;
        for y in 0..high {
            if self.bodied[y] {
                let row = y * wide..(y + 1) * wide;
                let open = &grid.open[row.clone()];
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
                for (crowding, open) in crowding[row..][..inner].iter_mut().zip(&grid.open[row..]) {
                    *crowding *= open;
                }
            }
        }
        // Where gas leaves, the flow has to crowd by as much: the pressure draws it there from all round.
        for (cell, leaves) in &self.drained {
            crowding[*cell] += leaves;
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
                let open = &grid.open;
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

    /// How far the flow is from keeping its volume, the mean over the cells: 0 would be perfect. For the tests.
    pub fn leak(&self, size: Size) -> f32 {
        let Size { wide, high } = size;
        let mut row = vec![0.0; wide - 2];
        let mut sum = 0.0;
        for y in 2..high - 2 {
            spread(&self.flow.u, &self.flow.v, wide, y, &mut row);
            sum += row[1..wide - 3].iter().map(|x| x.abs()).sum::<f32>();
        }
        sum / (wide * high) as f32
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

/// Trips of the pressure's solving in a step.
const CYCLES: usize = 1;

/// How hard the broad currents pull, in pixels a second each second.
const CURRENT: f32 = 7.0;

/// After this the currents' slow turning starts over, so it stays fine however long the app runs: 20 pi, at which all its waves meet.
const TURNS: f32 = 62.831_853;

/// How long a drag from home lasts, in seconds: it falls to a third in that time.
const DRIFT_LASTS: f32 = 6.0;

/// The fastest the gas ever goes, in pixels a second: the whole sky's width in a sixth of a second.
const MOST_SPEED: f32 = 8_000.0;

/// The furthest a drift is told, in pixels: more than the sky is wide.
const MOST_DRIFT: f32 = 4_000.0;
