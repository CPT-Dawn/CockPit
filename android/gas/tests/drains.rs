//! A drain draws the gas in from all round and swallows its light and its motes, and gas cools as it ages.

use cockpit_gas::{Gas, INK, MOST_MOTES, MOTE_WORDS, Spray};

/// The size and the step of the app.
fn gas() -> Gas {
    Gas::new(320, 200)
}

fn run(gas: &mut Gas, seconds: f32) {
    for _ in 0..(seconds * 30.0) as usize {
        gas.step(1.0 / 30.0);
    }
}

fn light(gas: &Gas, x: f32, y: f32) -> f32 {
    (0..3).map(|color| gas.at(x, y, INK + color)).sum()
}

#[test]
fn the_gas_comes_to_a_drain_from_every_side() {
    let mut gas = gas();
    gas.drains(&[500.0, 320.0, 24.0, 300.0]);
    run(&mut gas, 1.0);
    // What goes in over the rim comes through every round about it: at four times the reach a quarter as fast.
    for (x, y, part, way) in [
        (404.0, 320.0, 0, 1.0),
        (596.0, 320.0, 0, -1.0),
        (500.0, 224.0, 1, 1.0),
        (500.0, 416.0, 1, -1.0),
    ] {
        let comes = gas.at(x, y, part) * way;
        assert!((45.0..110.0).contains(&comes), "{comes} at {x}, {y}");
    }
    gas.drains(&[]);
    run(&mut gas, 0.5);
    let still = gas.at(404.0, 320.0, 0);
    assert!(still.abs() < 25.0, "{still} once it has shut");
}

#[test]
fn a_drain_swallows_light_and_tells_its_colour() {
    let [mut open, mut shut] = [gas(), gas()];
    for gas in [&mut open, &mut shut] {
        gas.temper(20.0, 3.0, 0.0, 0.0);
        gas.push(560.0, 300.0, 0.0, 0.0, 40.0, [0.8, 0.1, 0.0]);
    }
    open.drains(&[500.0, 300.0, 24.0, 300.0]);
    let mut drunk = [0.0; 3];
    for _ in 0..60 {
        open.step(1.0 / 30.0);
        for (sum, now) in drunk.iter_mut().zip(open.drunk().next().unwrap()) {
            *sum += now;
        }
    }
    run(&mut shut, 2.0);
    let left = |gas: &Gas| -> (f32, f32) {
        let places =
            (0..60 * 40).map(|i| (400.0 + (i % 60) as f32 * 4.0, 220.0 + (i / 60) as f32 * 4.0));
        places.fold((0.0, 0.0), |(color, thick), (x, y)| {
            (color + light(gas, x, y), thick + gas.thick_at(x, y))
        })
    };
    let ((color, thick), (all_color, all_thick)) = (left(&open), left(&shut));
    assert!(color < all_color * 0.3, "{color} of {all_color}");
    assert!(thick < all_thick * 0.3, "{thick} of {all_thick}");
    assert!(
        drunk[0] > drunk[1] * 4.0 && drunk[1] > drunk[2],
        "{drunk:?}"
    );
}

#[test]
fn motes_end_in_a_drain() {
    let mut gas = gas();
    gas.drains(&[500.0, 300.0, 24.0, 400.0]);
    gas.spray(&Spray {
        x: 540.0,
        y: 300.0,
        vx: 0.0,
        vy: 0.0,
        spread: 10.0,
        count: 50,
        life: 60.0,
        size: 2.0,
        color: [1.0; 3],
    });
    let mut motes = vec![0; MOST_MOTES * MOTE_WORDS];
    let mut shown = |gas: &Gas| gas.pack(&mut [], &mut [], &mut [], &mut [], &mut motes);
    run(&mut gas, 0.2);
    assert_eq!(shown(&gas), 50);
    run(&mut gas, 3.0);
    assert_eq!(shown(&gas), 0);
}

#[test]
fn gold_turns_to_rose_and_then_to_violet_as_bright_as_before() {
    let [mut cools, mut keeps] = [gas(), gas()];
    cools.cool(1.0);
    for gas in [&mut cools, &mut keeps] {
        gas.temper(20.0, 3.0, 0.0, 0.0);
        gas.push(640.0, 300.0, 0.0, 0.0, 90.0, [0.6, 0.4, 0.1]);
    }
    let color = |gas: &Gas| [0, 1, 2].map(|part| gas.at(640.0, 300.0, INK + part));
    run(&mut cools, 1.0);
    let [red, green, blue] = color(&cools);
    assert!(red > green && blue > green, "rose: {red}, {green}, {blue}");
    run(&mut cools, 4.0);
    let [red, green, blue] = color(&cools);
    assert!(
        blue > red * 1.5 && red > green,
        "violet: {red}, {green}, {blue}"
    );
    run(&mut keeps, 5.0);
    let (cooled, kept) = (light(&cools, 640.0, 300.0), light(&keeps, 640.0, 300.0));
    assert!(
        (cooled / kept - 1.0).abs() < 0.03,
        "{cooled} against {kept}"
    );
}

#[test]
fn a_drain_of_nonsense_draws_nothing() {
    let mut gas = gas();
    let x = f32::NAN;
    gas.drains(&[
        x, 1.0, 1.0, 1.0, 1.0, 1.0, -5.0, 9.0, 1e30, 1.0, 1e30, 1e30, 500.0, 300.0, 24.0, x,
    ]);
    gas.cool(x);
    run(&mut gas, 0.3);
    assert!(gas.leak().is_finite() && gas.leak() < 0.05);
    assert!(gas.drunk().all(|drunk| drunk == [0.0; 3]));
}
