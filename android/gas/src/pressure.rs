//! The pressure that keeps the gas's volume.
//!
//! A push has to be felt across the whole sky within its own step, or the gas crowds. Relaxing the
//! fine grid alone carries news one cell a round, so this is a multigrid: what the fine grid cannot
//! settle is handed to one half as fine, and so on down to a handful of cells, and the answers come
//! back up (a V-cycle). Each step starts from the last one's pressure, so one cycle a step is enough.

use crate::lanes::{Four, fused};

/// One side of a level's grid: how its cells lie along it, in cells of the finest grid.
///
/// A side of an odd number of cells leaves the last cell of the level above half its width. Where each
/// cell's middle truly lies is what keeps such a level as good as the others.
struct Side {
    /// Each cell's middle; the first and the last are the edge's.
    middles: Vec<f32>,
    /// How much more readily the pressure passes from each cell to the next than between two cells a full cell apart.
    ease: Vec<f32>,
    /// For each cell, how far its middle lies on the way from the middle of the coarser cell it is in to that of the next one on its side.
    lean: Vec<f32>,
}

impl Side {
    /// The side of the finest grid, `cells` long inside its edge.
    fn finest(cells: usize) -> Side {
        Side::of((0..cells + 2).map(|i| i as f32).collect(), 1.0)
    }

    fn of(middles: Vec<f32>, size: f32) -> Side {
        let ease = middles
            .windows(2)
            .map(|pair| size / (pair[1] - pair[0]))
            .chain([0.0])
            .collect();
        Side {
            lean: vec![0.0; middles.len()],
            middles,
            ease,
        }
    }

    /// The side of a level whose cells are `size` of the finest across, and learns how this one's cells lie in it.
    fn coarser(&mut self, cells: usize, size: f32) -> Side {
        let end = cells as f32 + 0.5;
        let count = (self.middles.len() - 2).div_ceil(2);
        let middle = |i: usize| {
            let from = size * (i - 1) as f32 + 0.5;
            0.5 * (from + (from + size).min(end))
        };
        let middles: Vec<f32> = [0.0]
            .into_iter()
            .chain((1..=count).map(middle))
            .chain([cells as f32 + 1.0])
            .collect();
        for i in 1..self.middles.len() - 1 {
            let own = i.div_ceil(2);
            let next = if i % 2 == 1 { own - 1 } else { own + 1 };
            self.lean[i] = (self.middles[i] - middles[own]) / (middles[next] - middles[own]);
        }
        Side::of(middles, size)
    }
}

/// One grid of the ladder. The outermost ring of cells is the open edge, always at no pressure.
struct Level {
    wide: usize,
    high: usize,
    across: Side,
    down: Side,
    pressure: Vec<f32>,
    /// How much more flows out of each cell than in: what the pressure has to answer.
    crowding: Vec<f32>,
    /// How open the way is from each cell to the one right of it and to the one below, 0 to 1.
    right: Vec<f32>,
    below: Vec<f32>,
    /// The sum of a cell's four ways, and one over it: 0 in a body.
    ways: Vec<f32>,
    share: Vec<f32>,
    /// Whether a row has any way that is not wide open: the others are solved the short way.
    bodied: Vec<bool>,
}

/// Solves for the pressure on a grid of any size, round whatever is solid.
pub struct Pressure {
    levels: Vec<Level>,
    rows: Rows,
}

/// Room for a row or two while it is worked on.
struct Rows {
    fresh: Vec<f32>,
    upper: Vec<f32>,
    lower: Vec<f32>,
    /// How far each cell of a row moves to its new value: every other cell, [`OVER`] of the way.
    turns: [Vec<f32>; 2],
}

impl Pressure {
    /// A grid of `wide` by `high` cells, its open edge included.
    pub fn new(wide: usize, high: usize) -> Self {
        let mut levels = vec![Level::new(Side::finest(wide - 2), Side::finest(high - 2))];
        let mut size = 1.0;
        while let Some(last) = levels
            .last_mut()
            .filter(|last| last.wide.min(last.high) - 2 > COARSEST)
        {
            size *= 2.0;
            let coarser = Level::new(
                last.across.coarser(wide - 2, size),
                last.down.coarser(high - 2, size),
            );
            levels.push(coarser);
        }
        let turn = |odd: usize| {
            (0..wide + 2)
                .map(|i| if i % 2 == odd { OVER } else { 0.0 })
                .collect()
        };
        let row = vec![0.0; wide + 2];
        let mut made = Pressure {
            levels,
            rows: Rows {
                fresh: row.clone(),
                upper: row.clone(),
                lower: row,
                turns: [turn(0), turn(1)],
            },
        };
        made.open(&vec![1.0; wide * high]);
        made
    }

    /// Learns which cells are open (1) and which are solid (0).
    pub fn open(&mut self, open: &[f32]) {
        let (wide, high) = (self.levels[0].wide, self.levels[0].high);
        let first = &mut self.levels[0];
        for y in 0..high {
            for x in 0..wide {
                let c = y * wide + x;
                let inner = (1..high - 1).contains(&y);
                let within = (1..wide - 1).contains(&x);
                first.right[c] = if inner && x + 1 < wide {
                    open[c] * open[c + 1]
                } else {
                    0.0
                };
                first.below[c] = if within && y + 1 < high {
                    open[c] * open[c + wide]
                } else {
                    0.0
                };
            }
        }
        first.weigh();
        for k in 1..self.levels.len() {
            let (finer, coarser) = self.levels.split_at_mut(k);
            coarser[0].gather_ways(&finer[k - 1]);
            coarser[0].weigh();
        }
        for (p, open) in self.levels[0].pressure.iter_mut().zip(open) {
            *p *= open;
        }
    }

    /// Where the caller writes how crowded each cell gets before [`solve`](Self::solve).
    pub fn crowding(&mut self) -> &mut [f32] {
        &mut self.levels[0].crowding
    }

    /// The pressure as it was last solved.
    pub fn pressure(&self) -> &[f32] {
        &self.levels[0].pressure
    }

    /// Betters the pressure by `cycles` trips down the ladder and up.
    pub fn solve(&mut self, cycles: usize) {
        for _ in 0..cycles {
            cycle(&mut self.levels, &mut self.rows);
        }
    }

    /// What the pressure leaves unanswered, as a root mean square over the cells. For the tests and the bench.
    pub fn unanswered(&self) -> f32 {
        let level = &self.levels[0];
        let mut row = vec![0.0; level.wide];
        let mut sum = 0.0f64;
        for y in 1..level.high - 1 {
            level.remainder(y, &mut row);
            sum += row[1..level.wide - 1]
                .iter()
                .map(|r| f64::from(r * r))
                .sum::<f64>();
        }
        (sum / ((level.wide - 2) * (level.high - 2)) as f64).sqrt() as f32
    }
}

/// One trip: relax, hand what is left down, take the answer back, relax again.
fn cycle(levels: &mut [Level], rows: &mut Rows) {
    let Some((level, coarser)) = levels.split_first_mut() else {
        return;
    };
    if coarser.is_empty() {
        for _ in 0..LAST_ROUNDS {
            level.relax(rows);
        }
        return;
    }
    level.relax(rows);
    level.hand_down(&mut coarser[0], rows);
    coarser[0].pressure.fill(0.0);
    cycle(coarser, rows);
    level.take_back(&coarser[0], rows);
    level.relax(rows);
}

impl Level {
    fn new(across: Side, down: Side) -> Self {
        let (wide, high) = (across.middles.len(), down.middles.len());
        let cells = vec![0.0; wide * high];
        Level {
            wide,
            high,
            across,
            down,
            pressure: cells.clone(),
            crowding: cells.clone(),
            right: cells.clone(),
            below: cells.clone(),
            ways: cells.clone(),
            share: cells,
            bodied: vec![false; high],
        }
    }

    /// Works out what each cell's ways come to, once they are known.
    fn weigh(&mut self) {
        let wide = self.wide;
        for y in 1..self.high - 1 {
            for c in y * wide + 1..(y + 1) * wide - 1 {
                self.ways[c] =
                    self.right[c] + self.right[c - 1] + self.below[c] + self.below[c - wide];
                self.share[c] = if self.ways[c] > 1e-6 {
                    1.0 / self.ways[c]
                } else {
                    0.0
                };
            }
            let row = y * wide..(y + 1) * wide - 1;
            self.bodied[y] = self.right[row.clone()].iter().any(|&w| w != 1.0)
                || self.below[row.start + 1..row.end].iter().any(|&w| w != 1.0)
                || self.below[row.start + 1 - wide..row.end - wide]
                    .iter()
                    .any(|&w| w != 1.0);
        }
    }

    /// Takes over a `finer` level's ways, two to each of its own.
    fn gather_ways(&mut self, finer: &Level) {
        let (wide, high) = (self.wide, self.high);
        for y in 1..high - 1 {
            for x in 0..wide - 1 {
                let from = (2 * x).min(finer.wide - 2);
                let open = |row: usize| {
                    if row < finer.high - 1 {
                        finer.right[row * finer.wide + from] / finer.across.ease[from]
                    } else {
                        0.0
                    }
                };
                self.right[y * wide + x] =
                    0.5 * (open(2 * y - 1) + open(2 * y)) * self.across.ease[x];
            }
        }
        for y in 0..high - 1 {
            for x in 1..wide - 1 {
                let from = (2 * y).min(finer.high - 2);
                let open = |column: usize| {
                    if column < finer.wide - 1 {
                        finer.below[from * finer.wide + column] / finer.down.ease[from]
                    } else {
                        0.0
                    }
                };
                self.below[y * wide + x] =
                    0.5 * (open(2 * x - 1) + open(2 * x)) * self.down.ease[y];
            }
        }
    }

    /// Brings every cell nearer to what its neighbours ask of it: first the odd ones, then the even ones, row on the heels of row so the memory is read once.
    fn relax(&mut self, rows: &mut Rows) {
        for y in 1..self.high - 1 {
            self.relax_row(y, 0, rows);
            if y > 1 {
                self.relax_row(y - 1, 1, rows);
            }
        }
        self.relax_row(self.high - 2, 1, rows);
    }

    fn relax_row(&mut self, y: usize, colour: usize, rows: &Rows) {
        let wide = self.wide;
        let inner = wide - 2;
        let row = y * wide;
        let (above, rest) = self.pressure.split_at_mut(row);
        let (here, below) = rest.split_at_mut(wide);
        let up = &above[row - wide + 1..][..inner];
        let down = &below[1..][..inner];
        let crowding = &self.crowding[row + 1..][..inner];
        let turn = &rows.turns[(y + colour) % 2][..inner];
        // A cell of this turn asks only cells of the other, so neither the order nor going over some twice matters.
        if self.bodied[y] {
            let to_right = &self.right[row + 1..][..inner];
            let to_left = &self.right[row..][..inner];
            let to_below = &self.below[row + 1..][..inner];
            let to_above = &self.below[row + 1 - wide..][..inner];
            let share = &self.share[row + 1..][..inner];
            for i in fours(inner) {
                let at = Four::load(here, i + 1);
                let sum = (Four::load(to_left, i) * Four::load(here, i))
                    .and(Four::load(to_right, i), Four::load(here, i + 2));
                let sum = sum
                    + (Four::load(to_above, i) * Four::load(up, i))
                        .and(Four::load(to_below, i), Four::load(down, i));
                let fresh = (sum - Four::load(crowding, i)) * Four::load(share, i);
                at.and(fresh - at, Four::load(turn, i)).store(here, i + 1);
            }
        } else {
            let quarter = Four::all(0.25);
            let relaxed = |here: &[f32], i: usize| {
                let at = Four::load(here, i + 1);
                let sum = (Four::load(here, i) + Four::load(here, i + 2))
                    + (Four::load(up, i) + Four::load(down, i));
                let fresh = (sum - Four::load(crowding, i)) * quarter;
                at.and(fresh - at, Four::load(turn, i))
            };
            let mut i = 0;
            while i + 8 <= inner {
                let (first, second) = (relaxed(here, i), relaxed(here, i + 4));
                first.store(here, i + 1);
                second.store(here, i + 5);
                i += 8;
            }
            while i < inner {
                let last = i.min(inner - 4);
                relaxed(here, last).store(here, last + 1);
                i += 4;
            }
        }
    }

    /// What row `y` leaves unanswered, into `row`.
    fn remainder(&self, y: usize, row: &mut [f32]) {
        let wide = self.wide;
        let inner = wide - 2;
        let at = y * wide + 1;
        let p = &self.pressure;
        let here = &p[at - 1..][..wide];
        let up = &p[at - wide..][..inner];
        let down = &p[at + wide..][..inner];
        let crowding = &self.crowding[at..][..inner];
        let row = &mut row[1..][..inner];
        if self.bodied[y] {
            let to_right = &self.right[at..][..inner];
            let to_left = &self.right[at - 1..][..inner];
            let to_below = &self.below[at..][..inner];
            let to_above = &self.below[at - wide..][..inner];
            let ways = &self.ways[at..][..inner];
            for i in fours(inner) {
                let sum = (Four::load(to_left, i) * Four::load(here, i))
                    .and(Four::load(to_right, i), Four::load(here, i + 2));
                let sum = sum
                    + (Four::load(to_above, i) * Four::load(up, i))
                        .and(Four::load(to_below, i), Four::load(down, i));
                (Four::load(crowding, i) - sum)
                    .and(Four::load(ways, i), Four::load(here, i + 1))
                    .store(row, i);
            }
        } else {
            let four = Four::all(4.0);
            for i in fours(inner) {
                let sum = (Four::load(here, i) + Four::load(here, i + 2))
                    + (Four::load(up, i) + Four::load(down, i));
                (Four::load(crowding, i) - sum)
                    .and(four, Four::load(here, i + 1))
                    .store(row, i);
            }
        }
    }

    /// Hands what is still unanswered to the `coarser` level, four cells to each of its own.
    fn hand_down(&self, coarser: &mut Level, rows: &mut Rows) {
        let across = coarser.wide - 2;
        rows.upper[self.wide - 1..].fill(0.0);
        rows.lower[self.wide - 1..].fill(0.0);
        for y in 1..coarser.high - 1 {
            self.remainder(2 * y - 1, &mut rows.upper);
            if 2 * y < self.high - 1 {
                self.remainder(2 * y, &mut rows.lower);
            } else {
                rows.lower.fill(0.0);
            }
            let to = &mut coarser.crowding[y * coarser.wide + 1..][..across];
            let upper = rows.upper[1..][..across * 2].as_chunks::<2>().0;
            let lower = rows.lower[1..][..across * 2].as_chunks::<2>().0;
            for ((to, a), b) in to.iter_mut().zip(upper).zip(lower) {
                *to = (a[0] + a[1]) + (b[0] + b[1]);
            }
        }
    }

    /// Adds the `coarser` level's answer, blended between its cells.
    fn take_back(&mut self, coarser: &Level, rows: &mut Rows) {
        let wide = self.wide;
        let inner = wide - 2;
        let from = coarser.wide;
        for y in 1..self.high - 1 {
            let near = y.div_ceil(2);
            let far = if y % 2 == 1 { near - 1 } else { near + 1 };
            let near = &coarser.pressure[near * from..][..from];
            let far = &coarser.pressure[far * from..][..from];
            let lean = self.down.lean[y];
            let blend = &mut rows.fresh[..from];
            for i in 0..from {
                blend[i] = fused(far[i] - near[i], lean, near[i]);
            }
            let here = &mut self.pressure[y * wide + 1..][..inner];
            let pairs = inner / 2;
            let (left, middle, right) =
                (&blend[..pairs], &blend[1..][..pairs], &blend[2..][..pairs]);
            let (even, odd) = here.split_at_mut(pairs * 2);
            let leans = &self.across.lean[1..][..inner];
            for (i, (pair, lean)) in even
                .as_chunks_mut::<2>()
                .0
                .iter_mut()
                .zip(leans.as_chunks::<2>().0)
                .enumerate()
            {
                pair[0] += fused(left[i] - middle[i], lean[0], middle[i]);
                pair[1] += fused(right[i] - middle[i], lean[1], middle[i]);
            }
            if let [last] = odd {
                *last += fused(
                    blend[pairs] - blend[pairs + 1],
                    leans[inner - 1],
                    blend[pairs + 1],
                );
            }
            if self.bodied[y] {
                // No answer reaches into a body.
                for (p, ways) in here.iter_mut().zip(&self.ways[y * wide + 1..]) {
                    if *ways == 0.0 {
                        *p = 0.0;
                    }
                }
            }
        }
    }
}

/// Where each four of `count` starts; the last four go over some of the ones before when it does not come out even.
fn fours(count: usize) -> impl Iterator<Item = usize> {
    (0..count.div_ceil(4)).map(move |k| (k * 4).min(count - 4))
}

/// The coarsest grid is at most this many cells the short way, inside its edge, and takes this many rounds.
const COARSEST: usize = 7;
const LAST_ROUNDS: usize = 8;

/// How far a cell moves to what its neighbours ask: a little past it, which settles the ripples sooner.
const OVER: f32 = 1.15;

#[cfg(test)]
mod tests {
    use super::*;

    /// A lone push at the middle, as crowding on one side and thinning on the other.
    fn pushed(wide: usize, high: usize, open: Option<&[f32]>) -> Pressure {
        let mut solver = Pressure::new(wide, high);
        if let Some(open) = open {
            solver.open(open);
        }
        let middle = high / 2 * wide + wide / 2;
        for i in 0..6 {
            solver.crowding()[middle - 8 + i] = 1.0;
            solver.crowding()[middle + 8 - i] = -1.0;
        }
        solver.crowding()[high / 4 * wide + wide / 4] = 3.0;
        solver
    }

    /// How much each trip leaves of what it found, over some trips from a cold start.
    fn leaves(solver: &mut Pressure) -> f32 {
        let first = solver.unanswered();
        solver.solve(5);
        (solver.unanswered() / first).powf(0.2)
    }

    #[test]
    fn a_trip_answers_most_of_what_is_left_on_every_grid() {
        for (wide, high) in [
            (96, 60),
            (112, 70),
            (128, 80),
            (160, 100),
            (192, 120),
            (224, 140),
            (256, 160),
            (52, 33),
        ] {
            let left = leaves(&mut pushed(wide, high, None));
            assert!(left < 0.25, "{wide} x {high}: a trip leaves {left}");
        }
    }

    #[test]
    fn bodies_hold_it_up_only_a_little_wherever_they_are() {
        let mut worst = 0.0f32;
        for (wide, high) in [(96, 60), (112, 70), (128, 80), (160, 100), (52, 33)] {
            for turn in 0..60 {
                // Three bodies that wander over the grid from turn to turn, across its edges and each other.
                let mut open = vec![1.0; wide * high];
                for k in 0..3 {
                    let at = (turn * 3 + k) as f32;
                    let (cx, cy) = (
                        (at * 0.618).fract() * wide as f32,
                        (at * 0.414).fract() * high as f32,
                    );
                    let r = (2.0 + (at * 0.732).fract() * 11.0) * wide as f32 / 128.0;
                    for (c, open) in open.iter_mut().enumerate() {
                        let (dx, dy) = ((c % wide) as f32 - cx, (c / wide) as f32 - cy);
                        if dx * dx + dy * dy < r * r {
                            *open = 0.0;
                        }
                    }
                }
                let mut solver = Pressure::new(wide, high);
                solver.open(&open);
                for (c, (crowding, open)) in solver.crowding().iter_mut().zip(&open).enumerate() {
                    *crowding = ((c * 7919 % 211) as f32 / 105.0 - 1.0) * open;
                }
                solver.solve(4);
                let early = solver.unanswered();
                solver.solve(4);
                let left = (solver.unanswered() / early).powf(0.25);
                worst = worst.max(left);
            }
        }
        assert!(worst < 0.4, "a trip leaves {worst}");
    }
}
