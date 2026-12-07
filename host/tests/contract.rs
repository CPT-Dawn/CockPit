//! The Snapshot contract's own checks: every v1 example is valid, every example from a
//! later version is not, so a v1 reader must show "update the app" for it.

mod support;

use std::fs;
use std::path::PathBuf;

use serde_json::Value;
use support::{assert_valid, check_snapshot, contract_dir, schema};

fn examples(kind: &str) -> Vec<(PathBuf, Value)> {
    let mut found: Vec<(PathBuf, Value)> = fs::read_dir(contract_dir().join("examples").join(kind))
        .unwrap()
        .map(|entry| entry.unwrap().path())
        .filter(|path| path.extension().is_some_and(|e| e == "json"))
        .map(|path| {
            let doc = serde_json::from_str(&fs::read_to_string(&path).unwrap())
                .unwrap_or_else(|e| panic!("{}: {e}", path.display()));
            (path, doc)
        })
        .collect();
    found.sort_by(|a, b| a.0.cmp(&b.0));
    found
}

#[test]
fn every_v1_example_is_a_valid_snapshot() {
    let found = examples("v1");
    assert!(
        found.len() >= 2,
        "expected v1 examples, found {}",
        found.len()
    );
    for (_, doc) in &found {
        assert_valid(doc);
    }
}

#[test]
fn the_v1_examples_include_one_with_unknown_fields() {
    let names: Vec<String> = examples("v1")
        .iter()
        .map(|(p, _)| p.file_name().unwrap().to_string_lossy().into_owned())
        .collect();
    assert!(
        names.contains(&"unknown-fields.json".to_string()),
        "{names:?}"
    );
}

#[test]
fn every_future_example_has_another_version_and_fails_the_v1_schema() {
    let found = examples("future");
    assert!(
        !found.is_empty(),
        "expected an example with an unknown version"
    );
    let validator = schema();
    for (path, doc) in &found {
        assert!(
            doc["version"].is_number() && doc["version"] != 1,
            "{} must carry a version other than 1",
            path.display()
        );
        assert!(
            !validator.is_valid(doc),
            "{} must not pass as v1",
            path.display()
        );
    }
}

/// Every property path the schema defines, as "system.cpu.load_percent"; array items add "[]".
fn schema_paths(node: &Value, prefix: &str, out: &mut Vec<String>) {
    if let Some(properties) = node.get("properties").and_then(Value::as_object) {
        for (name, child) in properties {
            let path = if prefix.is_empty() {
                name.clone()
            } else {
                format!("{prefix}.{name}")
            };
            out.push(path.clone());
            schema_paths(child, &path, out);
        }
    }
    if let Some(items) = node.get("items") {
        schema_paths(items, &format!("{prefix}[]"), out);
    }
}

/// Whether `doc` holds `path`; under "[]" any item of the array may hold the rest.
fn holds(doc: &Value, path: &str) -> bool {
    let (head, rest) = match path.split_once('.') {
        Some((head, rest)) => (head, Some(rest)),
        None => (path, None),
    };
    let (name, array) = match head.strip_suffix("[]") {
        Some(name) => (name, true),
        None => (head, false),
    };
    let Some(value) = doc.get(name) else {
        return false;
    };
    match (array, rest) {
        (false, None) => true,
        (false, Some(rest)) => holds(value, rest),
        (true, None) => value.as_array().is_some_and(|a| !a.is_empty()),
        (true, Some(rest)) => value
            .as_array()
            .is_some_and(|items| items.iter().any(|item| holds(item, rest))),
    }
}

#[test]
fn the_full_example_carries_every_reading_the_schema_defines() {
    let schema: Value = serde_json::from_str(
        &fs::read_to_string(contract_dir().join("snapshot.v1.schema.json")).unwrap(),
    )
    .unwrap();
    let full: Value = serde_json::from_str(
        &fs::read_to_string(contract_dir().join("examples/v1/full.json")).unwrap(),
    )
    .unwrap();
    let mut paths = Vec::new();
    schema_paths(&schema, "", &mut paths);
    for reading in [
        "system.cpu.core_load_percent",
        "system.cpu.temperature_celsius",
        "system.gpu.load_percent",
        "system.gpu.vram_used_bytes",
        "system.gpu.vram_total_bytes",
        "system.gpu.temperature_celsius",
        "system.disks[].mount_point",
        "system.disks[].read_bytes_per_second",
        "system.disks[].write_bytes_per_second",
        "system.network.receive_bytes_per_second",
        "system.network.transmit_bytes_per_second",
        "system.uptime_seconds",
        "system.backlight_fraction",
    ] {
        assert!(
            paths.contains(&reading.to_string()),
            "the schema has no {reading}"
        );
    }
    let missing: Vec<&String> = paths.iter().filter(|p| !holds(&full, p)).collect();
    assert!(missing.is_empty(), "full.json leaves out {missing:?}");
}

#[test]
fn the_schema_takes_thresholds_only_as_numbers() {
    let doc = |thresholds: Value| {
        serde_json::json!({
            "version": 1,
            "generated_at": "2026-12-06T18:00:01.250Z",
            "system": {},
            "thresholds": thresholds,
        })
    };
    assert!(schema().is_valid(&doc(serde_json::json!({ "cpu_warn_celsius": 85.5 }))));
    assert!(!schema().is_valid(&doc(serde_json::json!({ "cpu_warn_celsius": "85" }))));
    assert!(!schema().is_valid(&doc(serde_json::json!([90, 95]))));
}

#[test]
fn the_schema_takes_the_backlight_only_as_a_fraction_from_0_to_1() {
    let doc = |backlight: Value| {
        serde_json::json!({
            "version": 1,
            "generated_at": "2026-12-06T18:00:01.250Z",
            "system": { "backlight_fraction": backlight },
        })
    };
    for fraction in [0.0, 0.01, 0.5, 1.0] {
        assert!(schema().is_valid(&doc(fraction.into())), "{fraction}");
    }
    for wrong in [
        serde_json::json!(-0.01),
        serde_json::json!(1.01),
        serde_json::json!(50),
        serde_json::json!("0.5"),
    ] {
        assert!(!schema().is_valid(&doc(wrong.clone())), "{wrong}");
    }
}

#[test]
fn a_v1_example_leaves_the_backlight_out_so_the_app_keeps_its_own() {
    let without: Vec<String> = examples("v1")
        .into_iter()
        .filter(|(_, doc)| doc["system"].get("backlight_fraction").is_none())
        .map(|(path, _)| path.file_name().unwrap().to_string_lossy().into_owned())
        .collect();
    assert!(
        without.contains(&"readings-missing.json".to_string()),
        "expected readings-missing.json without a backlight, found {without:?}"
    );
}

#[test]
fn the_schema_rejects_a_snapshot_without_its_time() {
    let doc: Value = serde_json::json!({ "version": 1, "system": {} });
    assert!(!schema().is_valid(&doc));
    let doc: Value = serde_json::json!({ "version": 1, "generated_at": "yesterday", "system": {} });
    assert!(
        !schema().is_valid(&doc),
        "generated_at must be an RFC 3339 date-time"
    );
}

/// A Snapshot line whose bar feed carries `number` as written.
fn line_with(number: &str) -> String {
    format!(
        r#"{{"version":1,"generated_at":"2026-12-06T18:00:01.250Z","system":{{}},"bar_feed":{{"stale":false,"feed":{{"future":{number}}}}}}}"#
    ) + "\n"
}

#[test]
fn the_snapshot_check_never_lets_a_malformed_number_through() {
    // Each of these is no JSON number, so a line that carries it is no Snapshot, however large it is.
    for number in [
        "01e400", "-01e400", "1.e400", "00", "01", "1.", "-.5e400", "1e400e1",
    ] {
        let line = line_with(number);
        let refused = std::panic::catch_unwind(|| check_snapshot(&line)).is_err();
        assert!(refused, "the schema check took {number}");
    }
    // A number JSON allows passes, however large.
    for number in ["1e400", "-1e400", "0.5e400", "1E+400", "0", "-0.25"] {
        check_snapshot(&line_with(number));
    }
}

/// The v1 examples whose track `holds` returns true for, by file name.
fn tracks_where(holds: impl Fn(&Value) -> bool) -> Vec<String> {
    examples("v1")
        .into_iter()
        .filter(|(_, doc)| doc.get("track").is_some_and(&holds))
        .map(|(path, _)| path.file_name().unwrap().to_string_lossy().into_owned())
        .collect()
}

#[test]
fn the_v1_examples_cover_a_recording_a_live_stream_and_a_player_without_a_position() {
    let has = |track: &Value, field: &str| track.get(field).is_some();
    let recording =
        tracks_where(|t| has(t, "position_ms") && has(t, "length_ms") && has(t, "rate"));
    let live = tracks_where(|t| has(t, "position_ms") && has(t, "rate") && !has(t, "length_ms"));
    let no_position = tracks_where(|t| !has(t, "position_ms") && !has(t, "rate"));
    assert!(
        recording.contains(&"full.json".to_string()),
        "{recording:?}"
    );
    assert!(live.contains(&"track-live.json".to_string()), "{live:?}");
    assert!(
        no_position.contains(&"track-no-position.json".to_string()),
        "{no_position:?}"
    );
}

#[test]
fn the_schema_takes_a_tracks_position_and_length_only_as_whole_ms_and_a_rate_with_a_position() {
    let doc = |playback: Value| {
        let mut track = serde_json::json!({ "title": "Song A", "playing": true });
        track
            .as_object_mut()
            .unwrap()
            .extend(playback.as_object().unwrap().clone());
        serde_json::json!({
            "version": 1,
            "generated_at": "2026-12-06T18:00:01.250Z",
            "system": {},
            "track": track,
        })
    };
    for good in [
        serde_json::json!({ "position_ms": 0, "length_ms": 215000, "rate": 1.0 }),
        serde_json::json!({ "position_ms": 61000, "rate": 1.5 }),
        serde_json::json!({ "length_ms": 215000 }),
        serde_json::json!({}),
    ] {
        assert!(schema().is_valid(&doc(good.clone())), "{good}");
    }
    for wrong in [
        serde_json::json!({ "position_ms": -1, "rate": 1.0 }),
        serde_json::json!({ "position_ms": 1.5, "rate": 1.0 }),
        serde_json::json!({ "position_ms": "61000", "rate": 1.0 }),
        serde_json::json!({ "position_ms": 61000 }),
        serde_json::json!({ "position_ms": 0, "length_ms": 0, "rate": 1.0 }),
        serde_json::json!({ "position_ms": 0, "rate": "1" }),
    ] {
        assert!(!schema().is_valid(&doc(wrong.clone())), "{wrong}");
    }
}
