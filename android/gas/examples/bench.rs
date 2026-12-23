//! Times the gas on whatever this runs on: build it for the tablet, push it to /data/local/tmp, run it there.

use cockpit_gas::{Gas, MOST_MOTES, MOTE_WORDS, Spray};
use std::time::Instant;

fn main() {
    let asked: Vec<usize> = std::env::args()
        .skip(1)
        .filter_map(|a| a.parse().ok())
        .collect();
    for (wide, high) in [(192, 120), (224, 140), (256, 160), (288, 180), (320, 200)] {
        if !asked.is_empty() && !asked.contains(&wide) {
            continue;
        }
        let mut gas = Gas::new(wide, high);
        gas.star(640.0, 170.0);
        let (finely, high_too) = gas.fine_size();
        let mut folds = vec![0; finely * high_too];
        gas.bodies(&[330.0, 300.0, 78.0, 950.0, 300.0, 78.0]);
        gas.wander(1_800);
        let mut drift = vec![0; wide * high];
        let mut speed = vec![0; 65 * 41];
        let mut ink = vec![0; wide * high];
        let mut motes = vec![0; MOST_MOTES * MOTE_WORDS];
        let mut parts = [const { Vec::new() }; 4];
        for step in 0..STEPS {
            let turn = step as f32 * 0.21;
            let start = Instant::now();
            // About what a loud bar of music tells it in the two frames a step takes.
            for i in 0..32 {
                let way = i as f32 * 0.393;
                gas.push(
                    640.0 + way.cos() * 142.0,
                    300.0 + way.sin() * 142.0,
                    way.cos() * 30.0,
                    way.sin() * 30.0,
                    28.0,
                    [0.02, 0.03, 0.04],
                );
            }
            for i in 0..8 {
                gas.push(
                    200.0 + 125.0 * i as f32,
                    560.0,
                    turn.cos() * 90.0,
                    -120.0,
                    60.0,
                    [0.05, 0.02, 0.06],
                );
            }
            gas.ring(
                640.0,
                300.0,
                (step % 40) as f32 * 20.0,
                50.0,
                60.0,
                [0.03, 0.01, 0.02],
            );
            gas.spray(&Spray {
                x: 640.0,
                y: 300.0,
                vx: 700.0,
                vy: 0.0,
                spread: 700.0,
                count: 40,
                life: 1.0,
                size: 2.0,
                color: [1.0, 0.6, 0.3],
            });
            let told = Instant::now();
            gas.step(1.0 / 30.0);
            let stepped = Instant::now();
            let shown = gas.pack(&mut drift, &mut speed, &mut ink, &mut folds, &mut motes);
            let packed = Instant::now();
            assert!(shown <= MOST_MOTES);
            for (part, took) in parts.iter_mut().zip([
                told - start,
                stepped - told,
                packed - stepped,
                packed - start,
            ]) {
                part.push(took.as_secs_f64() * 1e3);
            }
        }
        let [told, stepped, packed, all] = parts.map(|mut times| {
            times.drain(..WARM);
            times.sort_by(f64::total_cmp);
            (times[times.len() / 2], times[times.len() * 95 / 100])
        });
        println!(
            "{wide} x {high}: {:.2} ms at the middle, {:.2} at 95 % (told {:.2}, step {:.2}, pack {:.2}), leak {:.4}",
            all.0,
            all.1,
            told.0,
            stepped.0,
            packed.0,
            gas.leak()
        );
    }
}

/// Steps timed at each size, after the first few warm the caches and the clock.
const STEPS: usize = 180;
const WARM: usize = 30;
