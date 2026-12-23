//! Where the sky is dark, so nobody works on it. More than half of it is, most of the time.
//!
//! The fine grid is looked at in tiles. A tile that holds no light worth seeing counts as dark, and a tile
//! that nothing but dark ones flow into this step stays so, whatever the flow does there.

use crate::crew::{Rows, crew};
use crate::fine::FINER;
use crate::grid::Size;
use crate::lanes::{Eight, Four, One};

/// How many cells a tile is, across and down.
pub const TILE: Size = Size { wide: 16, high: 8 };

/// Which tiles of a fine grid hold light, and which can this step.
pub struct Dark {
    /// The grid's size, and how many tiles that is.
    size: Size,
    tiles: Size,
    pub lit: Vec<bool>,
    pub reached: Vec<bool>,
    /// How many tiles are lit above and left of each corner.
    sums: Vec<u32>,
}

impl Dark {
    pub fn new(size: Size) -> Self {
        let tiles = Size {
            wide: size.wide.div_ceil(TILE.wide),
            high: size.high.div_ceil(TILE.high),
        };
        Dark {
            size,
            tiles,
            lit: vec![false; tiles.wide * tiles.high],
            reached: vec![false; tiles.wide * tiles.high],
            sums: vec![0; (tiles.wide + 1) * (tiles.high + 1)],
        }
    }

    /// Looks where the light lies that is `held`.
    pub fn look(&mut self, held: &[One]) {
        let (wide, tiles) = (self.size.wide, self.tiles);
        let bands =
            Rows::shared(tiles.high).zip(Rows::split(tiles.high, tiles.wide, &mut self.lit));
        crew(bands, |(rows, lit)| {
            for (ty, lit) in (rows.top..rows.foot).zip(lit.chunks_exact_mut(tiles.wide)) {
                let cells = held[ty * TILE.high * wide..]
                    .chunks_exact(wide)
                    .take(TILE.high);
                let mut most = vec![Eight::all(0); tiles.wide];
                for row in cells {
                    for (most, i) in most.iter_mut().zip((0..wide).step_by(TILE.wide)) {
                        *most = most.most(Eight::load(row, i)).most(Eight::load(row, i + 8));
                    }
                }
                for (lit, most) in lit.iter_mut().zip(most) {
                    *lit = most.wholes().into_iter().any(|cell| cell >= FAINT);
                }
            }
        });
        for ty in 0..tiles.high {
            let mut row = 0;
            for tx in 0..tiles.wide {
                row += u32::from(self.lit[ty * tiles.wide + tx]);
                let corner = (ty + 1) * (tiles.wide + 1) + tx + 1;
                self.sums[corner] = self.sums[corner - tiles.wide - 1] + row;
            }
        }
    }

    /// Finds which tiles light can come to in `dt` seconds of a flow that goes `u` and `v` on a grid of `size`, a [`FINER`]th as fine.
    pub fn reach(&mut self, u: &[f32], v: &[f32], size: Size, dt: f32) {
        let tiles = self.tiles;
        let (sums, scale) = (&self.sums, dt * FINER as f32);
        let bands =
            Rows::shared(tiles.high).zip(Rows::split(tiles.high, tiles.wide, &mut self.reached));
        crew(bands, |(rows, reached)| {
            for (ty, reached) in (rows.top..rows.foot).zip(reached.chunks_exact_mut(tiles.wide)) {
                for (tx, reached) in reached.iter_mut().enumerate() {
                    // The cells of the flow it lies in, and those beside them that its own are blended from.
                    let own = |t: usize, cells: usize, end: usize| {
                        let first = t * cells / FINER;
                        first.saturating_sub(1)..(first + cells / FINER + 1).min(end)
                    };
                    let columns = own(tx, TILE.wide, size.wide);
                    let mut most = Four::all(f32::NEG_INFINITY);
                    for y in own(ty, TILE.high, size.high) {
                        let row = y * size.wide;
                        let u = &u[row..][columns.clone()];
                        for (&u, &v) in u.iter().zip(&v[row..][columns.clone()]) {
                            most = most.most(Four::new([u, -u, v, -v]));
                        }
                    }
                    // The furthest it looks left and right, up and down.
                    let [left, right, up, down] = (most * Four::all(scale)).floats();
                    let tile = |cell: f32, cells: usize, tiles: usize| {
                        (cell.max(0.0) as usize / cells).min(tiles - 1)
                    };
                    let (x, y) = ((tx * TILE.wide) as f32, (ty * TILE.high) as f32);
                    let from_x = tile(x - left - 1.0, TILE.wide, tiles.wide);
                    let to_x = tile(x + TILE.wide as f32 + right + 1.0, TILE.wide, tiles.wide) + 1;
                    let from_y = tile(y - up - 1.0, TILE.high, tiles.high);
                    let to_y = tile(y + TILE.high as f32 + down + 1.0, TILE.high, tiles.high) + 1;
                    let sum = |x: usize, y: usize| sums[y * (tiles.wide + 1) + x];
                    *reached = sum(to_x, to_y) + sum(from_x, from_y)
                        > sum(from_x, to_y) + sum(to_x, from_y);
                }
            }
        });
    }

    /// Whether the sixteen cells from `i` on in row `y`, and all beside them, lie in the dark.
    pub fn is_dark(&self, i: usize, y: usize) -> bool {
        let (tx, ty) = (i / TILE.wide, y / TILE.high);
        let sum = |x: usize, y: usize| self.sums[y * (self.tiles.wide + 1) + x];
        let (left, right) = (tx.saturating_sub(1), (tx + 2).min(self.tiles.wide));
        let (top, foot) = (ty.saturating_sub(1), (ty + 2).min(self.tiles.high));
        sum(right, foot) + sum(left, top) == sum(left, foot) + sum(right, top)
    }
}

/// The thinnest light worth seeing: less than this shows as less than half the darkest step the screen has.
const FAINT: i16 = 32;

#[cfg(test)]
mod tests {
    use super::*;

    const SIZE: Size = Size {
        wide: 256,
        high: 128,
    };
    const FLOW: Size = Size { wide: 64, high: 64 };

    /// A sky with one lit cell at column 100 and row 60, so in tile 6 of row 7.
    fn one_lit() -> Dark {
        let mut held = vec![One::NONE; SIZE.wide * SIZE.high];
        held[60 * SIZE.wide + 100] = One::from(0.01);
        let mut dark = Dark::new(SIZE);
        dark.look(&held);
        dark
    }

    #[test]
    fn a_lit_cell_lights_its_tile_alone() {
        let dark = one_lit();
        let lit: Vec<usize> = (0..dark.lit.len()).filter(|&t| dark.lit[t]).collect();
        assert_eq!(lit, [7 * 16 + 6]);
        assert!(
            !dark.is_dark(80, 68),
            "the tile below it to the left looks at it"
        );
        assert!(dark.is_dark(128, 60) && dark.is_dark(96, 40));
    }

    #[test]
    fn light_reaches_the_tiles_it_flows_to() {
        let mut dark = one_lit();
        let cells = FLOW.wide * FLOW.high;
        // A step takes it 40 cells right and 20 up.
        let (u, v) = (vec![10.0; cells], vec![-5.0; cells]);
        dark.reach(&u, &v, FLOW, 1.0);
        let reached = |x: usize, y: usize| dark.reached[y / 8 * 16 + x / 16];
        assert!(reached(140, 40), "where it goes");
        assert!(!reached(100, 60), "not where it was");
        assert!(!reached(180, 40) && !reached(140, 10), "nor far past that");
    }
}
