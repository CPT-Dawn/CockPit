//! Motes: specks that ride the gas a little late, some thrown and some always there.

use crate::drain::Drain;
use crate::gas::MOST_INK;
use crate::grid::{Grid, Size};
use crate::lanes::{Four, Half, fetch};

/// One speck.
#[derive(Clone, Copy, Default)]
struct Mote {
    x: f32,
    y: f32,
    vx: f32,
    vy: f32,
    /// How long it has been, in seconds, and the share of its life that a second is.
    age: f32,
    pace: f32,
    /// How quickly the gas takes it along: the share of the gas's speed it gains in a second, at most, as a rate.
    grip: f32,
    size: f32,
    /// Its own light, thrown motes only: a resident takes the gas's.
    color: [f32; 3],
}

/// A throw of motes from one place.
#[derive(Clone, Copy, Debug)]
pub struct Spray {
    pub x: f32,
    pub y: f32,
    /// Which way and how fast, in pixels a second.
    pub vx: f32,
    pub vy: f32,
    /// How far each strays from that, in pixels a second any way: as much as they are thrown at, and some hang back.
    pub spread: f32,
    pub count: usize,
    /// How long they last, in seconds, and how big they are, in pixels from the middle to the edge.
    pub life: f32,
    pub size: f32,
    pub color: [f32; 3],
}

/// All the motes: the residents first, then the thrown ones in the order there was room for them.
pub struct Motes {
    residents: Vec<Mote>,
    thrown: Vec<Mote>,
    /// Which thrown mote makes way next when there is no room.
    oldest: usize,
    chance: Chance,
    shade: Shade,
}

/// How much light the words leave the motes.
struct Shade {
    percent: Vec<u8>,
    wide: usize,
    high: usize,
    /// How many of its squares a pixel is across.
    per_pixel: f32,
    floor: f32,
}

/// Random numbers, the same ones every time the app starts.
struct Chance(u32);

impl Chance {
    /// The next one, 0 to 1.
    fn next(&mut self) -> f32 {
        // Marsaglia's xorshift.
        self.0 ^= self.0 << 13;
        self.0 ^= self.0 >> 17;
        self.0 ^= self.0 << 5;
        (self.0 >> 8) as f32 / 16_777_216.0
    }

    fn between(&mut self, low: f32, high: f32) -> f32 {
        low + (high - low) * self.next()
    }
}

impl Motes {
    pub fn new() -> Self {
        Motes {
            residents: Vec::new(),
            thrown: Vec::new(),
            oldest: 0,
            chance: Chance(0x9e37_79b9),
            shade: Shade {
                percent: Vec::new(),
                wide: 0,
                high: 0,
                per_pixel: 1.0,
                floor: FOOT,
            },
        }
    }

    pub fn wander(&mut self, count: usize) {
        let count = count.min(MOST_MOTES);
        self.residents.truncate(count);
        while self.residents.len() < count {
            let mut mote = self.born();
            // The first ones are of every age, or they would all go at once.
            mote.age = self.chance.next() / mote.pace;
            self.residents.push(mote);
        }
        self.thrown.truncate(MOST_MOTES - count);
        self.oldest = 0;
    }

    /// A new resident, somewhere in the sky.
    fn born(&mut self) -> Mote {
        let foot = self.shade.floor.clamp(1.0, FOOT);
        Mote {
            x: self.chance.next() * SIDE,
            y: self.chance.next() * foot,
            pace: 1.0 / self.chance.between(6.0, 15.0),
            grip: self.chance.between(9.0, 22.0),
            size: self.chance.between(1.0, 2.1),
            ..Mote::default()
        }
    }

    pub fn spray(&mut self, spray: &Spray) {
        let sound = [
            spray.x,
            spray.y,
            spray.vx,
            spray.vy,
            spray.spread,
            spray.life,
            spray.size,
        ]
        .iter()
        .all(|x| x.is_finite());
        let room = MOST_MOTES - self.residents.len();
        if !sound || room == 0 {
            return;
        }
        let most = |speed: f32| speed.clamp(-MOST_THROW, MOST_THROW);
        let (vx, vy) = (most(spray.vx), most(spray.vy));
        for _ in 0..spray.count.min(room) {
            let fast = self.chance.between(0.6, 1.15);
            let turn = self.chance.between(0.0, std::f32::consts::TAU);
            // The root spreads them evenly over the round of ways they may stray.
            let stray = most(spray.spread) * self.chance.between(0.0, 1.0).sqrt();
            let mote = Mote {
                x: spray.x,
                y: spray.y,
                vx: vx * fast + turn.cos() * stray,
                vy: vy * fast + turn.sin() * stray,
                age: 0.0,
                pace: 1.0 / (spray.life * self.chance.between(0.6, 1.3)).max(0.03),
                grip: self.chance.between(2.0, 5.0),
                size: spray.size.clamp(0.3, 12.0) * self.chance.between(0.7, 1.3),
                color: spray.color.map(|c| {
                    if c.is_finite() {
                        c.clamp(0.0, 4.0)
                    } else {
                        0.0
                    }
                }),
            };
            if self.thrown.len() < room {
                self.thrown.push(mote);
            } else {
                self.oldest = (self.oldest + 1) % room;
                self.thrown[self.oldest] = mote;
            }
        }
    }

    pub fn shade(&mut self, percent: Vec<u8>, wide: usize, high: usize, cell: f32, floor: f32) {
        if percent.len() < wide * high || cell.is_nan() || cell <= 0.0 || !floor.is_finite() {
            return;
        }
        self.shade = Shade {
            percent,
            wide,
            high,
            per_pixel: 1.0 / cell,
            floor,
        };
    }

    /// Lets each mote go on for `dt` seconds, drawn along by the `flow` on its `grid`, until one of the `drains` has it.
    pub fn step(&mut self, dt: f32, grid: &Grid, flow: &[Four], drains: &[Drain]) {
        let goes_on = |mote: &mut Mote, foot: f32| {
            mote.goes_on(dt, foot, grid, flow)
                && !drains.iter().any(|drain| drain.takes(mote.x, mote.y))
        };
        // What sinks past the last of the light is as good as gone.
        let foot = self.shade.floor + FADES;
        for i in 0..self.residents.len() {
            if let Some(next) = self.residents.get(i + AHEAD) {
                next.fetch(grid, flow);
            }
            if !goes_on(&mut self.residents[i], foot) {
                self.residents[i] = self.born();
            }
        }
        self.thrown.retain_mut(|mote| goes_on(mote, foot));
    }

    /// Writes each mote that shows, and returns how many did: its place, its way over the last thirtieth of a
    /// second and its size in design pixels, all floats, then its colour in four bytes, its light worked in.
    pub fn pack(&self, light: &Grid, ink: &[Half], to: &mut [u32]) -> usize {
        let mut records = to.as_chunks_mut::<MOTE_WORDS>().0.iter_mut();
        let mut count = 0;
        let own = self.residents.iter().enumerate().map(|(i, mote)| {
            if let Some(next) = self.residents.get(i + AHEAD) {
                next.fetch(light, ink);
            }
            (mote, mote.gas_light(light, ink, mote.speed()))
        });
        let thrown = self.thrown.iter().map(|mote| (mote, mote.color));
        for (mote, color) in own.chain(thrown) {
            let (dx, dy) = mote.streak(mote.speed());
            let shows = mote.glow()
                * self
                    .shade
                    .at(mote.x, mote.y)
                    .min(self.shade.at(mote.x - dx, mote.y - dy));
            let [red, green, blue] = color.map(|c| (c * shows).clamp(0.0, 1.0) * 255.0);
            if red.max(green).max(blue) < 1.0 {
                continue;
            }
            let Some(record) = records.next() else { break };
            *record = [
                mote.x.to_bits(),
                mote.y.to_bits(),
                dx.to_bits(),
                dy.to_bits(),
                mote.size.to_bits(),
                u32::from_ne_bytes([red as u8, green as u8, blue as u8, 255]),
            ];
            count += 1;
        }
        count
    }
}

impl Mote {
    /// Has the memory bring what is round this mote's place, so it is there when its turn comes: the
    /// motes lie all over the sky, and waiting for each place in turn took most of their time.
    fn fetch<T>(&self, grid: &Grid, of: &[T]) {
        let (x, y) = (self.x * grid.per_pixel - 0.5, self.y * grid.per_pixel - 0.5);
        let c =
            (y as usize).min(grid.size.high) * grid.size.wide + (x as usize).min(grid.size.wide);
        fetch(of, c);
        fetch(of, c + grid.size.wide);
    }

    /// Goes on for `dt` seconds; false when it is over, has left the sky, `foot` below, or has met a body.
    #[inline(always)]
    fn goes_on(&mut self, dt: f32, foot: f32, grid: &Grid, flow: &[Four]) -> bool {
        self.age += dt;
        if self.age * self.pace >= 1.0 || self.y > foot {
            return false;
        }
        let Some(place) = Place::of(self.x, self.y, grid) else {
            return false;
        };
        if grid.open[place.near] == 0.0 {
            return false;
        }
        let [along, down, ..] = place.blend(flow).floats();
        let takes = self.grip * dt / (1.0 + self.grip * dt);
        self.vx += (along * grid.cell - self.vx) * takes;
        self.vy += (down * grid.cell - self.vy) * takes;
        self.x += self.vx * dt;
        self.y += self.vy * dt;
        true
    }

    fn speed(&self) -> f32 {
        (self.vx * self.vx + self.vy * self.vy).sqrt()
    }

    /// Its way over the last thirtieth of a second, kept short enough to stay a mote.
    fn streak(&self, speed: f32) -> (f32, f32) {
        let cut = if speed * STREAK > LONGEST_STREAK {
            LONGEST_STREAK / speed
        } else {
            STREAK
        };
        (self.vx * cut, self.vy * cut)
    }

    /// How much of its light its age leaves it: it comes up quickly and goes slowly.
    fn glow(&self) -> f32 {
        let left = 1.0 - self.age * self.pace;
        (self.age * 8.0).min(1.0) * (left * 2.5).clamp(0.0, 1.0)
    }

    /// A resident's light: the gas's own where it is, and a share of its speed.
    fn gas_light(&self, light: &Grid, ink: &[Half], speed: f32) -> [f32; 3] {
        let fast = (speed * (1.0 / FAST)).min(1.0);
        let pale = DIM + SPEED_SHOWS * fast * fast;
        let lit = Place::of(self.x, self.y, light).map_or([0.0; 3], |place| {
            let [red, green, blue, _] = place.blend(ink).floats();
            [red, green, blue]
        });
        let lit = lit.map(|c| c * (INK_SHOWS / MOST_INK));
        [pale * 0.75 + lit[0], pale * 0.92 + lit[1], pale + lit[2]]
    }
}

/// A place among the cells: the cell up and left of it, how far past that one's middle it lies, and the nearest cell.
struct Place {
    cell: usize,
    wide: usize,
    across: f32,
    down: f32,
    near: usize,
}

impl Place {
    /// None when it is outside the sky.
    #[inline(always)]
    fn of(x: f32, y: f32, grid: &Grid) -> Option<Place> {
        let (x, y) = (x * grid.per_pixel, y * grid.per_pixel);
        let Size { wide, high } = grid.size;
        if !(x >= 0.0 && y >= 0.0 && x < wide as f32 && y < high as f32) {
            return None;
        }
        let near = y as usize * wide + x as usize;
        let (x, y) = (
            (x - 0.5).clamp(0.0, wide as f32 - 1.001),
            (y - 0.5).clamp(0.0, high as f32 - 1.001),
        );
        let (left, top) = (x as usize, y as usize);
        Some(Place {
            cell: top * wide + left,
            wide,
            across: x - left as f32,
            down: y - top as f32,
            near,
        })
    }

    fn blend<T: Copy + Into<Four>>(&self, of: &[T]) -> Four {
        let four = |c: usize| -> Four { of[c].into() };
        let c = self.cell;
        let upper = four(c).toward(four(c + 1), self.across);
        let lower = four(c + self.wide).toward(four(c + self.wide + 1), self.across);
        upper.toward(lower, self.down)
    }
}

impl Shade {
    /// How much of the light shows at (`x`, `y`), 0 to 1.
    fn at(&self, x: f32, y: f32) -> f32 {
        let above = 1.0 - ((y - self.floor) * (1.0 / FADES)).clamp(0.0, 1.0);
        let (ix, iy) = ((x * self.per_pixel) as usize, (y * self.per_pixel) as usize);
        let words = if ix < self.wide && iy < self.high {
            f32::from(self.percent[iy * self.wide + ix]) * 0.01
        } else {
            1.0
        };
        above * words
    }
}

/// The most motes there are at once, residents included, and how many 32 bit words one packs into.
pub const MOST_MOTES: usize = 3_000;
pub const MOTE_WORDS: usize = 6;

/// How many motes ahead the memory is asked for what they need.
const AHEAD: usize = 6;

/// The sky's width and height, in design pixels.
const SIDE: f32 = 1280.0;
const FOOT: f32 = 800.0;

/// How far under the floor the last light goes, in pixels.
const FADES: f32 = 30.0;

/// A streak is a mote's way over this many seconds, and at most this many pixels.
const STREAK: f32 = 1.0 / 30.0;
const LONGEST_STREAK: f32 = 64.0;

/// The fastest a mote is thrown, in pixels a second.
const MOST_THROW: f32 = 4_000.0;

/// What a resident shows: a little by itself, more at this many pixels a second, and the gas's light.
const DIM: f32 = 0.05;
const SPEED_SHOWS: f32 = 0.55;
const FAST: f32 = 700.0;
const INK_SHOWS: f32 = 1.6;
