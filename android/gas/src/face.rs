//! The face the app's Kotlin sees: one function for each of `NativeGas` in `stage/Gas.kt`.
//!
//! A gas is handed over as a number, the place it lies at. The Kotlin side makes one, uses it from one
//! thread at a time and frees it once, after its last use.

use crate::{Gas, Spray};
use jni::errors::{Result, ThrowRuntimeExAndDefault};
use jni::objects::{JByteArray, JByteBuffer, JFloatArray, JObject};
use jni::sys::{jfloat, jint, jlong};
use jni::{Env, EnvUnowned};

/// The gas that lies at `gas`.
fn at<'a>(gas: jlong) -> &'a mut Gas {
    // SAFETY: the number came from `make`, `free` has not had it yet, and only one thread uses it, as the Kotlin side promises.
    unsafe { &mut *(gas as *mut Gas) }
}

/// A count from Kotlin, which has no unsigned ones.
fn count(asked: jint) -> usize {
    usize::try_from(asked).unwrap_or(0)
}

#[unsafe(no_mangle)]
extern "system" fn Java_dev_cptdawn_cockpit_stage_NativeGas_make(
    _: EnvUnowned,
    _: JObject,
    wide: jint,
    high: jint,
) -> jlong {
    Box::into_raw(Box::new(Gas::new(count(wide), count(high)))) as jlong
}

#[unsafe(no_mangle)]
extern "system" fn Java_dev_cptdawn_cockpit_stage_NativeGas_free(
    _: EnvUnowned,
    _: JObject,
    gas: jlong,
) {
    // SAFETY: as in `at`, and nothing uses it after this.
    drop(unsafe { Box::from_raw(gas as *mut Gas) });
}

#[unsafe(no_mangle)]
extern "system" fn Java_dev_cptdawn_cockpit_stage_NativeGas_wide(
    _: EnvUnowned,
    _: JObject,
    gas: jlong,
) -> jint {
    at(gas).size().0 as jint
}

#[unsafe(no_mangle)]
extern "system" fn Java_dev_cptdawn_cockpit_stage_NativeGas_high(
    _: EnvUnowned,
    _: JObject,
    gas: jlong,
) -> jint {
    at(gas).size().1 as jint
}

#[unsafe(no_mangle)]
extern "system" fn Java_dev_cptdawn_cockpit_stage_NativeGas_fineWide(
    _: EnvUnowned,
    _: JObject,
    gas: jlong,
) -> jint {
    at(gas).fine_size().0 as jint
}

#[unsafe(no_mangle)]
extern "system" fn Java_dev_cptdawn_cockpit_stage_NativeGas_fineHigh(
    _: EnvUnowned,
    _: JObject,
    gas: jlong,
) -> jint {
    at(gas).fine_size().1 as jint
}

#[unsafe(no_mangle)]
extern "system" fn Java_dev_cptdawn_cockpit_stage_NativeGas_star(
    _: EnvUnowned,
    _: JObject,
    gas: jlong,
    x: jfloat,
    y: jfloat,
) {
    at(gas).star(x, y);
}

#[unsafe(no_mangle)]
extern "system" fn Java_dev_cptdawn_cockpit_stage_NativeGas_push(
    _: EnvUnowned,
    _: JObject,
    gas: jlong,
    x: jfloat,
    y: jfloat,
    vx: jfloat,
    vy: jfloat,
    reach: jfloat,
    red: jfloat,
    green: jfloat,
    blue: jfloat,
) {
    at(gas).push(x, y, vx, vy, reach, [red, green, blue]);
}

#[unsafe(no_mangle)]
extern "system" fn Java_dev_cptdawn_cockpit_stage_NativeGas_burst(
    _: EnvUnowned,
    _: JObject,
    gas: jlong,
    x: jfloat,
    y: jfloat,
    speed: jfloat,
    reach: jfloat,
) {
    at(gas).burst(x, y, speed, reach);
}

#[unsafe(no_mangle)]
extern "system" fn Java_dev_cptdawn_cockpit_stage_NativeGas_well(
    _: EnvUnowned,
    _: JObject,
    gas: jlong,
    x: jfloat,
    y: jfloat,
    pull: jfloat,
    spin: jfloat,
    reach: jfloat,
) {
    at(gas).well(x, y, pull, spin, reach);
}

#[unsafe(no_mangle)]
extern "system" fn Java_dev_cptdawn_cockpit_stage_NativeGas_ring(
    _: EnvUnowned,
    _: JObject,
    gas: jlong,
    x: jfloat,
    y: jfloat,
    radius: jfloat,
    width: jfloat,
    speed: jfloat,
    red: jfloat,
    green: jfloat,
    blue: jfloat,
) {
    at(gas).ring(x, y, radius, width, speed, [red, green, blue]);
}

#[unsafe(no_mangle)]
extern "system" fn Java_dev_cptdawn_cockpit_stage_NativeGas_temper(
    _: EnvUnowned,
    _: JObject,
    gas: jlong,
    ink: jfloat,
    speed: jfloat,
    swirl: jfloat,
    lift: jfloat,
) {
    at(gas).temper(ink, speed, swirl, lift);
}

#[unsafe(no_mangle)]
extern "system" fn Java_dev_cptdawn_cockpit_stage_NativeGas_bodies<'a>(
    mut env: EnvUnowned<'a>,
    _: JObject<'a>,
    gas: jlong,
    circles: JFloatArray<'a>,
) {
    env.with_env(|env| -> Result<()> {
        let mut floats = vec![0.0; circles.len(env)?];
        circles.get_region(env, 0, &mut floats)?;
        at(gas).bodies(&floats);
        Ok(())
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
extern "system" fn Java_dev_cptdawn_cockpit_stage_NativeGas_drains<'a>(
    mut env: EnvUnowned<'a>,
    _: JObject<'a>,
    gas: jlong,
    drains: JFloatArray<'a>,
) {
    env.with_env(|env| -> Result<()> {
        let mut floats = vec![0.0; drains.len(env)?];
        drains.get_region(env, 0, &mut floats)?;
        at(gas).drains(&floats);
        Ok(())
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

/// Fills `to` with what each drain swallowed, three floats each, and nothing for the rest of it.
#[unsafe(no_mangle)]
extern "system" fn Java_dev_cptdawn_cockpit_stage_NativeGas_drunk<'a>(
    mut env: EnvUnowned<'a>,
    _: JObject<'a>,
    gas: jlong,
    to: JFloatArray<'a>,
) {
    env.with_env(|env| -> Result<()> {
        let mut floats: Vec<f32> = at(gas).drunk().flatten().collect();
        floats.resize(to.len(env)?, 0.0);
        to.set_region(env, 0, &floats)?;
        Ok(())
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
extern "system" fn Java_dev_cptdawn_cockpit_stage_NativeGas_cool(
    _: EnvUnowned,
    _: JObject,
    gas: jlong,
    often: jfloat,
) {
    at(gas).cool(often);
}

#[unsafe(no_mangle)]
extern "system" fn Java_dev_cptdawn_cockpit_stage_NativeGas_spray(
    _: EnvUnowned,
    _: JObject,
    gas: jlong,
    x: jfloat,
    y: jfloat,
    vx: jfloat,
    vy: jfloat,
    spread: jfloat,
    motes: jint,
    life: jfloat,
    size: jfloat,
    red: jfloat,
    green: jfloat,
    blue: jfloat,
) {
    at(gas).spray(&Spray {
        x,
        y,
        vx,
        vy,
        spread,
        count: count(motes),
        life,
        size,
        color: [red, green, blue],
    });
}

#[unsafe(no_mangle)]
extern "system" fn Java_dev_cptdawn_cockpit_stage_NativeGas_wander(
    _: EnvUnowned,
    _: JObject,
    gas: jlong,
    motes: jint,
) {
    at(gas).wander(count(motes));
}

#[unsafe(no_mangle)]
extern "system" fn Java_dev_cptdawn_cockpit_stage_NativeGas_shade<'a>(
    mut env: EnvUnowned<'a>,
    _: JObject<'a>,
    gas: jlong,
    percent: JByteArray<'a>,
    wide: jint,
    high: jint,
    cell: jfloat,
    floor: jfloat,
) {
    env.with_env(|env| -> Result<()> {
        let mut bytes = vec![0; percent.len(env)?];
        percent.get_region(env, 0, &mut bytes)?;
        let percent = bytes
            .into_iter()
            .map(|byte| byte.clamp(0, 100) as u8)
            .collect();
        at(gas).shade(percent, count(wide), count(high), cell, floor);
        Ok(())
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
extern "system" fn Java_dev_cptdawn_cockpit_stage_NativeGas_step(
    _: EnvUnowned,
    _: JObject,
    gas: jlong,
    seconds: jfloat,
) {
    at(gas).step(seconds);
}

#[unsafe(no_mangle)]
extern "system" fn Java_dev_cptdawn_cockpit_stage_NativeGas_pack<'a>(
    mut env: EnvUnowned<'a>,
    _: JObject<'a>,
    gas: jlong,
    drift: JByteBuffer<'a>,
    speed: JByteBuffer<'a>,
    ink: JByteBuffer<'a>,
    folds: JByteBuffer<'a>,
    motes: JByteBuffer<'a>,
) -> jint {
    env.with_env(|env| -> Result<jint> {
        let (drift, ink): (&mut [u32], &mut [u32]) = (words(env, &drift)?, words(env, &ink)?);
        let speed: &mut [u32] = words(env, &speed)?;
        let folds: &mut [u8] = words(env, &folds)?;
        let motes: &mut [u32] = words(env, &motes)?;
        Ok(at(gas).pack(drift, speed, ink, folds, motes) as jint)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

/// What a direct buffer may hold: any bits make one.
trait Word {}
impl Word for u8 {}
impl Word for u32 {}

/// A direct buffer's memory, as the whole words in it.
fn words<'a, T: Word>(env: &Env, buffer: &JByteBuffer<'a>) -> Result<&'a mut [T]> {
    let start = env.get_direct_buffer_address(buffer)?;
    let bytes = env.get_direct_buffer_capacity(buffer)?;
    // SAFETY: the buffer lives as long as the call that brought it, and the Kotlin side hands over five that are
    // its own and that no other thread touches meanwhile. Any bits make a word.
    let (_, words, _) = unsafe { std::slice::from_raw_parts_mut(start, bytes).align_to_mut::<T>() };
    Ok(words)
}
