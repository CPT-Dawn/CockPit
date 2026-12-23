//! A grid of square cells over the design, and the shapes that are laid on it.

use crate::crew::Rows;
use crate::lanes::{fused, inverse_root};

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Size {
    pub wide: usize,
    pub high: usize,
}

/// A grid over the 1280 x 800 of the design, and what of it is solid.
pub struct Grid {
    pub size: Size,
    /// How many design pixels a cell is across.
    pub cell: f32,
    /// How many cells a design pixel is across.
    pub per_pixel: f32,
    /// 1 where the gas is, 0 in a body.
    pub open: Vec<f32>,
}

/// The room that laying a shape on a grid takes: its curve across the columns, and what share of it each cell of a row has.
pub struct Room {
    curve: Vec<f32>,
    shares: Vec<f32>,
}

impl Room {
    pub fn new(wide: usize) -> Self {
        Room {
            curve: vec![0.0; wide],
            shares: vec![0.0; wide],
        }
    }
}

/// A row's piece of a shape: where its first cell lies among those of the asked rows, how far that one is from the
/// shape's middle in cells, and each cell's share.
pub struct Piece<'a> {
    pub at: usize,
    pub dx: f32,
    pub dy: f32,
    pub shares: &'a [f32],
}

impl Grid {
    pub fn new(wide: usize, high: usize) -> Self {
        Grid {
            size: Size { wide, high },
            cell: DESIGN_WIDE / wide as f32,
            per_pixel: wide as f32 / DESIGN_WIDE,
            open: vec![1.0; wide * high],
        }
    }

    /// Makes round bodies solid, each three floats (x, y, radius), and all else open.
    pub fn bodies(&mut self, circles: &[f32]) {
        self.open.fill(1.0);
        for circle in circles.as_chunks::<3>().0 {
            let (cx, cy, r) = (
                circle[0] / self.cell - 0.5,
                circle[1] / self.cell - 0.5,
                circle[2] / self.cell,
            );
            for (y, row) in self.open.chunks_exact_mut(self.size.wide).enumerate() {
                let dy = y as f32 - cy;
                for (x, open) in row.iter_mut().enumerate() {
                    let dx = x as f32 - cx;
                    if dx * dx + dy * dy < r * r {
                        *open = 0.0;
                    }
                }
            }
        }
    }

    /// Lays a bell on the `rows` of the grid: a share of 1 at (`x`, `y`), falling off to nothing at `reach` * 1.6. None of it lies in a body or on the edge.
    pub fn bell(
        &self,
        rows: Rows,
        room: &mut Room,
        [x, y, reach]: [f32; 3],
        mut lay: impl FnMut(Piece),
    ) {
        let (cx, cy) = (x / self.cell - 0.5, y / self.cell - 0.5);
        let r = (reach / self.cell).max(0.7);
        if !(cx + cy + r).is_finite() {
            return;
        }
        let Size { wide, high } = self.size;
        let (left, right) = span(cx, r * 1.6, wide);
        let (top, foot) = span(cy, r * 1.6, high);
        let (top, foot) = (top.max(rows.top), foot.min(rows.foot));
        if left >= right || top >= foot {
            return;
        }
        // A bell is one curve across times one down, so each is worked out once.
        let steep = -2.0 / (r * r);
        let count = right - left;
        for (i, share) in room.curve[..count].iter_mut().enumerate() {
            let dx = (left + i) as f32 - cx;
            *share = (dx * dx * steep).exp();
        }
        for iy in top..foot {
            let dy = iy as f32 - cy;
            let down = (dy * dy * steep).exp();
            let at = iy * wide + left;
            for ((share, across), open) in room.shares[..count]
                .iter_mut()
                .zip(&room.curve)
                .zip(&self.open[at..])
            {
                *share = across * down * open;
            }
            lay(Piece {
                at: at - rows.top * wide,
                dx: left as f32 - cx,
                dy,
                shares: &room.shares[..count],
            });
        }
    }

    /// Lays a ring on the `rows` of the grid: a share of 1 at `radius` from (`x`, `y`), falling off to nothing `width` nearer and further.
    pub fn ring(
        &self,
        rows: Rows,
        room: &mut Room,
        [x, y, radius, width]: [f32; 4],
        mut lay: impl FnMut(Piece),
    ) {
        let (cx, cy) = (x / self.cell - 0.5, y / self.cell - 0.5);
        let r = radius.max(0.0) / self.cell;
        let half = (width / self.cell).max(1.0);
        if !(cx.abs() + cy.abs() + (r + half) * (r + half)).is_finite() {
            return;
        }
        let Size { wide, high } = self.size;
        let (top, foot) = span(cy, r + half, high);
        let (top, foot) = (top.max(rows.top), foot.min(rows.foot));
        for iy in top..foot {
            let dy = iy as f32 - cy;
            let far = |r: f32| (r * r - dy * dy).max(0.0).sqrt();
            let (left, right) = span(cx, far(r + half), wide);
            // The row goes through the ring in one piece, or in two with the hole between them.
            let hole = far((r - half).max(0.0));
            let (near, back) = if hole > 2.0 {
                let within = |x: f32| (x.max(0.0) as usize).clamp(left, right.max(left));
                (within((cx - hole).ceil()), within((cx + hole).floor()))
            } else {
                (right, right)
            };
            for (from, to) in [(left, near), (back, right)] {
                if from >= to {
                    continue;
                }
                let at = iy * wide + from;
                let count = to - from;
                let start = from as f32 - cx;
                for (i, (share, open)) in room.shares[..count]
                    .iter_mut()
                    .zip(&self.open[at..])
                    .enumerate()
                {
                    let dx = start + i as i32 as f32;
                    let square = fused(dx, dx, dy * dy).max(1e-6);
                    let off = (square * inverse_root(square) - r) / half;
                    let hump = (1.0 - off * off).max(0.0);
                    *share = hump * hump * open;
                }
                lay(Piece {
                    at: at - rows.top * wide,
                    dx: start,
                    dy,
                    shares: &room.shares[..count],
                });
            }
        }
    }
}

/// The cells within `far` of `middle` on a side of `cells`, the edge's left out, as a range's start and end.
fn span(middle: f32, far: f32, cells: usize) -> (usize, usize) {
    let within = |x: f32| x.clamp(0.0, cells as f32) as usize;
    (
        within(middle - far).max(1),
        (within(middle + far) + 2).min(cells - 1),
    )
}

/// The design's width, in pixels.
const DESIGN_WIDE: f32 = 1280.0;
