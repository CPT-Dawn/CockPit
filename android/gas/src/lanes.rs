//! Four floats worked on as one, or eight whole numbers, which is what the tablet's cores do best.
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

/// A share from 0 to 1 as a whole number, 16,383 being all of it: how thick the light lies in a cell.
///
/// Eight of these go through an instruction where only four floats do, and they need no unpacking.
#[derive(Clone, Copy, Debug, PartialEq)]
#[repr(transparent)]
pub struct One(i16);

impl One {
    pub const NONE: One = One(0);
    pub const ALL: One = One(16_383);

    pub fn float(self) -> f32 {
        f32::from(self.0) * (1.0 / 16_383.0)
    }

    pub const fn whole(self) -> i16 {
        self.0
    }
}

impl From<f32> for One {
    fn from(share: f32) -> One {
        One((share.clamp(0.0, 1.0) * 16_383.0 + 0.5) as i16)
    }
}

/// Eight whole numbers of 16 bits, neighbours in a row. A sum too large for one stays at the largest there is.
#[derive(Clone, Copy)]
#[repr(transparent)]
pub struct Eight(Wholes);

#[cfg(target_arch = "aarch64")]
type Wholes = neon::int16x8_t;

#[cfg(not(target_arch = "aarch64"))]
type Wholes = [i16; 8];

/// As `lanes`, for eight whole numbers.
macro_rules! wholes {
    ($(#[$doc:meta])* $name:ident, $neon:ident, $plain:expr) => {
        $(#[$doc])*
        #[inline(always)]
        pub fn $name(self, other: Eight) -> Eight {
            #[cfg(target_arch = "aarch64")]
            // SAFETY: every 64 bit ARM core has NEON.
            return Eight(unsafe { neon::$neon(self.0, other.0) });
            #[cfg(not(target_arch = "aarch64"))]
            return Eight(std::array::from_fn(|i| $plain(self.0[i], other.0[i])));
        }
    };
}

impl Eight {
    wholes!(
        /// The sum of each two.
        plus,
        vqaddq_s16,
        i16::saturating_add
    );
    wholes!(
        /// What is left of each when the other is taken off.
        less,
        vqsubq_s16,
        i16::saturating_sub
    );
    wholes!(
        /// The smaller of each two.
        least,
        vminq_s16,
        i16::min
    );
    wholes!(
        /// The larger of each two.
        most,
        vmaxq_s16,
        i16::max
    );
    wholes!(
        /// The product of each two over 32,768, to the nearest.
        part,
        vqrdmulhq_s16,
        |a: i16, b: i16| { ((i32::from(a) * i32::from(b) + (1 << 14)) >> 15).min(32_767) as i16 }
    );
    wholes!(
        /// The product of each two over 32,768, rounded down.
        under,
        vqdmulhq_s16,
        |a: i16, b: i16| { ((i32::from(a) * i32::from(b)) >> 15).min(32_767) as i16 }
    );

    #[inline(always)]
    pub fn all(whole: i16) -> Eight {
        Eight::new([whole; 8])
    }

    #[inline(always)]
    pub fn new(wholes: [i16; 8]) -> Eight {
        #[cfg(target_arch = "aarch64")]
        // SAFETY: every 64 bit ARM core has NEON, and there are eight to read.
        return Eight(unsafe { neon::vld1q_s16(wholes.as_ptr()) });
        #[cfg(not(target_arch = "aarch64"))]
        return Eight(wholes);
    }

    #[inline(always)]
    pub fn wholes(self) -> [i16; 8] {
        #[cfg(target_arch = "aarch64")]
        // SAFETY: it is eight whole numbers either way.
        return unsafe { std::mem::transmute::<Wholes, [i16; 8]>(self.0) };
        #[cfg(not(target_arch = "aarch64"))]
        return self.0;
    }

    /// The eight of `from` that start at `i`.
    #[inline(always)]
    pub fn load(from: &[One], i: usize) -> Eight {
        let eight: &[One; 8] = from[i..i + 8].try_into().expect("eight of them");
        Eight::new(eight.map(|one| one.0))
    }

    #[inline(always)]
    pub fn store(self, to: &mut [One], i: usize) {
        let to: &mut [One; 8] = (&mut to[i..i + 8]).try_into().expect("eight of them");
        *to = self.wholes().map(One);
    }

    /// The four of `from` that start at `i`, and the four that start at `j`.
    ///
    /// # Safety
    /// All eight must be within `from`.
    #[inline(always)]
    pub unsafe fn fours(from: &[One], i: usize, j: usize) -> Eight {
        #[cfg(target_arch = "aarch64")]
        // SAFETY: the caller vouches for the places, and every 64 bit ARM core has NEON.
        return unsafe {
            let from = from.as_ptr().cast::<i16>();
            Eight(neon::vcombine_s16(
                neon::vld1_s16(from.add(i)),
                neon::vld1_s16(from.add(j)),
            ))
        };
        #[cfg(not(target_arch = "aarch64"))]
        return Eight(std::array::from_fn(|k| {
            from[if k < 4 { i + k } else { j + k - 4 }].0
        }));
    }

    /// What lies at each of eight `places` of `from`, and what lies next to it.
    ///
    /// # Safety
    /// Each place and the one after it must be within `from`.
    #[inline(always)]
    pub unsafe fn pairs(from: &[One], places: [[i32; 4]; 2]) -> (Eight, Eight) {
        #[cfg(target_arch = "aarch64")]
        // Two side by side are one word, so each pair is fetched at once.
        // SAFETY: the caller vouches for the places, a word need not lie even, and every 64 bit ARM core has NEON.
        return unsafe {
            let from = from.as_ptr();
            let word = |place: i32| from.add(place as usize).cast::<u32>();
            let [first, second] = places.map(|[a, b, c, d]| {
                let words = neon::vld1q_dup_u32(word(a));
                let words = neon::vld1q_lane_u32::<1>(word(b), words);
                let words = neon::vld1q_lane_u32::<2>(word(c), words);
                let words = neon::vld1q_lane_u32::<3>(word(d), words);
                neon::vreinterpretq_s16_u32(words)
            });
            (
                Eight(neon::vuzp1q_s16(first, second)),
                Eight(neon::vuzp2q_s16(first, second)),
            )
        };
        #[cfg(not(target_arch = "aarch64"))]
        {
            let at = |on: usize| {
                Eight(std::array::from_fn(|k| {
                    from[places[k / 4][k % 4] as usize + on].0
                }))
            };
            (at(0), at(1))
        }
    }

    /// Twice each.
    #[inline(always)]
    pub fn twice(self) -> Eight {
        self.plus(self)
    }

    /// Eight times each.
    #[inline(always)]
    pub fn eightfold(self) -> Eight {
        self.twice().twice().twice()
    }

    /// The way from this to `other`, a `share` of it gone, of which 16,384 is all.
    #[inline(always)]
    pub fn toward(self, other: Eight, share: Eight) -> Eight {
        self.plus(other.less(self).twice().part(share))
    }

    /// The eight as two times four floats.
    #[inline(always)]
    pub fn times(self, other: Eight) -> [Four; 2] {
        #[cfg(target_arch = "aarch64")]
        // SAFETY: every 64 bit ARM core has NEON.
        return unsafe {
            [
                Four(neon::vcvtq_f32_s32(neon::vmull_s16(
                    neon::vget_low_s16(self.0),
                    neon::vget_low_s16(other.0),
                ))),
                Four(neon::vcvtq_f32_s32(neon::vmull_high_s16(self.0, other.0))),
            ]
        };
        #[cfg(not(target_arch = "aarch64"))]
        return [0, 4].map(|at| {
            Four(std::array::from_fn(|k| {
                (i32::from(self.0[at + k]) * i32::from(other.0[at + k])) as f32
            }))
        });
    }

    /// Four floats, each rounded to the nearest whole number and laid four times side by side: the first two, and the last two.
    #[inline(always)]
    pub fn spread(four: Four) -> [Eight; 2] {
        #[cfg(target_arch = "aarch64")]
        // SAFETY: every 64 bit ARM core has NEON.
        return unsafe {
            let once = neon::vqmovn_s32(neon::vcvtnq_s32_f32(four.0));
            let once = neon::vcombine_s16(once, once);
            let twice = neon::vzip1q_s16(once, once);
            [
                Eight(neon::vzip1q_s16(twice, twice)),
                Eight(neon::vzip2q_s16(twice, twice)),
            ]
        };
        #[cfg(not(target_arch = "aarch64"))]
        {
            let once = four.0.map(|x| x.round_ties_even() as i16);
            [0, 2].map(|at| Eight(std::array::from_fn(|k| once[at + k / 4])))
        }
    }
}

impl Four {
    /// These and `other` as whole numbers, rounded to the nearest.
    #[inline(always)]
    pub fn eight(self, other: Four) -> Eight {
        #[cfg(target_arch = "aarch64")]
        // SAFETY: every 64 bit ARM core has NEON.
        return unsafe {
            Eight(neon::vcombine_s16(
                neon::vqmovn_s32(neon::vcvtnq_s32_f32(self.0)),
                neon::vqmovn_s32(neon::vcvtnq_s32_f32(other.0)),
            ))
        };
        #[cfg(not(target_arch = "aarch64"))]
        return Eight(std::array::from_fn(|k| {
            (if k < 4 { self.0[k] } else { other.0[k - 4] }).round_ties_even() as i16
        }));
    }

    /// The square root of each, good to two figures and a half, for more than 0.
    #[inline(always)]
    pub fn rough_root(self) -> Four {
        #[cfg(target_arch = "aarch64")]
        // SAFETY: every 64 bit ARM core has NEON.
        return Four(unsafe { neon::vmulq_f32(self.0, neon::vrsqrteq_f32(self.0)) });
        #[cfg(not(target_arch = "aarch64"))]
        return Four(self.0.map(f32::sqrt));
    }

    /// How far each lies from 0.
    #[inline(always)]
    pub fn abs(self) -> Four {
        #[cfg(target_arch = "aarch64")]
        // SAFETY: every 64 bit ARM core has NEON.
        return Four(unsafe { neon::vabsq_f32(self.0) });
        #[cfg(not(target_arch = "aarch64"))]
        return Four(self.0.map(f32::abs));
    }

    /// The largest whole number up to each.
    #[inline(always)]
    pub fn down(self) -> Four {
        #[cfg(target_arch = "aarch64")]
        // SAFETY: every 64 bit ARM core has NEON.
        return Four(unsafe { neon::vrndmq_f32(self.0) });
        #[cfg(not(target_arch = "aarch64"))]
        return Four(self.0.map(f32::floor));
    }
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
