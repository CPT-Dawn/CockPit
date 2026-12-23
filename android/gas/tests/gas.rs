//! The gas behaves as one: it moves where it is pushed, keeps its volume, parts round a body and settles.

use cockpit_gas::{DRIFT, Gas, INK, MOST_INK};

/// The size the app runs, and a frame's step.
const WIDE: usize = 256;
const HIGH: usize = 160;
const STEP: f32 = 1.0 / 60.0;
const DARK: [f32; 3] = [0.0; 3];

fn gas() -> Gas {
    Gas::new(WIDE, HIGH)
}

fn run(gas: &mut Gas, seconds: f32) {
    for _ in 0..(seconds / STEP) as usize {
        gas.step(STEP);
    }
}

fn speed(gas: &Gas, x: f32, y: f32) -> f32 {
    gas.at(x, y, 0).hypot(gas.at(x, y, 1))
}

#[test]
fn a_push_carries_light_and_clouds_along() {
    let mut gas = gas();
    gas.push(300.0, 400.0, 900.0, 0.0, 60.0, [1.0, 0.0, 0.0]);
    run(&mut gas, 0.6);
    let (ahead, behind) = (gas.at(400.0, 400.0, INK), gas.at(200.0, 400.0, INK));
    assert!(
        ahead > behind * 3.0,
        "the light has moved right: {ahead} against {behind}"
    );
    assert!(
        gas.at(380.0, 400.0, DRIFT) < -20.0,
        "the clouds come from the left"
    );
}

#[test]
fn it_keeps_its_volume() {
    let mut gas = gas();
    gas.push(640.0, 400.0, 600.0, 300.0, 80.0, DARK);
    gas.step(STEP);
    let crowded = gas.leak();
    run(&mut gas, 0.5);
    assert!(gas.leak() < 0.05, "from {crowded} to {}", gas.leak());
}

#[test]
fn a_push_swirls_back_round_both_sides() {
    let mut gas = gas();
    gas.push(640.0, 400.0, 900.0, 0.0, 60.0, DARK);
    run(&mut gas, 0.2);
    assert!(gas.at(640.0, 400.0, 0) > 100.0, "forward in the middle");
    assert!(gas.at(640.0, 280.0, 0) < 0.0, "back above it");
    assert!(gas.at(640.0, 520.0, 0) < 0.0, "back below it");
}

#[test]
fn it_parts_round_a_body() {
    let mut gas = gas();
    gas.bodies(&[640.0, 400.0, 60.0]);
    for _ in 0..120 {
        gas.push(480.0, 400.0, 30.0, 0.0, 60.0, DARK);
        gas.step(STEP);
    }
    assert!(speed(&gas, 640.0, 400.0) < 1.0, "nothing moves inside it");
    assert!(gas.at(590.0, 335.0, 1) < 0.0, "it goes up over it");
    assert!(gas.at(590.0, 465.0, 1) > 0.0, "and down under it");
}

#[test]
fn a_burst_blows_out_on_every_side() {
    let mut gas = gas();
    gas.burst(640.0, 400.0, 900.0, 120.0);
    gas.lay(0.0);
    assert!(gas.at(720.0, 400.0, 0) > 0.0 && gas.at(560.0, 400.0, 0) < 0.0);
    assert!(gas.at(640.0, 480.0, 1) > 0.0 && gas.at(640.0, 320.0, 1) < 0.0);
}

#[test]
fn a_well_draws_in_and_round() {
    let mut gas = gas();
    gas.well(640.0, 400.0, 300.0, 500.0, 120.0);
    gas.lay(0.0);
    assert!(gas.at(700.0, 400.0, 0) < 0.0, "in from the right");
    assert!(
        gas.at(700.0, 400.0, 1) > 0.0,
        "and round, down on the right"
    );
    assert!(gas.at(580.0, 400.0, 1) < 0.0, "up on the left");
}

#[test]
fn a_ring_blows_out_and_lights_along_its_line_alone() {
    let mut gas = gas();
    gas.ring(640.0, 400.0, 200.0, 40.0, 800.0, [0.0, 0.5, 0.0]);
    gas.lay(0.0);
    for (x, y, part, way) in [
        (840.0, 400.0, 0, 1.0),
        (440.0, 400.0, 0, -1.0),
        (640.0, 600.0, 1, 1.0),
        (640.0, 200.0, 1, -1.0),
    ] {
        assert!(
            gas.at(x, y, part) * way > 700.0,
            "out at {x}, {y}: {}",
            gas.at(x, y, part)
        );
    }
    let off = [
        (640.0, 400.0),
        (740.0, 400.0),
        (900.0, 400.0),
        (640.0, 270.0),
    ];
    for (x, y) in off {
        assert_eq!(speed(&gas, x, y), 0.0, "still at {x}, {y}");
    }
    for (x, y) in [
        (840.0, 400.0),
        (440.0, 400.0),
        (640.0, 600.0),
        (640.0, 200.0),
    ] {
        assert!(gas.at(x, y, INK + 1) > 0.4, "lit at {x}, {y}");
    }
    for (x, y) in off {
        assert_eq!(gas.at(x, y, INK + 1), 0.0, "dark at {x}, {y}");
    }
}

#[test]
fn a_ring_may_be_small_or_reach_past_every_edge() {
    let mut gas = gas();
    for (x, y, radius, width) in [
        (640.0, 400.0, 0.0, 30.0),
        (640.0, 400.0, 3.0, 1.0),
        (0.0, 0.0, 700.0, 90.0),
        (640.0, 400.0, 3_000.0, 50.0),
        (-900.0, 2_000.0, 40.0, 40.0),
    ] {
        gas.ring(x, y, radius, width, 500.0, [0.1; 3]);
    }
    gas.step(STEP);
    assert!(sound(&gas));
}

#[test]
fn it_settles_and_goes_home() {
    let mut gas = gas();
    gas.push(640.0, 400.0, 2_000.0, 500.0, 80.0, [0.0, 1.0, 0.0]);
    run(&mut gas, 1.0);
    let after = speed(&gas, 700.0, 400.0);
    for _ in 0..800 {
        gas.step(0.05);
    }
    assert!(
        speed(&gas, 700.0, 400.0) < 40.0,
        "from {after} to {}",
        speed(&gas, 700.0, 400.0)
    );
    assert!(gas.at(700.0, 400.0, INK + 1) < 0.001, "the light has gone");
}

#[test]
fn its_temper_says_how_long_light_and_speed_last() {
    let after = |ink: f32, speed: f32| {
        let mut gas = gas();
        gas.temper(ink, speed, 0.0, 0.0);
        gas.push(640.0, 400.0, 400.0, 0.0, 200.0, [0.0, 0.0, 1.0]);
        run(&mut gas, 0.5);
        (gas.at(700.0, 400.0, INK + 2), gas.at(700.0, 400.0, 0))
    };
    let (long, short) = (after(9.0, 9.0), after(0.3, 0.3));
    assert!(
        long.0 > short.0 * 2.5,
        "the light: {} against {}",
        long.0,
        short.0
    );
    assert!(
        long.1 > short.1 * 2.5,
        "the speed: {} against {}",
        long.1,
        short.1
    );
}

#[test]
fn the_longest_light_still_goes_out() {
    let mut gas = gas();
    gas.temper(1e9, 20.0, 0.0, 0.0);
    gas.push(640.0, 400.0, 0.0, 0.0, 300.0, [0.7, 0.51, 0.0]);
    gas.lay(0.0);
    let before = [INK, INK + 1].map(|part| gas.at(640.0, 400.0, part));
    run(&mut gas, 5.0);
    for (part, before) in [INK, INK + 1].into_iter().zip(before) {
        let share = gas.at(640.0, 400.0, part) / before;
        assert!(
            (0.6..0.9).contains(&share),
            "after a quarter of its time {share} is left"
        );
    }
}

#[test]
fn lit_gas_rises_when_told_to() {
    let mut gas = gas();
    gas.temper(3.4, 3.2, 5.0, 600.0);
    gas.push(640.0, 400.0, 0.0, 0.0, 60.0, [1.0, 0.6, 0.2]);
    run(&mut gas, 0.4);
    assert!(
        gas.at(640.0, 370.0, 1) < -60.0,
        "up at {}",
        gas.at(640.0, 370.0, 1)
    );
}

#[test]
fn a_thread_of_light_stays_thin_as_it_goes() {
    let mut gas = gas();
    gas.temper(20.0, 20.0, 0.0, 0.0);
    // A broad wind takes a thin dot along.
    gas.push(640.0, 400.0, 300.0, 0.0, 900.0, DARK);
    gas.push(400.0, 400.0, 0.0, 0.0, 14.0, [1.0, 0.0, 0.0]);
    run(&mut gas, 0.5);
    let most = (0..WIDE)
        .map(|x| gas.at(x as f32 * 5.0 + 2.5, 400.0, INK))
        .fold(0.0, f32::max);
    assert!(most > 0.55, "at its brightest it holds {most}");
}

#[test]
fn the_fine_light_goes_where_its_colour_does() {
    let mut gas = gas();
    gas.temper(20.0, 20.0, 0.0, 0.0);
    gas.push(640.0, 200.0, 300.0, 0.0, 900.0, DARK);
    gas.push(400.0, 200.0, 0.0, 0.0, 40.0, [0.3, 0.2, 0.1]);
    run(&mut gas, 0.5);
    // The brightest place across the row, by either.
    let across = |light: &dyn Fn(f32) -> f32| {
        (0..256)
            .map(|x| x as f32 * 5.0 + 2.5)
            .max_by(|&a, &b| light(a).total_cmp(&light(b)))
            .unwrap()
    };
    let color = |x: f32| (0..3).map(|k| gas.at(x, 200.0, INK + k)).sum::<f32>();
    let (by_color, by_thickness) = (across(&color), across(&|x| gas.thick_at(x, 200.0)));
    assert!(by_color > 450.0, "it went right, to {by_color}");
    assert!(
        (by_color - by_thickness).abs() < 12.0,
        "{by_color} and {by_thickness}"
    );
    let (color, thick) = (color(by_color), gas.thick_at(by_color, 200.0));
    assert!((color - thick).abs() < 0.08, "{color} and {thick}");
}

#[test]
fn light_that_rises_out_of_the_lower_half_is_fine_as_well() {
    let mut gas = gas();
    gas.temper(20.0, 20.0, 0.0, 0.0);
    gas.push(640.0, 400.0, 0.0, -300.0, 900.0, DARK);
    gas.push(640.0, 470.0, 0.0, 0.0, 30.0, [0.5; 3]);
    run(&mut gas, 0.6);
    let most = (300..390)
        .map(|y| gas.thick_at(640.0, y as f32))
        .fold(0.0, f32::max);
    assert!(most > 0.5, "at its thickest it is {most}");
}

fn sound(gas: &Gas) -> bool {
    (5..800).step_by(20).all(|y| {
        (5..1280).step_by(20).all(|x| {
            (0..7).all(|part| {
                let held = gas.at(x as f32, y as f32, part);
                held.is_finite()
                    && (part < INK || (0.0..=MOST_INK).contains(&held))
                    && (part >= DRIFT || held.abs() <= 8_001.0)
            })
        })
    })
}

#[test]
fn no_push_is_too_hard() {
    let mut gas = gas();
    gas.temper(3.4, 3.2, 40.0, 4_000.0);
    gas.bodies(&[500.0, 380.0, 70.0]);
    for _ in 0..90 {
        gas.push(640.0, 400.0, 90_000.0, -90_000.0, 100.0, [9.0; 3]);
        gas.ring(700.0, 300.0, 150.0, 60.0, 90_000.0, [9.0; 3]);
        gas.burst(300.0, 300.0, -90_000.0, 400.0);
        gas.step(0.07);
    }
    assert!(sound(&gas));
}

#[test]
fn nonsense_is_passed_over() {
    let mut gas = gas();
    let bad = [f32::NAN, f32::INFINITY, f32::NEG_INFINITY, f32::MAX];
    for x in bad {
        gas.push(x, 400.0, 10.0, 10.0, 60.0, DARK);
        gas.push(640.0, 400.0, x, x, 60.0, [x; 3]);
        gas.push(640.0, 400.0, 10.0, 10.0, x, DARK);
        gas.ring(640.0, x, x, x, x, [x; 3]);
        gas.well(640.0, 400.0, x, x, 80.0);
        gas.temper(x, x, x, x);
        gas.bodies(&[x, x, x]);
        gas.step(x);
        gas.step(STEP);
    }
    gas.bodies(&[]);
    run(&mut gas, 0.2);
    assert!(sound(&gas));
}
