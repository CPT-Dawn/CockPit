//! The gas the CockPit's sky is made of, and the motes that ride it.
//!
//! [`Gas`] is a real flow on a grid of square cells over the 1280 x 800 of the design. The app
//! drives it from Kotlin through [`face`]; the tests and the bench drive it as it is.

mod air;
mod carry;
mod crew;
mod dark;
mod drain;
pub mod face;
mod fine;
mod gas;
mod grid;
mod lanes;
mod motes;
mod pack;
mod pressure;

pub use gas::{DRIFT, Gas, INK, MOST_INK};
pub use motes::{MOST_MOTES, MOTE_WORDS, Spray};
pub use pressure::Pressure;
