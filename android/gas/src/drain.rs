//! Where the gas is drawn out of the sky: a drain swallows what reaches it, and the rest comes after it from all round.

use crate::carry::Light;
use crate::crew::Rows;
use crate::fine::FINER;
use crate::grid::{Grid, Room, Size};
use crate::lanes::{Four, Half, One};

/// A round hole in the sky.
pub struct Drain {
    x: f32,
    y: f32,
    reach: f32,
    /// How fast the gas goes in over its rim, in pixels a second.
    speed: f32,
    /// The light of each colour that it swallowed in the last step, over its area in pixels, a second.
    pub drunk: [f32; 3],
}

impl Drain {
    /// One at a place, with its reach and its speed, all in pixels. What makes no sense draws nothing.
    pub fn new([x, y, reach, speed]: [f32; 4]) -> Self {
        let sound = (x + y + reach + speed).is_finite() && reach > 0.0;
        Drain {
            x,
            y,
            reach: reach.clamp(1.0, WIDEST),
            speed: if sound {
                speed.clamp(0.0, FASTEST)
            } else {
                0.0
            },
            drunk: [0.0; 3],
        }
    }

    /// Adds each cell of the `grid` it draws from to `drained`, with the share of the cell's gas that has to leave in a second.
    pub fn lay(&self, grid: &Grid, drained: &mut Vec<(usize, f32)>) {
        if self.speed == 0.0 {
            return;
        }
        // A bell this wide holds as much as half its round does, and what goes in over the rim has to leave there.
        let most = 4.0 * self.speed / self.reach;
        let all = Rows {
            top: 0,
            foot: grid.size.high,
        };
        let mut room = Room::new(grid.size.wide);
        grid.bell(all, &mut room, [self.x, self.y, self.reach], |piece| {
            let cells = piece.shares.iter().enumerate();
            drained.extend(cells.map(|(i, share)| (piece.at + i, most * share)));
        });
    }

    /// Whether a mote at (`x`, `y`) is gone.
    pub fn takes(&self, x: f32, y: f32) -> bool {
        let near = self.reach * THROAT;
        self.speed > 0.0 && (x - self.x).powi(2) + (y - self.y).powi(2) < near * near
    }

    /// Swallows the light that came to it in `dt` seconds: its colour, on cells `cell` pixels across, and how thick that lies.
    pub fn drink(&mut self, dt: f32, cell: f32, ink: &mut Light<Half>, thick: &mut Light<One>) {
        self.drunk = [0.0; 3];
        if self.speed == 0.0 || dt <= 0.0 {
            return;
        }
        let mut gone = Four::NONE;
        self.over(ink.size, cell, dt, |c, keeps| {
            let was = ink.held[c].four();
            let left = was * Four::all(keeps);
            gone = gone + (was - left);
            ink.held[c] = left.into();
        });
        self.over(thick.size, cell / FINER as f32, dt, |c, keeps| {
            thick.held[c] = One::from(thick.held[c].float() * keeps);
        });
        let [red, green, blue, _] = gone.floats();
        self.drunk = [red, green, blue].map(|light| light * cell * cell / dt);
    }

    /// Tells `each` cell of a grid of `size` near it, and what `dt` seconds leave of its light.
    fn over(&self, size: Size, cell: f32, dt: f32, mut each: impl FnMut(usize, f32)) {
        let (x, y, r) = (self.x / cell - 0.5, self.y / cell - 0.5, self.reach / cell);
        let span = |middle: f32, end: usize| {
            let from = (middle - r * SPAN).max(0.0) as usize;
            from..((middle + r * SPAN + 1.0).max(0.0) as usize).min(end)
        };
        let hard = dt * GULPS * (self.speed / GULPS_FULLY).min(1.0);
        let bell = |i: usize, middle: f32| {
            let off = (i as f32 - middle) / r;
            (-2.0 * off * off).exp()
        };
        let columns = span(x, size.wide);
        let across: Vec<f32> = columns.clone().map(|ix| bell(ix, x)).collect();
        for iy in span(y, size.high) {
            let down = hard * bell(iy, y);
            for (ix, across) in columns.clone().zip(&across) {
                // Close to what an exponential leaves, and never below nothing.
                let goes = down * across;
                each(iy * size.wide + ix, 1.0 / (1.0 + goes + 0.5 * goes * goes));
            }
        }
    }
}

/// The widest a drain reaches and the fastest it draws, in pixels and in pixels a second.
const WIDEST: f32 = 200.0;
const FASTEST: f32 = 2_000.0;

/// How near its middle a mote is gone, as a share of its reach.
const THROAT: f32 = 0.6;

/// How far out it swallows light, in reaches.
const SPAN: f32 = 1.4;

/// How often in a second the light at its middle falls to a third, and from what speed on.
const GULPS: f32 = 30.0;
const GULPS_FULLY: f32 = 120.0;
