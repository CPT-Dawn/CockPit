//! Carrying: everything the gas holds goes along with its flow.
//!
//! Each cell looks back along the flow to where its gas was a step ago and takes what was there,
//! blended from the four cells round that place (Stam's semi-Lagrangian way), which never grows
//! anything. The blending also blurs. That is fine for the speed, but light would lose its threads,
//! so the ink is carried there and back as well, and half of what the round trip lost is given back
//! (MacCormack's scheme), never past what the four cells held.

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
            rim_of(u);
            rim_of(v);
            rim_of(next);
        }
        ends_of(size, &mut self.u);
        ends_of(size, &mut self.v);
        ends_of(size, &mut self.next);
        std::mem::swap(&mut self.held, &mut self.next);
    }
}

/// The flow that carries the ink: its grid may be coarser than the ink's.
pub struct Stream<'a> {
    pub u: &'a [f32],
    pub v: &'a [f32],
    pub size: Size,
    /// How many of the ink's cells one of its cells is across: 1 or 2.
    pub broad: usize,
    pub dt: f32,
}

/// The ink, and the room its carrying takes.
pub struct Ink {
    size: Size,
    /// The light of each cell: red, green, blue and a spare.
    pub held: Vec<Half>,
    there: Vec<Half>,
    next: Vec<Half>,
    /// How far each cell's ink goes in a step, in its own cells.
    across: Vec<f32>,
    down: Vec<f32>,
    /// How many rows below its own each row looks at, at most.
    ahead: Vec<usize>,
    blend: Vec<f32>,
}

impl Ink {
    pub fn new(size: Size) -> Self {
        let cells = size.wide * size.high;
        Ink {
            size,
            held: vec![Half::NONE; cells],
            there: vec![Half::NONE; cells],
            next: vec![Half::NONE; cells],
            across: vec![0.0; cells],
            down: vec![0.0; cells],
            ahead: vec![0; size.high],
            blend: vec![0.0; size.wide + 2],
        }
    }

    /// Carries the ink along the `stream`. A step leaves `keeps` of it, and at most `most`.
    ///
    /// The way back follows the way there as closely as it can, row by row, so it finds what it
    /// needs still near the core: fetching it all from the memory again would take as long as the sums do.
    pub fn carry(&mut self, stream: &Stream, keeps: Four, most: Four) {
        let Size { wide, high } = self.size;
        let mut back = 1;
        for y in 1..high - 1 {
            let row = y * wide..(y + 1) * wide;
            fill(
                &mut self.across[row.clone()],
                &mut self.blend,
                stream,
                stream.u,
                y,
            );
            let furthest = fill(&mut self.down[row], &mut self.blend, stream, stream.v, y);
            self.ahead[y] = furthest.min(high as f32) as usize + 1;
            self.row_there(y);
            if y == 1 {
                self.there.copy_within(wide..2 * wide, 0);
            }
            if y == high - 2 {
                self.there
                    .copy_within(y * wide..(y + 1) * wide, (y + 1) * wide);
            }
            while back <= y && (back + self.ahead[back] <= y || y == high - 2) {
                self.row_back(back, keeps, most);
                back += 1;
            }
        }
        ends_of(self.size, &mut self.next);
        std::mem::swap(&mut self.held, &mut self.next);
    }

    /// Carries row `y` its first way.
    #[inline(never)] // On its own, its loop keeps all of the core's registers.
    fn row_there(&mut self, y: usize) {
        let wide = self.size.wide;
        let bounds = Bounds::new(self.size, self.held.len());
        let (across, down) = (
            &self.across[y * wide..][..wide],
            &self.down[y * wide..][..wide],
        );
        let there = &mut self.there[y * wide..][..wide];
        let at_y = Four::all(y as f32);
        for (i, there) in there.as_chunks_mut::<4>().0.iter_mut().enumerate() {
            let i = i * 4;
            let look = bounds.look(
                columns(i) - Four::load(across, i),
                at_y - Four::load(down, i),
            );
            // All four are worked out before any is put down, so their sums can overlap.
            let went: [Half; 4] = std::array::from_fn(|k| {
                look.blend(bounds.round(&self.held, &look, k).map(Half::four), k)
                    .into()
            });
            *there = went;
        }
        rim_of(there);
    }

    /// Carries row `y` back again, and gives back half of what the round trip lost.
    #[inline(never)] // On its own, its loop keeps all of the core's registers.
    fn row_back(&mut self, y: usize, keeps: Four, most: Four) {
        let wide = self.size.wide;
        let bounds = Bounds::new(self.size, self.held.len());
        let half = Four::all(0.5);
        let (across, down) = (
            &self.across[y * wide..][..wide],
            &self.down[y * wide..][..wide],
        );
        let came = &self.there[y * wide..][..wide];
        let here = &self.held[y * wide..][..wide];
        let next = &mut self.next[y * wide..][..wide];
        let at_y = Four::all(y as f32);
        for (i, next) in next.as_chunks_mut::<4>().0.iter_mut().enumerate() {
            let i = i * 4;
            let (across, down) = (Four::load(across, i), Four::load(down, i));
            let behind = bounds.look(columns(i) - across, at_y - down);
            let ahead = bounds.look(columns(i) + across, at_y + down);
            let (came, here) = (&came[i..i + 4], &here[i..i + 4]);
            let went: [Half; 4] = std::array::from_fn(|k| {
                let returned = ahead.blend(bounds.round(&self.there, &ahead, k).map(Half::four), k);
                let held = bounds.round(&self.held, &behind, k).map(Half::four);
                let low = held[0].least(held[1]).least(held[2].least(held[3]));
                let high = held[0].most(held[1]).most(held[2].most(held[3]));
                let better = came[k].four().and(here[k].four() - returned, half);
                (better.most(low).least(high) * keeps).least(most).into()
            });
            *next = went;
        }
        rim_of(next);
    }
}

/// Fills `to` with how far one part of the stream goes in a step along row `y` of the ink, and returns the furthest either way.
fn fill(to: &mut [f32], blend: &mut [f32], stream: &Stream, part: &[f32], y: usize) -> f32 {
    let Size { wide, high } = stream.size;
    let scale = Four::all(stream.dt * stream.broad as f32);
    let mut furthest = Four::NONE;
    if stream.broad == 1 {
        let part = &part[y * wide..][..wide];
        for i in (0..wide).step_by(4) {
            let goes = Four::load(part, i) * scale;
            furthest = furthest.most(goes).most(Four::NONE - goes);
            goes.store(to, i);
        }
        return furthest.floats().into_iter().fold(0.0, f32::max);
    }
    // Each of the ink's cells lies a quarter of a cell off the middle of the flow's cell that it is in.
    let near = y / 2;
    let far = if y.is_multiple_of(2) {
        near.saturating_sub(1)
    } else {
        (near + 1).min(high - 1)
    };
    let (near, far) = (&part[near * wide..][..wide], &part[far * wide..][..wide]);
    let (most, rest) = (Four::all(0.75), Four::all(0.25));
    let blend = &mut blend[..wide + 2];
    for i in (0..wide).step_by(4) {
        let goes = (Four::load(near, i) * most).and(Four::load(far, i), rest) * scale;
        furthest = furthest.most(goes).most(Four::NONE - goes);
        goes.store(blend, i + 1);
    }
    blend[0] = blend[1];
    blend[wide + 1] = blend[wide];
    for (i, to) in to.as_chunks_mut::<8>().0.iter_mut().enumerate() {
        let middle = Four::load(blend, i * 4 + 1) * most;
        let (first, second) = middle
            .and(Four::load(blend, i * 4), rest)
            .zip(middle.and(Four::load(blend, i * 4 + 2), rest));
        first.store(to, 0);
        second.store(to, 4);
    }
    furthest.floats().into_iter().fold(0.0, f32::max)
}

/// The columns of four neighbouring cells from `i` on.
#[inline(always)]
fn columns(i: usize) -> Four {
    Four::all(i as f32) + Four::new([0.0, 1.0, 2.0, 3.0])
}

/// The rim takes what its neighbour inside has, so nothing piles up at the edge.
fn rim_of<T: Copy>(row: &mut [T]) {
    let last = row.len() - 1;
    row[0] = row[1];
    row[last] = row[last - 1];
}

fn ends_of<T: Copy>(size: Size, cells: &mut [T]) {
    let Size { wide, high } = size;
    cells.copy_within(wide..2 * wide, 0);
    cells.copy_within((high - 2) * wide..(high - 1) * wide, (high - 1) * wide);
}
