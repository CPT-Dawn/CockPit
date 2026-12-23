//! The motes ride the gas, light up where it is lit or fast, and keep off the words.

use cockpit_gas::{Gas, MOST_MOTES, MOTE_WORDS, Spray};

const STEP: f32 = 1.0 / 60.0;

/// A mote as the GPU gets it.
#[derive(Debug, PartialEq)]
struct Shown {
    x: f32,
    y: f32,
    dx: f32,
    dy: f32,
    size: f32,
    color: [u8; 4],
}

impl Shown {
    fn light(&self) -> u32 {
        self.color[..3].iter().map(|&c| u32::from(c)).sum()
    }
}

fn gas() -> Gas {
    Gas::new(64, 40)
}

fn shown(gas: &Gas) -> Vec<Shown> {
    let mut motes = vec![0; MOST_MOTES * MOTE_WORDS];
    let count = gas.pack(&mut [], &mut [], &mut [], &mut [], &mut motes);
    let float = f32::from_bits;
    motes
        .as_chunks::<MOTE_WORDS>()
        .0
        .iter()
        .take(count)
        .map(|m| Shown {
            x: float(m[0]),
            y: float(m[1]),
            dx: float(m[2]),
            dy: float(m[3]),
            size: float(m[4]),
            color: m[5].to_ne_bytes(),
        })
        .collect()
}

const SPRAY: Spray = Spray {
    x: 640.0,
    y: 400.0,
    vx: 600.0,
    vy: 0.0,
    spread: 150.0,
    count: 50,
    life: 1.0,
    size: 2.0,
    color: [1.0, 0.5, 0.2],
};

fn run(gas: &mut Gas, seconds: f32) {
    for _ in 0..(seconds / STEP) as usize {
        gas.step(STEP);
    }
}

#[test]
fn a_spray_flies_its_way_and_then_goes_out() {
    let mut gas = gas();
    gas.spray(&SPRAY);
    run(&mut gas, 0.2);
    let motes = shown(&gas);
    assert_eq!(motes.len(), 50);
    assert!(
        motes
            .iter()
            .all(|m| m.x > 660.0 && m.dx > 3.0 && m.dy.abs() < m.dx),
        "all fly right: {motes:?}"
    );
    assert!(
        motes.iter().any(|m| m.y > 405.0) && motes.iter().any(|m| m.y < 395.0),
        "and fan"
    );
    assert!(
        motes
            .iter()
            .all(|m| m.color[0] > m.color[1] && m.color[1] > m.color[2]),
        "in the spray's colour"
    );
    run(&mut gas, 1.3);
    assert_eq!(shown(&gas), []);
}

#[test]
fn the_same_spray_flies_the_same_every_time() {
    let thrown = || {
        let mut gas = gas();
        gas.wander(100);
        gas.spray(&SPRAY);
        run(&mut gas, 0.3);
        shown(&gas)
    };
    assert_eq!(thrown(), thrown());
}

#[test]
fn a_streak_is_the_way_of_a_thirtieth_of_a_second() {
    let mut gas = gas();
    gas.spray(&Spray { count: 1, ..SPRAY });
    run(&mut gas, 0.2);
    let before = shown(&gas).remove(0);
    run(&mut gas, 2.1 * STEP);
    let after = shown(&gas).remove(0);
    let went = after.x - before.x;
    assert!(
        (went - after.dx).abs() < went * 0.15,
        "it went {went} and shows {}",
        after.dx
    );
}

#[test]
fn there_are_never_too_many() {
    let mut gas = gas();
    gas.wander(2_000);
    for _ in 0..10 {
        gas.spray(&Spray {
            count: 1_000_000,
            ..SPRAY
        });
    }
    gas.push(640.0, 400.0, 0.0, 0.0, 2_000.0, [1.0; 3]);
    run(&mut gas, 0.2);
    let many = shown(&gas).len();
    assert!((2_800..=MOST_MOTES).contains(&many), "{many} show");
    gas.wander(1_000_000);
    gas.spray(&SPRAY);
    gas.wander(0);
    gas.step(STEP);
    assert_eq!(shown(&gas), []);
}

#[test]
fn wandering_motes_are_dim_till_the_gas_lights_them() {
    let mut gas = gas();
    gas.wander(2_000);
    run(&mut gas, 0.5);
    let dim = shown(&gas);
    assert!(dim.iter().all(|m| m.light() < 60), "dim in still, dark gas");
    gas.push(300.0, 400.0, 0.0, 0.0, 120.0, [1.2, 0.0, 0.0]);
    gas.push(900.0, 400.0, 1_500.0, 0.0, 120.0, [0.0; 3]);
    run(&mut gas, 0.2);
    let motes = shown(&gas);
    let near = |x: f32| {
        motes
            .iter()
            .filter(move |m| (m.x - x).hypot(m.y - 400.0) < 50.0)
    };
    assert!(
        near(300.0)
            .filter(|m| m.color[0] > 80 && m.color[0] > 2 * m.color[1])
            .count()
            > 3,
        "red in the red gas"
    );
    assert!(
        near(940.0).any(|m| m.light() > 150),
        "bright in the fast gas"
    );
}

#[test]
fn wandering_motes_fill_the_whole_sky_and_keep_it_full() {
    let mut gas = gas();
    gas.wander(1_000);
    for seconds in [0.5, 20.0] {
        for _ in 0..(seconds / 0.05) as usize {
            gas.push(640.0, 400.0, 0.0, 0.0, 3_000.0, [0.1; 3]);
            gas.step(0.05);
        }
        let motes = shown(&gas);
        assert!(motes.len() > 900, "{} show", motes.len());
        for side in [|m: &Shown| m.x < 640.0, |m: &Shown| m.y < 400.0] {
            let share = motes.iter().filter(|m| side(m)).count() as f32 / motes.len() as f32;
            assert!((0.35..0.65).contains(&share), "{share} on one side");
        }
    }
}

#[test]
fn motes_keep_their_light_off_words_and_the_floor() {
    let mut gas = gas();
    // Words stand on the left half, and the floor is at 500.
    let percent = (0..128 * 80)
        .map(|c| if c % 128 < 64 { 0 } else { 100 })
        .collect();
    gas.shade(percent, 128, 80, 10.0, 500.0);
    gas.wander(MOST_MOTES);
    // A wind blows them down past it.
    gas.push(640.0, 400.0, 0.0, 300.0, 3_000.0, [1.0; 3]);
    run(&mut gas, 0.3);
    let motes = shown(&gas);
    assert!(motes.len() > 1_000);
    assert!(motes.iter().all(|m| m.x >= 640.0 && m.y < 530.0));
    let mean = |from: f32, to: f32| {
        let some: Vec<u32> = motes
            .iter()
            .filter(|m| (from..to).contains(&m.y))
            .map(Shown::light)
            .collect();
        some.iter().sum::<u32>() / some.len() as u32
    };
    assert!(
        mean(515.0, 530.0) * 2 < mean(400.0, 500.0),
        "they fade out under the floor"
    );
}

#[test]
fn no_mote_flies_through_a_body_or_into_nonsense() {
    let mut gas = gas();
    gas.bodies(&[800.0, 400.0, 60.0]);
    gas.spray(&Spray {
        spread: 30.0,
        count: 200,
        ..SPRAY
    });
    for bad in [f32::NAN, f32::INFINITY] {
        gas.spray(&Spray { x: bad, ..SPRAY });
        gas.spray(&Spray { vx: bad, ..SPRAY });
        gas.spray(&Spray { life: bad, ..SPRAY });
        gas.spray(&Spray {
            color: [bad; 3],
            count: 1,
            ..SPRAY
        });
    }
    for _ in 0..60 {
        gas.push(700.0, 400.0, 90_000.0, 9_000.0, 60.0, [0.0; 3]);
        gas.step(STEP);
        for m in shown(&gas) {
            assert!(
                (m.x - 800.0).hypot(m.y - 400.0) > 40.0 || m.dx.hypot(m.dy) > 20.0,
                "one is in the body: {m:?}"
            );
            assert!(
                m.dx.hypot(m.dy) < 65.0 && m.x.is_finite() && m.y.is_finite(),
                "{m:?}"
            );
        }
    }
}
