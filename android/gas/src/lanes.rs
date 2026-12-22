//! Four floats worked on as one, which is what the tablet's cores do best.
//!
//! Its cores run instructions strictly in turn, so a loop is fast only when the next four floats are
//! started while the last four are still under way. The compiler does not see to that by itself in
//! the loops that matter most, so those are written with [`Four`], several at a time.

use std::ops::{Add, Mul, Sub};

#[cfg(target_arch = "aarch64")]
use std::arch::aarch64 as neon;

/// Four floats: neighbours in a row, or all that one cell holds of a kind.
#[derive(Clone, Copy)]
#[repr(transparent)]
pub struct Four(Held);

#[cfg(target_arch = "aarch64")]
type Held = neon::float32x4_t;

/// A PC only tests and compares, so plain floats do there.
#[cfg(not(target_arch = "aarch64"))]
type Held = [f32; 4];

/// Picks NEON's own instruction on the tablet, and the same sum float by float elsewhere.
macro_rules! lanes {
    ($(#[$doc:meta])* $name:ident, $neon:ident, $plain:expr) => {
        $(#[$doc])*
        #[inline(always)]
        pub fn $name(self, other: Four) -> Four {
            #[cfg(target_arch = "aarch64")]
            // SAFETY: every 64 bit ARM core has NEON.
            return Four(unsafe { neon::$neon(self.0, other.0) });
            #[cfg(not(target_arch = "aarch64"))]
            return Four(std::array::from_fn(|i| $plain(self.0[i], other.0[i])));
        }
    };
}

impl Four {
    pub const NONE: Four = Four::new([0.0; 4]);

    #[cfg(target_arch = "aarch64")]
    pub const fn new(floats: [f32; 4]) -> Four {
        // SAFETY: both are four floats side by side, and any bits make a float.
        Four(unsafe { std::mem::transmute::<[f32; 4], Held>(floats) })
    }

    #[cfg(not(target_arch = "aarch64"))]
    pub const fn new(floats: [f32; 4]) -> Four {
        Four(floats)
    }

    #[inline(always)]
    pub fn all(float: f32) -> Four {
        Four::new([float; 4])
    }

    #[inline(always)]
    pub fn floats(self) -> [f32; 4] {
        #[cfg(target_arch = "aarch64")]
        // SAFETY: as in `new`.
        return unsafe { std::mem::transmute::<Held, [f32; 4]>(self.0) };
        #[cfg(not(target_arch = "aarch64"))]
        return self.0;
    }

    /// The four floats of `from` that start at `i`.
    #[inline(always)]
    pub fn load(from: &[f32], i: usize) -> Four {
        let four: &[f32; 4] = from[i..i + 4].try_into().expect("four of them");
        Four::new(*four)
    }

    #[inline(always)]
    pub fn store(self, to: &mut [f32], i: usize) {
        to[i..i + 4].copy_from_slice(&self.floats());
    }

    lanes!(
        /// The lesser of each pair; a number wins over what is not one.
        least,
        vminnmq_f32,
        f32::min
    );
    lanes!(
        /// The greater of each pair; a number wins over what is not one.
        most,
        vmaxnmq_f32,
        f32::max
    );
    lanes!(plus, vaddq_f32, |a, b| a + b);
    lanes!(minus, vsubq_f32, |a, b| a - b);
    lanes!(times, vmulq_f32, |a, b| a * b);

    /// This and `a` times `b`.
    #[inline(always)]
    pub fn and(self, a: Four, b: Four) -> Four {
        #[cfg(target_arch = "aarch64")]
        // SAFETY: every 64 bit ARM core has NEON.
        return Four(unsafe { neon::vfmaq_f32(self.0, a.0, b.0) });
        #[cfg(not(target_arch = "aarch64"))]
        return self + a * b;
    }

    /// The way from this to `other`, a `share` of it gone.
    #[inline(always)]
    pub fn toward(self, other: Four, share: f32) -> Four {
        self.and(other - self, Four::all(share))
    }

    /// One over the square root of each, good to four figures; 0 gives a huge number, or infinity.
    #[inline(always)]
    pub fn inverse_root(self) -> Four {
        #[cfg(target_arch = "aarch64")]
        // SAFETY: every 64 bit ARM core has NEON.
        return unsafe {
            let guess = neon::vrsqrteq_f32(self.0);
            let better = neon::vrsqrtsq_f32(neon::vmulq_f32(self.0, guess), guess);
            Four(neon::vmulq_f32(guess, better))
        };
        #[cfg(not(target_arch = "aarch64"))]
        return Four(self.0.map(inverse_root));
    }

    /// The eight of this and `other` by turns: one of this, one of that.
    #[inline(always)]
    pub fn zip(self, other: Four) -> (Four, Four) {
        let (a, b) = (self.floats(), other.floats());
        (
            Four::new([a[0], b[0], a[1], b[1]]),
            Four::new([a[2], b[2], a[3], b[3]]),
        )
    }

    /// Each with what is past the point cut off, as a float still: none is below zero.
    #[inline(always)]
    pub fn floor(self) -> Four {
        #[cfg(target_arch = "aarch64")]
        // SAFETY: every 64 bit ARM core has NEON.
        return Four(unsafe { neon::vrndq_f32(self.0) });
        #[cfg(not(target_arch = "aarch64"))]
        return Four(self.0.map(|x| x as i32 as f32));
    }

    /// Each as a whole number, what is past the point cut off.
    #[inline(always)]
    pub fn whole(self) -> [i32; 4] {
        #[cfg(target_arch = "aarch64")]
        // SAFETY: every 64 bit ARM core has NEON, and both are four whole numbers side by side.
        return unsafe {
            std::mem::transmute::<neon::int32x4_t, [i32; 4]>(neon::vcvtq_s32_f32(self.0))
        };
        #[cfg(not(target_arch = "aarch64"))]
        return self.0.map(|x| x as i32);
    }
}

/// Four floats at half the size, good to three figures: as the light is kept, since fetching it is as much work as the sums.
#[derive(Clone, Copy)]
#[repr(C, align(8))]
pub struct Half([u16; 4]);

impl Half {
    pub const NONE: Half = Half([0; 4]);

    #[inline(always)]
    pub fn four(self) -> Four {
        #[cfg(target_arch = "aarch64")]
        // SAFETY: every 64 bit ARM core has NEON, and both are four half floats side by side.
        return Four(unsafe {
            neon::vcvt_f32_f16(std::mem::transmute::<[u16; 4], neon::float16x4_t>(self.0))
        });
        #[cfg(not(target_arch = "aarch64"))]
        return Four(self.0.map(whole_float));
    }
}

impl From<Half> for Four {
    #[inline(always)]
    fn from(half: Half) -> Four {
        half.four()
    }
}

impl From<Four> for Half {
    #[inline(always)]
    fn from(four: Four) -> Half {
        #[cfg(target_arch = "aarch64")]
        // SAFETY: as in `four`.
        return Half(unsafe {
            std::mem::transmute::<neon::float16x4_t, [u16; 4]>(neon::vcvt_f16_f32(four.0))
        });
        #[cfg(not(target_arch = "aarch64"))]
        return Half(four.0.map(half_float));
    }
}

/// `value` as a half float. What is too small for one is nothing, and what is too much is the most there is.
#[inline(always)]
pub fn half_float(value: f32) -> u16 {
    // Every half float is a float with its exponent moved and its last 13 bits cut.
    let bits = value.to_bits();
    let size = (bits & 0x7fff_ffff).min(0x477f_e000);
    let moved = ((size + 0x1000) >> 13).wrapping_sub(112 << 10).min(0x7bff);
    let seen = if size < 0x3880_0000 { 0 } else { moved };
    (seen | (bits >> 16 & 0x8000)) as u16
}

#[cfg(any(test, not(target_arch = "aarch64")))]
fn whole_float(half: u16) -> f32 {
    let size = u32::from(half & 0x7fff);
    let seen = if size < 1 << 10 {
        0
    } else {
        (size << 13) + (112 << 23)
    };
    f32::from_bits(seen | u32::from(half & 0x8000) << 16)
}

impl Default for Four {
    fn default() -> Self {
        Four::NONE
    }
}

impl Add for Four {
    type Output = Four;
    #[inline(always)]
    fn add(self, other: Four) -> Four {
        self.plus(other)
    }
}

impl Sub for Four {
    type Output = Four;
    #[inline(always)]
    fn sub(self, other: Four) -> Four {
        self.minus(other)
    }
}

impl Mul for Four {
    type Output = Four;
    #[inline(always)]
    fn mul(self, other: Four) -> Four {
        self.times(other)
    }
}

/// `a * b + c`: in one instruction on the tablet, and as two on a PC that may have no such one.
#[inline(always)]
pub fn fused(a: f32, b: f32, c: f32) -> f32 {
    if cfg!(any(target_arch = "aarch64", target_feature = "fma")) {
        a.mul_add(b, c)
    } else {
        a * b + c
    }
}

/// One over the square root of `x`, within a few parts in a million, for `x` of 0 and up (0 gives a
/// huge number, not infinity). The tablet's own root and division hold up all else for some 30 turns
/// each; this is a guess from the number's bits, made better twice.
#[inline(always)]
pub fn inverse_root(x: f32) -> f32 {
    let guess = f32::from_bits(0x5f37_5a86u32.wrapping_sub(x.to_bits() >> 1));
    let half = x * 0.5;
    let better = guess * fused(-half * guess, guess, 1.5);
    better * fused(-half * better, better, 1.5)
}

/// Tells the memory that the cell at `i` is wanted soon. It is only a hint: a place past the end is no harm.
#[inline(always)]
pub fn fetch<T>(of: &[T], i: usize) {
    #[cfg(target_arch = "aarch64")]
    // SAFETY: a prefetch reads nothing and never faults, wherever it points.
    unsafe {
        std::arch::asm!("prfm pldl1keep, [{}]", in(reg) of.as_ptr().wrapping_add(i), options(nostack, preserves_flags, readonly));
    }
    #[cfg(not(target_arch = "aarch64"))]
    let _ = (of, i);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_quick_root_is_near_the_true_one() {
        for x in [1e-8f32, 0.003, 0.5, 1.0, 1.5, 7.0, 90_000.0, 1e12] {
            let off = inverse_root(x) * x.sqrt() - 1.0;
            assert!(off.abs() < 1e-5, "{x} is off by {off}");
            let off = Four::all(x).inverse_root().floats()[2] * x.sqrt() - 1.0;
            assert!(off.abs() < 1e-4, "{x} is off by {off} four at a time");
        }
        assert_eq!(inverse_root(0.0) * 0.0, 0.0);
    }

    #[test]
    fn half_floats_keep_three_figures() {
        assert_eq!(
            [0.0, 1.0, -2.0, 1_000.0, 1e9, 1e-7].map(half_float),
            [0, 0x3c00, 0xc000, 0x63d0, 0x7bff, 0]
        );
        for x in [0.001f32, 0.3, 1.4999, 3.7, -640.3] {
            assert!((whole_float(half_float(x)) / x - 1.0).abs() < 0.0005, "{x}");
            assert_eq!(
                Half::from(Four::all(x)).four().floats(),
                [whole_float(half_float(x)); 4]
            );
        }
    }

    #[test]
    fn four_work_as_one() {
        let (a, b) = (
            Four::new([1.0, -2.0, 3.5, 0.0]),
            Four::new([4.0, 1.0, f32::NAN, -1.0]),
        );
        assert_eq!(a.least(b).floats(), [1.0, -2.0, 3.5, -1.0]);
        assert_eq!(a.most(b).floats(), [4.0, 1.0, 3.5, 0.0]);
        assert_eq!(
            a.toward(Four::all(2.0), 0.5).floats(),
            [1.5, 0.0, 2.75, 1.0]
        );
        assert_eq!(a.whole(), [1, -2, 3, 0]);
    }
}
