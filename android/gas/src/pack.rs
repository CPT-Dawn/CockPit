//! Packing: the gas as the GPU keeps it, so the drawing thread only hands it over.

use crate::carry::{Flow, Light};
use crate::crew::Rows;
use crate::dark::Dark;
use crate::fine::{between_cells, between_rows};
use crate::gas::MOST_INK;
use crate::grid::{Grid, Size};
use crate::lanes::{Eight, Four, Half, One, half_float};

/// Each cell's drift in design pixels, as two half floats.
pub fn drift(flow: &[Four], cell: f32, to: &mut [u32]) {
    for (to, flow) in to.iter_mut().zip(flow) {
        let [_, _, across, down] = flow.floats();
        *to = u32::from(half_float(across * cell)) | u32::from(half_float(down * cell)) << 16;
    }
}

/// Each cell's ink, 0 to [`MOST_INK`], as its square root in ten bits a channel, so the darks keep their steps.
pub fn ink(ink: &[Half], to: &mut [u32]) {
    // Four cells are started before the first is done, or the core would wait on each. The solver's grids come in fours.
    for (to, ink) in to
        .as_chunks_mut::<4>()
        .0
        .iter_mut()
        .zip(ink.as_chunks::<4>().0)
    {
        *to = std::array::from_fn(|k| {
            // A shade over nothing, so nothing has a root to divide by.
            let share = (ink[k].four() * Four::all(1.0 / MOST_INK))
                .most(Four::all(1e-12))
                .least(Four::all(1.0));
            let root = Four::all(0.5).and(share * share.inverse_root(), Four::all(1023.0));
            let [red, green, blue, _] = root.whole();
            (red | green << 10 | blue << 20) as u32
        });
    }
}

/// How many squares the design is cut into where the `speed` is told, across and down. The app draws the sky on the same ones.
const SQUARES: (usize, usize) = (64, 40);

/// Writes how fast the gas goes round each corner of [`SQUARES`], in design pixels a second as two half floats, row by row.
pub fn speed(flow: &Flow, grid: &Grid, to: &mut [u32]) {
    let Size { wide, high } = grid.size;
    for (i, to) in to.iter_mut().enumerate() {
        let near = |corner: usize, squares: usize, cells: usize| {
            let middle = corner * cells / squares;
            middle.saturating_sub(2)..(middle + 2).min(cells)
        };
        let columns = near(i % (SQUARES.0 + 1), SQUARES.0, wide);
        let (mut across, mut down, mut count) = (0.0, 0.0, 0.0);
        for y in near(i / (SQUARES.0 + 1), SQUARES.1, high) {
            let row = y * wide;
            across += flow.u[row..][columns.clone()].iter().sum::<f32>();
            down += flow.v[row..][columns.clone()].iter().sum::<f32>();
            count += columns.len() as f32;
        }
        let share = grid.cell / count;
        *to = u32::from(half_float(across * share)) | u32::from(half_float(down * share)) << 16;
    }
}

/// How bright the light of the `rows` looks, as a liquid would show it: the square root of it, 0 to [`BRIGHTEST`], in a
/// byte for each cell. It is the brighter the thicker it lies, and its folds shine on the side that faces the star, which
/// lies as `star` says from each cell of a grid of `size`. This is worked out here and not on the GPU, which would need
/// five looks at the thickness for each pixel of the screen.
pub fn folds(
    thick: &Light<One>,
    dark: &Dark,
    star: &[Vec<f32>; 2],
    size: Size,
    rows: Rows,
    to: &mut [u8],
) {
    let Size { wide, high } = thick.size;
    let mut towards = [vec![0.0; size.wide + 2], vec![0.0; size.wide + 2]];
    // What lies past the row's ends is as thick as they are.
    let mut here = vec![One::NONE; wide + 2 * BESIDE];
    for (y, to) in (rows.top..rows.foot).zip(to.chunks_exact_mut(wide)) {
        for (star, towards) in star.iter().zip(&mut towards) {
            between_rows(star, size, y, 1.0, towards);
        }
        let row = |y: usize| &thick.held[y * wide..][..wide];
        let own = row(y);
        here[BESIDE..wide + BESIDE].copy_from_slice(own);
        here[..BESIDE].fill(own[0]);
        here[wide + BESIDE..].fill(own[wide - 1]);
        let (above, below) = (
            row(y.saturating_sub(BESIDE)),
            row((y + BESIDE).min(high - 1)),
        );
        let dark = |i: usize| dark.is_dark(i, y);
        fold_row(&here, [above, below], &towards, dark, to);
    }
}

#[inline(never)] // On its own, its loop keeps all of the core's registers.
fn fold_row(
    here: &[One],
    [above, below]: [&[One]; 2],
    [across, down]: &[Vec<f32>; 2],
    dark: impl Fn(usize) -> bool,
    to: &mut [u8],
) {
    let (none, all) = (Four::all(0.0), Four::all(255.0));
    for (i, to) in to.as_chunks_mut::<16>().0.iter_mut().enumerate() {
        let (set, i) = (i * 4, i * 16);
        if dark(i) {
            *to = [0; 16];
            continue;
        }
        let (across, down) = (
            between_cells(across, set, GLOSS),
            between_cells(down, set, GLOSS),
        );
        let looks: [[Four; 2]; 2] = std::array::from_fn(|k| {
            let i = i + k * 8;
            // How steep it is, 1 being three quarters of the thickest from one side to the other.
            let along = Eight::load(here, i + 2 * BESIDE).less(Eight::load(here, i));
            let over = Eight::load(below, i).less(Eight::load(above, i));
            let (along, over) = (along.eightfold(), over.eightfold());
            // How much brighter that makes it, 1 being 8,192.
            let faces = along.part(across[k]).plus(over.part(down[k])).twice();
            let gloss = Eight::all(8_192)
                .less(faces)
                .most(Eight::all(2_458))
                .least(Eight::all(22_938));
            let steep = along
                .part(along)
                .plus(over.part(over))
                .least(Eight::all(STEEPEST));
            // 1 is 16,384 here, and 4,096 with the gloss.
            let edge = Eight::all(16_384).plus(steep.part(Eight::all(EDGE)).twice().twice());
            let gloss = gloss.part(edge);
            // A thick light is brighter than its share.
            let thick = Eight::load(here, i + BESIDE);
            let light = thick.part(Eight::all(THICK)).twice().plus(Eight::all(THIN));
            thick.twice().part(light).times(gloss)
        });
        let looks = looks.map(|look| {
            // A shade over nothing, so nothing has a root to divide by.
            let [first, second] = look.map(|share| {
                let share = share.and(Four::all(1.0), Four::all(1.0));
                (share.rough_root() * Four::all(255.0 / 8_192.0))
                    .most(none)
                    .least(all)
            });
            first.eight(second).wholes()
        });
        *to = std::array::from_fn(|k| looks[k / 8][k % 8] as u8);
    }
}

/// How many cells off, on either side, the thickness is compared to tell which way it slopes.
const BESIDE: usize = 2;

/// How much a slope towards the star shines, how much a steep one does whichever way it lies, and the steepest that
/// counts, as [`fold_row`] tells them.
const GLOSS: f32 = 6.6 * 0.375 * 8_192.0;
const EDGE: i16 = 19_123;
const STEEPEST: i16 = 4_486;

/// The brightest a cell is told.
pub const BRIGHTEST: f32 = 6.0;

/// How bright a thin light is for its thickness, and how much more a thick one, as shares of [`BRIGHTEST`].
const THIN: i16 = (0.16 * 3.0 / BRIGHTEST * 16_384.0) as i16;
const THICK: i16 = (1.1 * 9.0 / BRIGHTEST * 16_384.0) as i16;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_drift_packs_as_half_floats_in_pixels() {
        let mut packed = [0];
        drift(&[Four::new([9.0, 9.0, 0.1, -0.2])], 10.0, &mut packed);
        assert_eq!(packed, [0xc000_3c00]);
    }

    #[test]
    fn an_ink_packs_as_its_root_in_ten_bits() {
        let mut packed = [0; 4];
        ink(
            &[
                [MOST_INK, 0.0, 9.0, 0.0],
                [-1.0, MOST_INK * 0.36, 1e-9, 0.0],
                [0.0; 4],
                [0.0; 4],
            ]
            .map(|ink| Four::new(ink).into()),
            &mut packed,
        );
        assert_eq!(
            packed.map(|p| [p & 1023, p >> 10 & 1023, p >> 20]),
            [[1023, 0, 1023], [0, 614, 0], [0; 3], [0; 3]]
        );
    }
}
