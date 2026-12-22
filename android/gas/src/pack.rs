//! Packing: the gas as the GPU keeps it, so the drawing thread only hands it over.

use crate::gas::MOST_INK;
use crate::lanes::{Four, Half, half_float};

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
