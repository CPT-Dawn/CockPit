//! The flow itself: what pushes it, and how it goes on by itself.

use crate::air::Air;
use crate::carry::{Light, Limits, Stream};
use crate::crew::{Rows, crew, hire};
use crate::dark::Dark;
use crate::drain::Drain;
use crate::fine::FINER;
use crate::grid::{Grid, Piece, Room, Size};
use crate::lanes::{Four, Half, One, fused, inverse_root};
use crate::motes::{Motes, Spray};
use crate::pack;
use rayon::ThreadPool;
use std::sync::Arc;

/// A real flow over the 1280 x 800 of the design. What moves through it pushes it, and it swirls,
/// parts round what is solid and settles by itself. It carries how far each place has been dragged
/// from home, by which the nebula's clouds are bent, coloured light, and motes.
///
/// After Stam's "Stable Fluids": each step pushes, makes the flow keep its volume, then carries
/// everything along it, which stays calm however hard it is pushed. Positions and speeds come in as
/// design pixels and pixels a second.
///
/// The light's colour lies on the flow's own cells. How thick it lies is kept apart, on cells
/// [`FINER`] times as fine, over the upper half of the design alone: the eye follows the threads and
/// not their hue, a coarser flow draws them just as thin, and below lies the glass, which hides them.
pub struct Gas {
    /// The threads that share its steps.
    crew: Arc<ThreadPool>,
    /// The flow's grid, which the light's colour shares.
    grid: Grid,
    air: Air,
    /// How fast the light goes this step, across and down, and room for how fast it goes the next. It follows the flow of the step
    /// before, so it can be carried while the next one is worked out.
    steady: [Vec<f32>; 2],
    coming: [Vec<f32>; 2],
    ink: Light<Half>,
    thick: Light<One>,
    dark: Dark,
    /// How thick the colour's cells are lit, where the thickness has to be made up from them.
    sums: Vec<f32>,
    /// Which way the star lies from each of the flow's cells, across and down: 1 far off it, and less near it.
    star: [Vec<f32>; 2],
    /// The pushes it was told of since its last step.
    told: Vec<Told>,
    /// How much thicker they light each of the flow's cells, as shares of the thickest.
    laid: Vec<f32>,
    circles: Vec<f32>,
    drains: Vec<Drain>,
    temper: Temper,
    /// How often in a second the gas's colour cools to a third of the way it has to go.
    cools: f32,
    motes: Motes,
}

/// A push that waits for the next step: where it is laid, which way it goes and the colour it lights the gas by.
struct Told {
    shape: Shape,
    by: By,
    color: Option<Four>,
}

/// Which way a push goes, in cells a second: one way, away from its middle, or in towards it and round it.
enum By {
    Way(f32, f32),
    Outward(f32),
    Whirl(f32, f32),
}

/// Where a light is laid: a bell by its middle and its reach, or a ring by its middle, its radius and its width.
enum Shape {
    Bell([f32; 3]),
    Ring([f32; 4]),
}

/// How the gas goes on by itself: see [`Gas::temper`].
#[derive(Clone, Copy)]
pub struct Temper {
    pub ink: f32,
    pub speed: f32,
    pub swirl: f32,
    pub lift: f32,
}

/// The parts [`Gas::at`] reads: 0 and 1 are the speed, from here the drift, and from here the ink.
pub const DRIFT: usize = 2;
pub const INK: usize = 4;

impl Gas {
    /// A still, dark gas on `wide` by `high` cells. Each side is made up to what the solver can halve: a multiple
    /// of 8 across and of 2 down, 32 at least.
    pub fn new(wide: usize, high: usize) -> Self {
        let grid = Grid::new(
            wide.clamp(32, 640).next_multiple_of(8),
            high.clamp(32, 400).next_multiple_of(2),
        );
        let fine = Size {
            wide: grid.size.wide * FINER,
            high: grid.size.high * FINER / 2,
        };
        let cells = grid.open.len();
        Gas {
            crew: Arc::new(hire()),
            air: Air::new(grid.size),
            steady: [vec![0.0; cells], vec![0.0; cells]],
            coming: [vec![0.0; cells], vec![0.0; cells]],
            ink: Light::new(grid.size),
            thick: Light::new(fine),
            dark: Dark::new(fine),
            sums: vec![0.0; cells],
            star: [vec![0.0; cells], vec![0.0; cells]],
            told: Vec::new(),
            laid: vec![0.0; cells],
            circles: Vec::new(),
            drains: Vec::new(),
            cools: 0.0,
            temper: Temper {
                ink: INK_LASTS,
                speed: SPEED_LASTS,
                swirl: SWIRL,
                lift: 0.0,
            },
            motes: Motes::new(),
            grid,
        }
    }

    /// How many cells the light's thickness lies on, across and down.
    pub fn fine_size(&self) -> (usize, usize) {
        (self.thick.size.wide, self.thick.size.high)
    }

    /// How many cells the flow, the drift and the light's colour lie on, across and down.
    pub fn size(&self) -> (usize, usize) {
        (self.grid.size.wide, self.grid.size.high)
    }

    /// Pushes the gas round (`x`, `y`), `reach` wide, by (`vx`, `vy`), and lights it by a colour.
    pub fn push(&mut self, x: f32, y: f32, vx: f32, vy: f32, reach: f32, color: [f32; 3]) {
        let by = By::Way(speed(vx) / self.grid.cell, speed(vy) / self.grid.cell);
        self.tell(Shape::Bell([x, y, reach]), by, color);
    }

    /// Blows the gas away from (`x`, `y`) on every side, hardest at `reach` / 2 from it.
    pub fn burst(&mut self, x: f32, y: f32, blow: f32, reach: f32) {
        let by = By::Outward(speed(blow) / self.grid.cell);
        self.tell(Shape::Bell([x, y, reach]), by, [0.0; 3]);
    }

    /// Draws the gas in towards (`x`, `y`) by `pull` and round it by `spin`, both in pixels a second.
    pub fn well(&mut self, x: f32, y: f32, pull: f32, spin: f32, reach: f32) {
        let by = By::Whirl(speed(pull) / self.grid.cell, speed(spin) / self.grid.cell);
        self.tell(Shape::Bell([x, y, reach]), by, [0.0; 3]);
    }

    /// Pushes the gas outward by `blow` along a ring round (`x`, `y`), and lights it by a colour: a shock's
    /// front. It is hardest `radius` from the middle, and nothing `width` nearer or further.
    pub fn ring(&mut self, x: f32, y: f32, radius: f32, width: f32, blow: f32, color: [f32; 3]) {
        let by = By::Outward(speed(blow) / self.grid.cell);
        self.tell(Shape::Ring([x, y, radius, width]), by, color);
    }

    /// Keeps a push for when the next step begins: all of them are laid at once then, since the threads share the rows and not the pushes.
    fn tell(&mut self, shape: Shape, by: By, color: [f32; 3]) {
        let color = light(color);
        self.told.push(Told { shape, by, color });
    }

    /// From now on: how long `ink` and `speed` last, in seconds (each falls to a third in that time), how much of
    /// the small swirls comes back, and how fast lit gas rises, in pixels a second each second for a light of 1.
    pub fn temper(&mut self, ink: f32, speed: f32, swirl: f32, lift: f32) {
        let sound = |value: f32, least: f32, most: f32, was: f32| {
            if value.is_finite() {
                value.clamp(least, most)
            } else {
                was
            }
        };
        self.temper = Temper {
            ink: sound(ink, 0.05, LONGEST_LASTS, self.temper.ink),
            speed: sound(speed, 0.05, LONGEST_LASTS, self.temper.speed),
            swirl: sound(swirl, 0.0, MOST_SWIRL, self.temper.swirl),
            lift: sound(lift, -MOST_LIFT, MOST_LIFT, self.temper.lift),
        };
    }

    /// Makes round bodies solid, each three floats (x, y, radius), in place of the ones before: the gas parts round them.
    pub fn bodies(&mut self, circles: &[f32]) {
        if circles == self.circles {
            return;
        }
        self.circles = circles.to_vec();
        self.grid.bodies(circles);
        self.air.meet(&self.grid);
        self.lay_drains();
    }

    /// Makes round drains, each four floats (x, y, reach, speed), in place of the ones before: the gas goes in over the rim
    /// of each at its speed, in pixels a second, comes after from all over the sky, and its light and motes are gone there.
    pub fn drains(&mut self, drains: &[f32]) {
        let (drains, _) = drains.as_chunks::<4>();
        self.drains = drains.iter().copied().map(Drain::new).collect();
        self.lay_drains();
    }

    fn lay_drains(&mut self) {
        self.air.drained.clear();
        for drain in &self.drains {
            drain.lay(&self.grid, &mut self.air.drained);
        }
    }

    /// The light of each colour that each drain swallowed in the last step: over a pixel of it, a second.
    pub fn drunk(&self) -> impl Iterator<Item = [f32; 3]> {
        self.drains.iter().map(|drain| drain.drunk)
    }

    /// From now on the gas's colour cools as it ages, `often` in a second to a third of the way (never for 0): what is
    /// yellow turns red, and all of it violet. It stays as bright.
    pub fn cool(&mut self, often: f32) {
        self.cools = if often.is_finite() {
            often.clamp(0.0, 20.0)
        } else {
            0.0
        };
    }

    /// Sets the star at (`x`, `y`), whose light the folds of the gas catch.
    pub fn star(&mut self, x: f32, y: f32) {
        let Size { wide, .. } = self.grid.size;
        let [across, down] = &mut self.star;
        for (c, (across, down)) in across.iter_mut().zip(down).enumerate() {
            let dx = ((c % wide) as f32 + 0.5) * self.grid.cell - x;
            let dy = ((c / wide) as f32 + 0.5) * self.grid.cell - y;
            let share = 1.0 / (dx.hypot(dy) + STAR_SOFT);
            (*across, *down) = (dx * share, dy * share);
        }
    }

    /// Throws motes: see [`Spray`].
    pub fn spray(&mut self, spray: &Spray) {
        self.motes.spray(spray);
    }

    /// Keeps `count` motes wandering the whole sky, each reborn elsewhere when it ages or leaves. They are
    /// dim until lit gas or fast gas is round them.
    pub fn wander(&mut self, count: usize) {
        self.motes.wander(count);
    }

    /// Learns how much of a mote's light shows, in percent, in each of `wide` by `high` squares `cell` pixels
    /// across from the top left (all of it beyond them), and the `floor` under which motes fade out.
    pub fn shade(&mut self, percent: Vec<u8>, wide: usize, high: usize, cell: f32, floor: f32) {
        self.motes.shade(percent, wide, high, cell, floor);
    }

    /// Lets `seconds` pass, at most [`LONGEST_STEP`].
    pub fn step(&mut self, seconds: f32) {
        let crew = Arc::clone(&self.crew);
        crew.install(|| self.go_on(seconds));
    }

    fn go_on(&mut self, seconds: f32) {
        let dt = if seconds.is_finite() {
            seconds.clamp(0.0, LONGEST_STEP)
        } else {
            return;
        };
        self.lay(dt);
        self.carry(dt);
    }

    /// Lays the pushes it was told of on the flow, and their lights on the colour, and lets lit gas rise. How thick those lie is kept for the carrying to
    /// lay: it goes over every fine cell anyway, and a light's bell is smooth enough to be told on the flow's.
    /// A step begins with it; the tests call it to see a push as it was told.
    pub fn lay(&mut self, dt: f32) {
        let Size { wide, high } = self.grid.size;
        let (grid, told) = (&self.grid, &self.told);
        let lift = -self.temper.lift / grid.cell * dt;
        let cooled = 1.0 - (-dt * self.cools).exp();
        let bands = Rows::shared(high)
            .zip(Rows::split(high, wide, &mut self.air.flow.u))
            .zip(Rows::split(high, wide, &mut self.air.flow.v))
            .zip(Rows::split(high, wide, &mut self.ink.held))
            .zip(Rows::split(high, wide, &mut self.laid));
        crew(bands, |((((rows, u), v), ink), laid)| {
            laid.fill(0.0);
            let mut room = Room::new(wide);
            for Told { shape, by, color } in told {
                let lay = |piece: Piece| {
                    match *by {
                        By::Way(across, down) if across == 0.0 && down == 0.0 => {}
                        By::Way(across, down) => shove(u, v, &piece, |_, _| (across, down)),
                        By::Outward(blow) => shove(u, v, &piece, |dx, dy| {
                            let near = inverse_root(fused(dx, dx, dy * dy).max(1e-6)) * blow;
                            (dx * near, dy * near)
                        }),
                        By::Whirl(pull, spin) => shove(u, v, &piece, |dx, dy| {
                            let near = inverse_root(fused(dx, dx, dy * dy).max(1.0));
                            (
                                (-dx * pull - dy * spin) * near,
                                (-dy * pull + dx * spin) * near,
                            )
                        }),
                    }
                    if let Some(color) = color {
                        shine(&mut ink[piece.at..], &mut laid[piece.at..], &piece, *color);
                    }
                };
                match *shape {
                    Shape::Bell(bell) => grid.bell(rows, &mut room, bell, lay),
                    Shape::Ring(ring) => grid.ring(rows, &mut room, ring, lay),
                }
            }
            if cooled > 0.0 {
                for ink in ink.iter_mut() {
                    *ink = cooler(ink.four(), cooled).into();
                }
            }
            if lift != 0.0 {
                for (v, ink) in v.iter_mut().zip(&*ink) {
                    let [red, green, blue, _] = ink.four().floats();
                    *v = fused(lift, red + green + blue, *v);
                }
            }
        });
        self.told.clear();
    }

    /// Carries the light and lets it fade, and meanwhile works out the next flow, which one thread is as long at as the rest are at the light.
    fn carry(&mut self, dt: f32) {
        let [u, v] = &self.steady;
        self.dark.reach(u, v, self.grid.size, dt);
        let stream = Stream {
            u,
            v,
            size: self.grid.size,
            laid: &self.laid,
            reached: &self.dark.reached,
            dt,
        };
        let keeps = Four::all((-dt / self.temper.ink).exp());
        let limits = |most: f32| Limits {
            keeps,
            most: Four::all(most),
        };
        rayon::join(
            || {
                self.air
                    .go_on(&self.grid, &self.temper, dt, &mut self.coming);
                self.motes
                    .step(dt, &self.grid, &self.air.flow.held, &self.drains);
            },
            || {
                self.thick.carry(&stream, limits(1.0));
                self.ink.carry(&stream, limits(MOST_INK));
            },
        );
        std::mem::swap(&mut self.steady, &mut self.coming);
        for drain in &mut self.drains {
            drain.drink(dt, self.grid.cell, &mut self.ink, &mut self.thick);
        }
        self.mend_foot();
        self.dark.look(&self.thick.held);
    }

    /// Makes up the last rows of the thickness from the colour, which goes on below them: what flows up out of there is lit.
    fn mend_foot(&mut self) {
        let Size { wide, .. } = self.grid.size;
        let high = self.thick.size.high;
        let from = (high - FOOT) / FINER - 1;
        for c in from * wide..(high / FINER + 1) * wide {
            let [red, green, blue, _] = self.ink.held[c].four().floats();
            self.sums[c] = (red + green + blue) * (1.0 / MOST_THICK);
        }
        let mut room = vec![0.0; wide + 2];
        for y in high - FOOT..high {
            self.thick.make_up(y, &self.sums, self.grid.size, &mut room);
        }
    }

    /// Writes the state as the GPU keeps it, row by row from the top: each cell's `drift` in design pixels as two half
    /// floats, its `ink` as the square root of its colour in ten bits a channel, for each cell of the thickness its
    /// `folds` (see [`pack::folds`]), and the `motes` that show, [`crate::MOTE_WORDS`] each. Returns how many motes it wrote.
    pub fn pack(
        &self,
        drift: &mut [u32],
        speed: &mut [u32],
        ink: &mut [u32],
        folds: &mut [u8],
        motes: &mut [u32],
    ) -> usize {
        let Size { wide, high } = self.thick.size;
        let mut shown = 0;
        self.crew.install(|| {
            rayon::scope(|scope| {
                scope.spawn(|_| {
                    if folds.len() >= wide * high {
                        let bands = Rows::shared(high).zip(Rows::split(high, wide, folds));
                        crew(bands, |(rows, folds)| {
                            pack::folds(
                                &self.thick,
                                &self.dark,
                                &self.star,
                                self.grid.size,
                                rows,
                                folds,
                            );
                        });
                    }
                });
                scope.spawn(|_| pack::ink(&self.ink.held, ink));
                scope.spawn(|_| {
                    pack::drift(&self.air.flow.held, self.grid.cell, drift);
                    pack::speed(&self.air.flow, &self.grid, speed);
                });
                scope.spawn(|_| shown = self.motes.pack(&self.grid, &self.ink.held, motes));
            });
        });
        shown
    }

    /// How thick the light lies at (`x`, `y`), in the upper half of the design. For the tests.
    pub fn thick_at(&self, x: f32, y: f32) -> f32 {
        let fine = self.grid.per_pixel * FINER as f32;
        let (x, y) = (x * fine, y * fine);
        self.thick.held[y as usize * self.thick.size.wide + x as usize].float() * MOST_THICK
    }

    /// What the cell at (`x`, `y`) holds: `part` 0 and 1 its speed in pixels a second, [`DRIFT`] on its drift in pixels, [`INK`] on its light. For the tests.
    pub fn at(&self, x: f32, y: f32, part: usize) -> f32 {
        let grid = &self.grid;
        let Size { wide, high } = grid.size;
        let c = ((y / grid.cell) as usize).min(high - 1) * wide
            + ((x / grid.cell) as usize).min(wide - 1);
        match part {
            0 => self.air.flow.u[c] * grid.cell,
            1 => self.air.flow.v[c] * grid.cell,
            2 | 3 => self.air.flow.held[c].floats()[part] * grid.cell,
            _ => self.ink.held[c].four().floats()[part - INK],
        }
    }

    /// How far the flow is from keeping its volume, the mean over the cells: 0 would be perfect. For the tests.
    pub fn leak(&self) -> f32 {
        self.air.leak(self.grid.size)
    }
}

/// Pushes a row's piece of a shape by what `by` makes of how far off each cell lies.
#[inline(always)]
fn shove(u: &mut [f32], v: &mut [f32], piece: &Piece, by: impl Fn(f32, f32) -> (f32, f32)) {
    let count = piece.shares.len();
    let (u, v) = (&mut u[piece.at..][..count], &mut v[piece.at..][..count]);
    for i in 0..count {
        let (du, dv) = by(piece.dx + i as i32 as f32, piece.dy);
        u[i] = fused(du, piece.shares[i], u[i]);
        v[i] = fused(dv, piece.shares[i], v[i]);
    }
}

/// Lights the cells of a row's piece of a shape by its `color`, and adds how thick that lies to what is `laid`.
#[inline(always)]
fn shine(ink: &mut [Half], laid: &mut [f32], piece: &Piece, color: Four) {
    let [red, green, blue, _] = color.floats();
    let thick = (red + green + blue) * (1.0 / MOST_THICK);
    for ((ink, laid), share) in ink.iter_mut().zip(laid).zip(piece.shares) {
        *ink = ink.four().and(color, Four::all(*share)).into();
        *laid = fused(thick, *share, *laid);
    }
}

/// A colour gone `share` of the way to violet, as bright as it was. Green goes twice as fast as red, so gold turns to rose on the way.
#[inline(always)]
fn cooler(color: Four, share: f32) -> Four {
    let [red, green, blue, _] = color.floats();
    let from_green = (green - 0.15 * blue) * share;
    let from_red = (red - 0.25 * blue) * 0.6 * share;
    Four::new([
        red + 0.2 * from_green - from_red,
        green - from_green,
        blue + 0.8 * from_green + from_red,
        0.0,
    ])
}

/// A push's speed, kept to what a float can add up a whole step long.
fn speed(asked: f32) -> f32 {
    if asked.is_finite() {
        asked.clamp(-1e6, 1e6)
    } else {
        0.0
    }
}

/// A light to add, or none when it adds nothing.
fn light(color: [f32; 3]) -> Option<Four> {
    let [red, green, blue] = color.map(|c| {
        if c.is_finite() {
            c.clamp(0.0, 1e3)
        } else {
            0.0
        }
    });
    (red + green + blue > 0.0).then(|| Four::new([red, green, blue, 0.0]))
}

/// The longest step, in seconds: a stall is let go rather than made up for.
pub const LONGEST_STEP: f32 = 0.11;

/// How much of the small swirls comes back.
const SWIRL: f32 = 5.0;
const MOST_SWIRL: f32 = 40.0;

/// The hardest lit gas can be told to rise or sink, in pixels a second each second.
const MOST_LIFT: f32 = 4_000.0;

/// How long a push and a light last, in seconds: each falls to a third in that time.
const SPEED_LASTS: f32 = 3.2;
const INK_LASTS: f32 = 3.4;

/// The longest a light or a push can be told to last, in seconds. The light is kept in half floats, which
/// would round a slower fade away and never go dark.
const LONGEST_LASTS: f32 = 20.0;

/// The most light a cell holds in each colour.
pub const MOST_INK: f32 = 1.5;

/// The thickest the light lies.
pub const MOST_THICK: f32 = 3.0;

/// How many of the thickness's last rows are made up from the colour.
const FOOT: usize = 8;

/// How near the star, in pixels, its light no longer comes from one side.
const STAR_SOFT: f32 = 40.0;
