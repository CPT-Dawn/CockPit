//! How thick the light lies, on cells far finer than the flow's, and how the flow carries it.
//!
//! It is most of what the gas works on, so it is laid out for the cores. A thickness is a whole number,
//! of which eight go through an instruction. The flow between the middles of its own cells is a straight slope, so
//! four fine cells side by side nearly always come from four that lie side by side too: they are fetched
//! at once, and only where the flow tears are they looked up one by one. How far each goes is worked out for a
//! whole row before anything is fetched, since a core that works strictly in turn would wait for each place otherwise;
//! and the way back is the way there mirrored, so both use the same numbers.

use crate::carry::{Kept, Light, Limits, Stream, Ways, darken_ends};
use crate::dark::TILE;
use crate::grid::Size;
use crate::lanes::{Eight, Four, One};

/// How many cells of the light's thickness one of the flow's cells is across.
pub const FINER: usize = 4;

/// A whole cell, as shares of the way from one to the next are told.
const CELL: i16 = 1 << 14;

/// How far from the middle between its four cells a place may lie and still be blended from them, as if it lay on the
/// same slope: a quarter past them.
const STRAYS: f32 = 0.75;

/// How far fine cells go in a step, one row of them at a time. The four that lie in one of the flow's cells, a set, go
/// the same whole cells and each its own share of one more.
pub struct Drift<'a> {
    stream: &'a Stream<'a>,
    size: Size,
    y: usize,
    /// How far the middles of the flow's cells go, across and down, with one more on either side.
    goes: [Vec<f32>; 2],
    /// How many places further on in the grid a set's whole cells lead.
    whole: Vec<i32>,
    /// The share of one more cell that each goes, across and down.
    share: [Vec<One>; 2],
    /// Over [`STRAYS`] where a set does not stay together, or looks past the grid.
    strays: Vec<f32>,
    /// How many rows up or down any looks at most.
    reach: usize,
    /// How much thicker the middles of the flow's cells light the row, with one more on either side, and whether any does.
    laid: Vec<f32>,
    lit: bool,
}

impl<'a> Ways<'a> for Drift<'a> {
    fn new(stream: &'a Stream<'a>, size: Size) -> Self {
        let sets = stream.size.wide;
        assert!(
            size.wide == sets * FINER && sets.is_multiple_of(4) && size.high >= 4,
            "a light on {size:?} cells in a flow on {:?}",
            stream.size
        );
        Drift {
            stream,
            size,
            y: 0,
            goes: [vec![0.0; sets + 2], vec![0.0; sets + 2]],
            whole: vec![0; sets],
            share: [vec![One::NONE; size.wide], vec![One::NONE; size.wide]],
            strays: vec![0.0; sets],
            reach: 0,
            laid: vec![0.0; sets + 2],
            lit: false,
        }
    }

    fn turn(&mut self, y: usize) -> f32 {
        let Stream {
            u,
            v,
            size,
            laid,
            dt,
            ..
        } = *self.stream;
        self.y = y;
        let [across, down] = &mut self.goes;
        between_rows(u, size, y, dt * FINER as f32, across);
        let furthest = between_rows(v, size, y, dt * FINER as f32, down);
        self.reach = furthest.min(self.size.high as f32) as usize + 1;
        self.lit = between_rows(laid, size, y, 1.0, &mut self.laid) > 0.0;
        self.split();
        furthest
    }
}

impl Drift<'_> {
    /// Splits how far each goes into whole cells and shares.
    #[inline(never)] // On its own, its loop keeps all of the core's registers.
    fn split(&mut self) {
        let sets = self.whole.len();
        let half = Four::all(0.5);
        let wide = Four::all(self.size.wide as f32);
        let [across, down] = &self.goes;
        let [to_across, to_down] = &mut self.share;
        // How far up or down a set may go: both ways must stay within the rows.
        let (y, high) = (self.y as f32, self.size.high as f32);
        let rows = Four::all((y - 0.5).min(high - 1.5 - y));
        let far = Four::all(self.size.wide as f32 - 4.5);
        let strays = Four::all(STRAYS);
        for set in (0..sets).step_by(4) {
            if !reached(self.stream.reached, self.size, self.y, set * FINER) {
                continue;
            }
            let first = (Four::all(set as f32) + Four::new([0.0, 1.0, 2.0, 3.0])) * Four::all(4.0);
            let columns = (first - half).least(far - first);
            let (x_whole, x_strays) = split(across, set, to_across);
            let (y_whole, y_strays) = split(down, set, to_down);
            let past = ((x_whole + half).abs() - columns).most((y_whole + half).abs() - rows);
            x_strays
                .most(y_strays)
                .most(past + strays)
                .store(&mut self.strays, set);
            let whole = x_whole.and(y_whole, wide).whole();
            self.whole[set..set + 4].copy_from_slice(&whole);
        }
    }

    /// Whether any light can come to the sixteen cells from `i` on.
    #[inline(always)]
    fn reached(&self, i: usize) -> bool {
        reached(self.stream.reached, self.size, self.y, i)
    }

    /// Whether the sets of the cells from `i` up to `end` all stay together and within the grid.
    #[inline(always)]
    fn together(&self, i: usize, end: usize) -> bool {
        // None is below 0, so their bits compare as they do, without a wait for the comparison.
        self.strays[i / FINER..end / FINER]
            .iter()
            .all(|strays| strays.to_bits() <= STRAYS.to_bits())
    }

    /// What lies round where the eight cells from `i` on were a step ago, or, `AHEAD`, will be a step on. `of` starts at row `top`.
    #[inline(always)]
    fn round<const AHEAD: bool>(&self, of: &[One], top: usize, i: usize) -> Round {
        if self.together(i, i + 8) {
            // SAFETY: they stay together.
            unsafe { self.near::<AHEAD>(of, top, i) }
        } else {
            self.torn::<AHEAD>(of, top, i)
        }
    }

    /// The same for cells whose sets stay together.
    ///
    /// # Safety
    /// `together` must hold for the eight, and `of` must hold every row within `reach` of this one.
    #[inline(always)]
    unsafe fn near<const AHEAD: bool>(&self, of: &[One], top: usize, i: usize) -> Round {
        let wide = self.size.wide;
        let shares = |share: &[One]| {
            let share = Eight::load(share, i);
            if AHEAD {
                share
            } else {
                Eight::all(CELL).less(share)
            }
        };
        let own = (self.y - top) * wide + i;
        let [first, second] = [0, 1].map(|set| {
            let whole = self.whole[i / FINER + set] as isize;
            let own = (own + set * FINER) as isize;
            // To where it lies on the way back is one cell more than the whole ones, up and left.
            (if AHEAD {
                own + whole
            } else {
                own - whole - wide as isize - 1
            }) as usize
        });
        // SAFETY: `split` found the five columns and two rows from each place on within the grid, and the caller vouches for `of`.
        let four = |on: usize| unsafe { Eight::fours(of, first + on, second + on) };
        Round {
            cells: [four(0), four(1), four(wide), four(wide + 1)],
            across: shares(&self.share[0]),
            down: shares(&self.share[1]),
        }
    }

    /// The same for cells that go anywhere, one by one.
    #[inline(never)]
    fn torn<const AHEAD: bool>(&self, of: &[One], top: usize, i: usize) -> Round {
        let wide = self.size.wide;
        let high = of.len() / wide;
        assert!(wide >= 2 && high >= 2 && of.len() < 1 << 23);
        let own_y = self.y as f32 - top as f32;
        let looks: [(Four, Four); 2] = std::array::from_fn(|k| {
            let set = i / FINER + k;
            let place = |goes: &[f32], from: Four, cells: usize| {
                let own = goes[set + 1];
                let (left, right) = (goes[set] - own, goes[set + 2] - own);
                let goes =
                    Four::all(own).and(Four::new([left, left, right, right]), Four::new(BESIDE));
                let at = if AHEAD { from + goes } else { from - goes };
                at.most(Four::NONE).least(Four::all(cells as f32 - 1.01))
            };
            let columns = Four::all((i + k * FINER) as f32) + Four::new([0.0, 1.0, 2.0, 3.0]);
            (
                place(&self.goes[0], columns, wide),
                place(&self.goes[1], Four::all(own_y), high),
            )
        });
        let whole = looks.map(|(x, y)| (x.floor(), y.floor()));
        let places = whole.map(|(x, y)| x.and(y, Four::all(wide as f32)).whole());
        let below = places.map(|places| places.map(|place| place + wide as i32));
        // SAFETY: `place` keeps each at least a hundredth of a cell inside the last column and row, whatever it was asked for,
        // so the cells right of it, below it and both are within `of`, whose places a float tells exactly.
        let ((a, b), (c, d)) = unsafe { (Eight::pairs(of, places), Eight::pairs(of, below)) };
        let cell = Four::all(f32::from(CELL));
        let share = |k: usize| {
            let ((x, y), (left, top)) = (looks[k], whole[k]);
            ((x - left) * cell, (y - top) * cell)
        };
        let (first, second) = (share(0), share(1));
        Round {
            cells: [a, b, c, d],
            across: first.0.eight(second.0),
            down: first.1.eight(second.1),
        }
    }
}

/// Whether light can come to the sixteen cells from `i` on in row `y` of a grid of `size`, by its tiles.
#[inline(always)]
fn reached(tiles: &[bool], size: Size, y: usize, i: usize) -> bool {
    let across = size.wide.div_ceil(TILE.wide);
    tiles
        .get(y / TILE.high * across + i / TILE.wide)
        .copied()
        .unwrap_or(true)
}

/// How far from the middle of its set each of the four lies, in sets.
const BESIDE: [f32; FINER] = [0.375, 0.125, 0.125, 0.375];

/// Splits how far the sets from `set` on go into the whole cells and each fine cell's share of one more. Returns the whole
/// ones, and how far the shares stray from the middle between two cells.
#[inline(always)]
fn split(goes: &[f32], set: usize, shares: &mut [One]) -> (Four, Four) {
    let (own, half) = (Four::load(goes, set + 1), Four::all(0.5));
    let left = (Four::load(goes, set) - own) * Four::all(BESIDE[0]);
    let right = (Four::load(goes, set + 2) - own) * Four::all(BESIDE[3]);
    // The middle between the first cell and the last.
    let whole = own.and(left + right, half).down();
    let own = own - whole;
    let strays = (own - half)
        .abs()
        .most((own + left - half).abs())
        .most((own + right - half).abs());
    let [first, second] = slope(own, left, right, f32::from(CELL));
    first.store(shares, set * FINER);
    second.store(shares, set * FINER + 8);
    (whole, strays)
}

/// What the sixteen fine cells of the four sets from `set` on hold, times `scale`, where `row` tells what the middles of the sets do, as
/// [`between_rows`] writes it.
#[inline(always)]
pub fn between_cells(row: &[f32], set: usize, scale: f32) -> [Eight; 2] {
    let own = Four::load(row, set + 1);
    let left = (Four::load(row, set) - own) * Four::all(BESIDE[0]);
    let right = (Four::load(row, set + 2) - own) * Four::all(BESIDE[3]);
    slope(own, left, right, scale)
}

/// Sixteen fine cells across four sets, whose middles hold `own` and whose first and last cells `left` and `right` more, all times `scale`.
#[inline(always)]
fn slope(own: Four, left: Four, right: Four, scale: f32) -> [Eight; 2] {
    const THIRD: i16 = 10_923;
    const LEFT: [i16; 8] = [i16::MAX, THIRD, 0, 0, i16::MAX, THIRD, 0, 0];
    const RIGHT: [i16; 8] = [0, 0, THIRD, i16::MAX, 0, 0, THIRD, i16::MAX];
    let [own, left, right] = [own, left, right].map(|part| Eight::spread(part * Four::all(scale)));
    [0, 1].map(|k| {
        own[k]
            .plus(left[k].part(Eight::new(LEFT)))
            .plus(right[k].part(Eight::new(RIGHT)))
    })
}

/// The four cells round each of eight places, the upper left first, and how far from it to the next the place lies.
struct Round {
    cells: [Eight; 4],
    across: Eight,
    down: Eight,
}

impl Round {
    #[inline(always)]
    fn blend(&self) -> Eight {
        let [a, b, c, d] = self.cells;
        a.toward(b, self.across)
            .toward(c.toward(d, self.across), self.down)
    }

    /// `better`, but never past what the four cells hold.
    #[inline(always)]
    fn within(&self, better: Eight) -> Eight {
        let [a, b, c, d] = self.cells;
        better
            .most(a.least(b).least(c.least(d)))
            .least(a.most(b).most(c.most(d)))
    }
}

impl Kept for One {
    const NONE: One = One::NONE;

    type Ways<'a> = Drift<'a>;

    #[inline(never)] // On its own, its loop keeps all of the core's registers.
    fn there(held: &[One], ways: &Drift, there: &mut [One]) {
        let Size { wide, high } = ways.size;
        assert!(held.len() == wide * high && there.len() == wide);
        let (none, all) = (Eight::all(0), Eight::all(One::ALL.whole()));
        for i in (0..wide).step_by(16) {
            if !ways.reached(i) {
                none.store(there, i);
                none.store(there, i + 8);
                continue;
            }
            // Sixteen at a time, so the sums of the one eight fill the waits of the other.
            let round = if ways.together(i, i + 16) {
                // SAFETY: they stay together, and `held` holds every row.
                [i, i + 8].map(|i| unsafe { ways.near::<false>(held, 0, i) })
            } else {
                [i, i + 8].map(|i| ways.round::<false>(held, 0, i))
            };
            let went = round.map(|round| round.blend().most(none).least(all));
            went[0].store(there, i);
            went[1].store(there, i + 8);
        }
        darken_ends(there);
    }

    #[inline(never)] // On its own, its loop keeps all of the core's registers.
    fn back(
        held: &[One],
        (there, top): (&[One], usize),
        ways: &Drift,
        next: &mut [One],
        limits: Limits,
    ) {
        let Size { wide, high } = ways.size;
        let (y, reach) = (ways.y, ways.reach);
        let foot = top + there.len() / wide;
        assert!(held.len() == wide * high && next.len() == wide && foot <= high);
        let [keeps, most] = [limits.keeps, limits.most].map(|limit| limit.floats()[0]);
        let keeps = Eight::all((keeps * 32_768.0) as i16);
        let most = Eight::all(One::from(most).whole());
        let half = Eight::all(1 << 14);
        let came = &there[(y - top) * wide..][..wide];
        let here = &held[y * wide..][..wide];
        // The first rows and the last look no further than the grid goes, whatever `reach` says.
        let roomy = (top == 0 || y >= top + reach) && (foot == high || y + reach < foot);
        for i in (0..wide).step_by(16) {
            let laid = || {
                let all = f32::from(One::ALL.whole());
                between_cells(&ways.laid, i / FINER, all).map(|laid| laid.least(most))
            };
            if !ways.reached(i) {
                let new = if ways.lit { laid() } else { [Eight::all(0); 2] };
                new[0].store(next, i);
                new[1].store(next, i + 8);
                continue;
            }
            let (ahead, behind) = if roomy && ways.together(i, i + 16) {
                // SAFETY: they stay together, `held` holds every row, and `there` those within reach.
                unsafe {
                    (
                        [i, i + 8].map(|i| ways.near::<true>(there, top, i)),
                        [i, i + 8].map(|i| ways.near::<false>(held, 0, i)),
                    )
                }
            } else {
                (
                    [i, i + 8].map(|i| {
                        if roomy {
                            ways.round::<true>(there, top, i)
                        } else {
                            ways.torn::<true>(there, top, i)
                        }
                    }),
                    [i, i + 8].map(|i| ways.round::<false>(held, 0, i)),
                )
            };
            let went: [Eight; 2] = std::array::from_fn(|k| {
                let lost = Eight::load(here, i + k * 8).less(ahead[k].blend());
                let better = Eight::load(came, i + k * 8).plus(lost.part(half));
                behind[k].within(better).under(keeps).least(most)
            });
            let went = if ways.lit {
                let laid = laid();
                [0, 1].map(|k| went[k].plus(laid[k]).least(most))
            } else {
                went
            };
            went[0].store(next, i);
            went[1].store(next, i + 8);
        }
        darken_ends(next);
    }
}

/// Writes what lies at fine row `y` between the rows of `part`, on a grid of `size`, times `scale`, one for each of its columns and one more
/// on either side. Returns the furthest from 0 of them.
pub fn between_rows(part: &[f32], size: Size, y: usize, scale: f32, to: &mut [f32]) -> f32 {
    let Size { wide, high } = size;
    let row = |past: usize| &part[past.saturating_sub(1).min(high - 1) * wide..][..wide];
    let past = (y + FINER / 2) / FINER;
    let (upper, lower) = (row(past), row(past + 1));
    let share = (((y + FINER / 2) % FINER) as f32 + 0.5) / FINER as f32;
    let (most, rest) = (Four::all((1.0 - share) * scale), Four::all(share * scale));
    let to = &mut to[..wide + 2];
    let mut furthest = Four::NONE;
    for i in (0..wide).step_by(4) {
        let goes = (Four::load(upper, i) * most).and(Four::load(lower, i), rest);
        furthest = furthest.most(goes.abs());
        goes.store(to, i + 1);
    }
    to[0] = to[1];
    to[wide + 1] = to[wide];
    furthest.floats().into_iter().fold(0.0, f32::max)
}

impl Light<One> {
    /// Makes up row `y` from `shares` on a grid of `size`, a [`FINER`]th as fine. `room` holds two more than a row of that has.
    pub fn make_up(&mut self, y: usize, shares: &[f32], size: Size, room: &mut [f32]) {
        between_rows(shares, size, y, 1.0, room);
        let row = &mut self.held[y * self.size.wide..][..self.size.wide];
        for set in (0..size.wide).step_by(4) {
            let [first, second] = between_cells(room, set, f32::from(One::ALL.whole()));
            first.store(row, set * FINER);
            second.store(row, set * FINER + 8);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const FLOW: Size = Size { wide: 32, high: 32 };
    const SIZE: Size = Size {
        wide: 128,
        high: 96,
    };

    /// A light whose cells all differ, carried one step by a flow whose speeds `u` and `v` tell of each of its cells.
    fn carried(u: impl Fn(usize) -> f32, v: impl Fn(usize) -> f32) -> [Vec<f32>; 2] {
        let mut light = Light::new(SIZE);
        for (c, held) in light.held.iter_mut().enumerate() {
            *held = One::from((c * 37 % 64) as f32 / 64.0);
        }
        let read = |light: &Light<One>| light.held.iter().map(|one| one.float()).collect();
        let was = read(&light);
        let [u, v]: [Vec<f32>; 2] = [(0..32 * 32).map(u).collect(), (0..32 * 32).map(v).collect()];
        let stream = Stream {
            u: &u,
            v: &v,
            size: FLOW,
            laid: &[0.0; 32 * 32],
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
        [was, read(&light)]
    }

    #[test]
    fn it_crosses_from_one_threads_rows_to_the_next_unharmed() {
        for rows in [1, 3, 20, 45] {
            for columns in [0, 7] {
                let [was, now] = carried(|_| columns as f32 / 4.0, |_| rows as f32 / 4.0);
                for y in rows + 1..95 - rows {
                    for x in columns + 1..127 - columns {
                        let (now, was) = (now[y * 128 + x], was[(y - rows) * 128 + x - columns]);
                        assert!((now - was).abs() < 3e-4, "{now} for {was} at {x}, {y}");
                    }
                }
            }
        }
    }

    #[test]
    fn cells_that_part_are_looked_up_one_by_one() {
        // The flow's columns go up and down by turns, many cells: no set stays together.
        let [was, now] = carried(|_| 0.0, |c| if c % 2 == 0 { 3.0 } else { -3.0 });
        let most = was.iter().copied().fold(0.0, f32::max);
        assert!(now.iter().all(|now| (0.0..=most).contains(now)));
        let changed = now.iter().zip(&was).filter(|(now, was)| now != was).count();
        assert!(changed > SIZE.wide * SIZE.high / 2, "{changed} changed");
    }

    #[test]
    fn a_made_up_row_lies_evenly_between_the_cells() {
        let mut light = Light::new(SIZE);
        let hold = |x: f32, y: f32| (x + y * 2.0) / 128.0;
        let shares: Vec<f32> = (0..32 * 32)
            .map(|c| hold((c % 32) as f32, (c / 32) as f32))
            .collect();
        let mut room = [0.0; 34];
        for y in 2..90 {
            light.make_up(y, &shares, FLOW, &mut room);
            for x in 2..126 {
                let found = light.held[y * 128 + x].float();
                let true_one = hold(x as f32 / 4.0 - 0.375, y as f32 / 4.0 - 0.375);
                assert!(
                    (found - true_one).abs() < 3e-4,
                    "{found} for {true_one} at {x}, {y}"
                );
            }
        }
    }
}
