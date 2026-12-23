//! Carrying: everything the gas holds goes along with its flow.
//!
//! Each cell looks back along the flow to where its gas was a step ago and takes what was there,
//! blended from the four cells round that place (Stam's semi-Lagrangian way), which never grows
//! anything. The blending also blurs. That is fine for the speed, but light would lose its threads,
//! so the ink is carried there and back as well, and half of what the round trip lost is given back
//! (MacCormack's scheme), never past what the four cells held.
//!
//! The light is carried twice: its colour on the flow's own cells, and how thick it lies on far finer
//! ones. The eye follows the threads and not their hue, and a thickness is one number a cell, so four
//! cells go through each instruction where a colour takes one to itself. See [`crate::fine`].
//!
//! Each cell only reads what the step before left, so the rows are shared out among a few threads.

use crate::crew::{Rows, crew};
use crate::grid::Size;
use crate::lanes::{Four, Half};

/// The places four neighbouring cells look at: for each the cell up and left of it, and how far past that one's middle it lies.
struct Look {
    cell: [i32; 4],
    across: [f32; 4],
    down: [f32; 4],
}

/// How far a grid's cells look at most, so that the four cells round any place are always there.
struct Bounds {
    wide: Four,
    right: Four,
    foot: Four,
    row: usize,
    cells: usize,
}

impl Bounds {
    fn new(size: Size, cells: usize) -> Self {
        assert!(
            size.wide >= 2 && size.high >= 2 && size.wide * size.high <= cells && cells < 1 << 23,
            "a grid of {size:?} in {cells} cells"
        );
        Bounds {
            wide: Four::all(size.wide as f32),
            right: Four::all(size.wide as f32 - 1.01),
            foot: Four::all(size.high as f32 - 1.01),
            row: size.wide,
            cells,
        }
    }

    #[inline(always)]
    fn look(&self, x: Four, y: Four) -> Look {
        let (x, y) = (
            x.most(Four::NONE).least(self.right),
            y.most(Four::NONE).least(self.foot),
        );
        let (left, top) = (x.floor(), y.floor());
        Look {
            cell: left.and(top, self.wide).whole(),
            across: (x - left).floats(),
            down: (y - top).floats(),
        }
    }

    /// The four cells round the place that cell `k` of the four looks at.
    #[inline(always)]
    fn round<T: Copy>(&self, of: &[T], look: &Look, k: usize) -> [T; 4] {
        assert!(of.len() == self.cells);
        let c = look.cell[k] as usize;
        // SAFETY: `look` keeps the place at least a hundredth of a cell inside the last column and row, whatever
        // it was asked for, so `c` and the cells right of it, below it and both are within the grid, which `new`
        // found to fit in `cells`.
        unsafe {
            [
                *of.get_unchecked(c),
                *of.get_unchecked(c + 1),
                *of.get_unchecked(c + self.row),
                *of.get_unchecked(c + self.row + 1),
            ]
        }
    }
}

impl Look {
    #[inline(always)]
    fn blend(&self, four: [Four; 4], k: usize) -> Four {
        let upper = four[0].toward(four[1], self.across[k]);
        let lower = four[2].toward(four[3], self.across[k]);
        upper.toward(lower, self.down[k])
    }
}

/// The flow, and the room its carrying takes.
pub struct Flow {
    size: Size,
    /// The speed, in cells a second.
    pub u: Vec<f32>,
    pub v: Vec<f32>,
    /// Each cell's speed and its drift side by side, so carrying them reads memory once.
    pub held: Vec<Four>,
    next: Vec<Four>,
}

impl Flow {
    pub fn new(size: Size) -> Self {
        let cells = size.wide * size.high;
        Flow {
            size,
            u: vec![0.0; cells],
            v: vec![0.0; cells],
            held: vec![Four::NONE; cells],
            next: vec![Four::NONE; cells],
        }
    }

    /// Carries the speed and the drift along the flow for `dt` seconds. `keeps` is what the step leaves
    /// of a cell's four, and `most` the most they may be either way.
    pub fn carry(&mut self, dt: f32, keeps: Four, most: Four) {
        let size = self.size;
        let Size { wide, high } = size;
        let bounds = Bounds::new(size, self.held.len());
        let least = Four::NONE - most;
        let steps = Four::all(-dt);
        let was_u = Four::new([0.0, 0.0, dt, 0.0]);
        let was_v = Four::new([0.0, 0.0, 0.0, dt]);
        for y in 1..high - 1 {
            let row = y * wide;
            let (u, v, next) = (
                &mut self.u[row..][..wide],
                &mut self.v[row..][..wide],
                &mut self.next[row..][..wide],
            );
            let at_y = Four::all(y as f32);
            for i in (0..wide).step_by(4) {
                let (along, down) = (Four::load(u, i), Four::load(v, i));
                let look = bounds.look(columns(i).and(along, steps), at_y.and(down, steps));
                let (along, down) = (along.floats(), down.floats());
                let went: [Four; 4] = std::array::from_fn(|k| {
                    let was = look.blend(bounds.round(&self.held, &look, k), k);
                    // It has come this much further from home.
                    let gone = (was_u * Four::all(along[k])).and(was_v, Four::all(down[k]));
                    ((was - gone) * keeps).most(least).least(most)
                });
                next[i..i + 4].copy_from_slice(&went);
                let went = went.map(Four::floats);
                Four::new([went[0][0], went[1][0], went[2][0], went[3][0]]).store(u, i);
                Four::new([went[0][1], went[1][1], went[2][1], went[3][1]]).store(v, i);
            }
            ends_of_row(u);
            ends_of_row(v);
            ends_of_row(next);
        }
        ends_of(size, &mut self.u);
        ends_of(size, &mut self.v);
        ends_of(size, &mut self.next);
        std::mem::swap(&mut self.held, &mut self.next);
    }
}

/// The flow that carries a light.
pub struct Stream<'a> {
    pub u: &'a [f32],
    pub v: &'a [f32],
    pub size: Size,
    /// How much thicker each of its cells lights what lies there, as shares of the thickest.
    pub laid: &'a [f32],
    /// Where light can come from this step, by the [`crate::dark::TILE`]s of the thickness's grid; empty where nobody asked.
    pub reached: &'a [bool],
    pub dt: f32,
}

/// What a light keeps in each of its cells.
pub trait Kept: Copy + Send + Sync {
    const NONE: Self;

    /// How far the cells of a row go in a step.
    type Ways<'a>: Ways<'a>;

    /// Carries the row of what is `held` that `ways` tells of its first way.
    fn there(held: &[Self], ways: &Self::Ways<'_>, there: &mut [Self]);

    /// Carries that row back again, and gives back half of what the round trip lost. `there` is what went the first
    /// way, from the row it names on: all that this row looks at must lie in it.
    fn back(
        held: &[Self],
        there: (&[Self], usize),
        ways: &Self::Ways<'_>,
        next: &mut [Self],
        limits: Limits,
    );
}

/// Works out how far the cells of a light go, one row at a time.
pub trait Ways<'a>: Sized {
    /// For a light on a grid of `size`.
    fn new(stream: &'a Stream<'a>, size: Size) -> Self;

    /// Turns to row `y`, and returns the furthest that any of its cells goes up or down.
    fn turn(&mut self, y: usize) -> f32;
}

/// What a step leaves of a light, and the most there may be of it.
#[derive(Clone, Copy)]
pub struct Limits {
    pub keeps: Four,
    pub most: Four,
}

/// A light, and the room its carrying takes.
pub struct Light<T> {
    pub size: Size,
    /// What each cell holds.
    pub held: Vec<T>,
    there: Vec<T>,
    next: Vec<T>,
    /// Whether a row looks past its own thread's band, so its way back waits for the others.
    waits: Vec<bool>,
}

impl<T: Kept> Light<T> {
    pub fn new(size: Size) -> Self {
        let cells = vec![T::NONE; size.wide * size.high];
        Light {
            size,
            held: cells.clone(),
            there: cells.clone(),
            next: cells,
            waits: vec![false; size.high],
        }
    }

    /// Carries the light along the `stream`.
    ///
    /// The way back follows the way there as closely as it can, row by row, so it finds what it
    /// needs still near the core: fetching it all from the memory again would take as long as the sums do.
    /// Only the rows that look past their own band wait until every band is there.
    pub fn carry(&mut self, stream: &Stream, limits: Limits) {
        let size = self.size;
        let Size { wide, high } = size;
        let held = &self.held;
        let bands = Rows::shared(high)
            .zip(Rows::split(high, wide, &mut self.there))
            .zip(Rows::split(high, wide, &mut self.next))
            .zip(Rows::split(high, 1, &mut self.waits));
        crew(bands, |(((rows, there), next), waits)| {
            let mut ways = T::Ways::new(stream, size);
            let mut ahead = vec![0; rows.foot - rows.top];
            let inner = rows.inner(high);
            let mut back = inner.start;
            for y in inner.clone() {
                let own = y - rows.top;
                let row = own * wide..(own + 1) * wide;
                let furthest = ways.turn(y);
                ahead[own] = furthest.min(high as f32) as usize + 1;
                T::there(held, &ways, &mut there[row]);
                let done = y + 1 == inner.end;
                while back <= y {
                    let own = back - rows.top;
                    let far = ahead[own];
                    let within = (rows.top == 0 || back >= rows.top + far)
                        && (rows.foot == high || back + far < rows.foot);
                    if within && back + far > y && !done {
                        break;
                    }
                    waits[own] = !within;
                    if within {
                        let next = &mut next[own * wide..(own + 1) * wide];
                        ways.turn(back);
                        T::back(held, (there, rows.top), &ways, next, limits);
                    }
                    back += 1;
                }
            }
        });

        let (there, waits) = (&self.there, &self.waits);
        if waits.contains(&true) {
            let bands = Rows::shared(high).zip(Rows::split(high, wide, &mut self.next));
            crew(bands, |(rows, next)| {
                let mut ways = T::Ways::new(stream, size);
                for y in rows.inner(high).filter(|&y| waits[y]) {
                    let next = &mut next[(y - rows.top) * wide..][..wide];
                    ways.turn(y);
                    T::back(held, (there, 0), &ways, next, limits);
                }
            });
        }
        std::mem::swap(&mut self.held, &mut self.next);
    }
}

impl Kept for Half {
    const NONE: Half = Half::NONE;

    type Ways<'a> = Course<'a>;

    #[inline(never)] // On its own, its loop keeps all of the core's registers.
    fn there(held: &[Half], ways: &Course, there: &mut [Half]) {
        let (y, across, down) = (ways.y, &ways.across, &ways.down);
        let bounds = Bounds::new(ways.size, held.len());
        let at_y = Four::all(y as f32);
        for (i, there) in there.as_chunks_mut::<4>().0.iter_mut().enumerate() {
            let i = i * 4;
            let look = bounds.look(
                columns(i) - Four::load(across, i),
                at_y - Four::load(down, i),
            );
            // All four are worked out before any is put down, so their sums can overlap.
            let went: [Half; 4] = std::array::from_fn(|k| {
                look.blend(bounds.round(held, &look, k).map(Half::four), k)
                    .into()
            });
            *there = went;
        }
        darken_ends(there);
    }

    #[inline(never)] // On its own, its loop keeps all of the core's registers.
    fn back(
        held: &[Half],
        (there, top): (&[Half], usize),
        ways: &Course,
        next: &mut [Half],
        limits: Limits,
    ) {
        let (y, across, down) = (ways.y, &ways.across, &ways.down);
        let wide = ways.size.wide;
        let bounds = Bounds::new(ways.size, held.len());
        let band = band_of(there, wide);
        let half = Four::all(0.5);
        let came = &there[(y - top) * wide..][..wide];
        let here = &held[y * wide..][..wide];
        let (at_y, own_y) = (Four::all(y as f32), Four::all((y - top) as f32));
        for (i, next) in next.as_chunks_mut::<4>().0.iter_mut().enumerate() {
            let i = i * 4;
            let (across, down) = (Four::load(across, i), Four::load(down, i));
            let behind = bounds.look(columns(i) - across, at_y - down);
            let ahead = band.look(columns(i) + across, own_y + down);
            let (came, here) = (&came[i..i + 4], &here[i..i + 4]);
            let went: [Half; 4] = std::array::from_fn(|k| {
                let returned = ahead.blend(band.round(there, &ahead, k).map(Half::four), k);
                let held = bounds.round(held, &behind, k).map(Half::four);
                let better = came[k].four().and(here[k].four() - returned, half);
                (within(better, held) * limits.keeps)
                    .least(limits.most)
                    .into()
            });
            *next = went;
        }
        darken_ends(next);
    }
}

/// `better`, but never past what the four cells round its place held.
#[inline(always)]
fn within(better: Four, round: [Four; 4]) -> Four {
    let low = round[0].least(round[1]).least(round[2].least(round[3]));
    let high = round[0].most(round[1]).most(round[2].most(round[3]));
    better.most(low).least(high)
}

/// The bounds of a band of whole rows.
fn band_of<T>(band: &[T], wide: usize) -> Bounds {
    let high = band.len() / wide;
    Bounds::new(Size { wide, high }, band.len())
}

/// The ways of a light that lies on the flow's own cells.
pub struct Course<'a> {
    stream: &'a Stream<'a>,
    size: Size,
    y: usize,
    across: Vec<f32>,
    down: Vec<f32>,
}

impl<'a> Ways<'a> for Course<'a> {
    fn new(stream: &'a Stream<'a>, size: Size) -> Self {
        Course {
            stream,
            size,
            y: 0,
            across: vec![0.0; size.wide],
            down: vec![0.0; size.wide],
        }
    }

    fn turn(&mut self, y: usize) -> f32 {
        self.y = y;
        let row = y * self.size.wide..(y + 1) * self.size.wide;
        let dt = self.stream.dt;
        scaled(&self.stream.u[row.clone()], dt, &mut self.across);
        scaled(&self.stream.v[row], dt, &mut self.down)
    }
}

/// Writes `part` times `scale`, and returns the furthest from 0 that comes of it.
fn scaled(part: &[f32], scale: f32, to: &mut [f32]) -> f32 {
    let scale = Four::all(scale);
    let mut furthest = Four::NONE;
    for i in (0..part.len()).step_by(4) {
        let goes = Four::load(part, i) * scale;
        furthest = furthest.most(goes.abs());
        goes.store(to, i);
    }
    furthest.floats().into_iter().fold(0.0, f32::max)
}

/// The columns of four neighbouring cells from `i` on.
#[inline(always)]
fn columns(i: usize) -> Four {
    Four::all(i as f32) + Four::new([0.0, 1.0, 2.0, 3.0])
}

/// There is no light outside the sky, so what flows in over the rim is dark. The outermost two rows are never written, and stay so.
pub fn darken_ends<T: Kept>(row: &mut [T]) {
    row[0] = T::NONE;
    row[row.len() - 1] = T::NONE;
}

/// The rim takes what its neighbour inside has, so nothing piles up at the edge.
fn ends_of_row<T: Copy>(row: &mut [T]) {
    let last = row.len() - 1;
    row[0] = row[1];
    row[last] = row[last - 1];
}

fn ends_of<T: Copy>(size: Size, cells: &mut [T]) {
    let Size { wide, high } = size;
    cells.copy_within(wide..2 * wide, 0);
    cells.copy_within((high - 2) * wide..(high - 1) * wide, (high - 1) * wide);
}

#[cfg(test)]
mod tests {
    use super::*;

    const SIZE: Size = Size { wide: 32, high: 96 };

    #[test]
    fn light_crosses_from_one_threads_rows_to_the_next_unharmed() {
        let mut light = Light::new(SIZE);
        // Within the bands, just over their edges, and further than a band is high.
        for rows in [1, 3, 20, 45] {
            for (c, held) in light.held.iter_mut().enumerate() {
                *held = Half::from(Four::new([0.0, (c * 37 % 64) as f32 / 64.0, 0.0, 0.0]));
            }
            let green = |light: &Light<Half>| -> Vec<f32> {
                light
                    .held
                    .iter()
                    .map(|held| held.four().floats()[1])
                    .collect()
            };
            let was = green(&light);
            let still = vec![0.0; SIZE.wide * SIZE.high];
            let down = vec![rows as f32; SIZE.wide * SIZE.high];
            let stream = Stream {
                u: &still,
                v: &down,
                size: SIZE,
                laid: &still,
                reached: &[],
                dt: 1.0,
            };
            let one = Four::all(1.0);
            light.carry(
                &stream,
                Limits {
                    keeps: one,
                    most: one,
                },
            );
            let now = green(&light);
            for y in rows + 1..95 - rows {
                assert_eq!(
                    now[y * 32 + 1..y * 32 + 31],
                    was[(y - rows) * 32 + 1..(y - rows) * 32 + 31],
                    "row {y} after {rows} rows"
                );
            }
        }
    }
}
