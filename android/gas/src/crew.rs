//! Sharing out a step's work among the cores the drawing leaves idle.
//!
//! The threads live as long as the gas does. The tablet's kernel puts threads that were only just
//! started on one core together, where three of them take longer than two.

use rayon::{ThreadPool, ThreadPoolBuilder};
use std::ops::Range;

/// How many threads share the work: one for each of the tablet's cores. The drawing outranks them, and what it
/// leaves of its own core is worth having.
const CREW: usize = 4;

/// How many bands a grid's rows are cut into. There are far more than threads, so one that the drawing holds up leaves the rest to the others.
pub const BANDS: usize = 12;

/// Starts the threads. What is done inside their [`ThreadPool::install`] shares its bands among them.
pub fn hire() -> ThreadPool {
    ThreadPoolBuilder::new()
        .num_threads(CREW)
        .thread_name(|i| format!("cockpit-gas-{i}"))
        .start_handler(|_| yield_to_the_drawing())
        .build()
        .expect("the gas's threads start")
}

/// Gives this thread the common priority. It starts with that of the thread that made the gas, which is the
/// app's main one: Android ranks that over the drawing, and the picture would halt while the gas is solved.
fn yield_to_the_drawing() {
    // SAFETY: it takes plain numbers, and 0 is the calling thread. Where it is refused, the thread keeps its priority.
    unsafe { libc::setpriority(libc::PRIO_PROCESS, 0, 0) };
}

/// A band of a grid's rows: from `top` up to `foot`, which is the next one's.
#[derive(Clone, Copy)]
pub struct Rows {
    pub top: usize,
    pub foot: usize,
}

impl Rows {
    /// The bands of `high` rows, as even as they come.
    pub fn shared(high: usize) -> impl Iterator<Item = Rows> {
        (0..BANDS).map(move |i| Rows {
            top: high * i / BANDS,
            foot: high * (i + 1) / BANDS,
        })
    }

    /// The same bands, cut out of `cells` that lie `wide` to a row.
    pub fn split<T>(high: usize, wide: usize, cells: &mut [T]) -> impl Iterator<Item = &mut [T]> {
        let mut rest = cells;
        Rows::shared(high).map(move |rows| {
            rest.split_off_mut(..(rows.foot - rows.top) * wide)
                .expect("a grid holds all its rows")
        })
    }

    /// Its rows without the grid's outermost two.
    pub fn inner(self, high: usize) -> Range<usize> {
        self.top.max(1)..self.foot.min(high - 1)
    }
}

/// Does `work` on each of the `bands`, shared among the threads, and returns once all are done.
pub fn crew<B: Send>(bands: impl Iterator<Item = B> + Send, work: impl Fn(B) + Sync) {
    let work = &work;
    rayon::scope(|scope| {
        for band in bands {
            scope.spawn(move |_| work(band));
        }
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_bands_cover_every_row_once() {
        for high in [32, 80, 160, 320, 400] {
            let mut cells = vec![0; high * 3];
            let bands = Rows::shared(high).zip(Rows::split(high, 3, &mut cells));
            let look = |(rows, cells): (Rows, &mut [usize])| {
                assert_eq!(cells.len(), (rows.foot - rows.top) * 3);
                for (i, cell) in cells.iter_mut().enumerate() {
                    *cell += rows.top + i / 3 + 1;
                }
            };
            hire().install(|| crew(bands, look));
            let once: Vec<usize> = (0..high * 3).map(|i| i / 3 + 1).collect();
            assert_eq!(cells, once);
        }
    }
}
