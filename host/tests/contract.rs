//! The contract's own checks: every v1 Snapshot example is valid, every example from a later
//! version is not, so a v1 reader must show "update the app" for it; and every example of the
//! cockpit feed's v2 passes its schema, which leaves no place to name a holder, slot owner or
//! waiter.

mod support;

use std::fs;
use std::path::PathBuf;

use serde_json::Value;
use support::{assert_valid, check_snapshot, contract_dir, schema};

fn examples(kind: &str) -> Vec<(PathBuf, Value)> {
    let dir = contract_dir().join("examples").join(kind);
    let mut found: Vec<(PathBuf, Value)> = fs::read_dir(&dir)
        .unwrap_or_else(|e| panic!("{}: {e}", dir.display()))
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

// The cockpit feed, version 2: the factory's document for the owner's glance (ADR 0005 in the
// Factory repo). The Host relays it inside a Snapshot's `bar_feed.feed`.

fn feed_schema() -> jsonschema::Validator {
    let path = contract_dir().join("cockpit-feed.v2.schema.json");
    let text = fs::read_to_string(&path).unwrap_or_else(|e| panic!("{}: {e}", path.display()));
    let schema: Value = serde_json::from_str(&text).unwrap();
    jsonschema::options()
        .should_validate_formats(true)
        .build(&schema)
        .unwrap()
}

fn feed_errors(doc: &Value) -> Vec<String> {
    feed_schema()
        .iter_errors(doc)
        .map(|e| format!("{e} at {}", e.instance_path()))
        .collect()
}

#[test]
fn every_feed_v2_example_is_a_valid_feed() {
    let found = examples("cockpit-feed-v2");
    assert!(!found.is_empty(), "expected cockpit feed v2 examples");
    for (path, doc) in &found {
        let errors = feed_errors(doc);
        assert!(errors.is_empty(), "{}: {errors:?}", path.display());
    }
}

/// The full v2 example, changed by `change`.
fn full_feed_with(change: impl FnOnce(&mut Value)) -> Value {
    let path = contract_dir().join("examples/cockpit-feed-v2/full.json");
    let mut doc: Value = serde_json::from_str(&fs::read_to_string(path).unwrap()).unwrap();
    change(&mut doc);
    doc
}

/// The index of the section `id` in the full v2 example.
fn section(doc: &Value, id: &str) -> usize {
    doc["sections"]
        .as_array()
        .unwrap()
        .iter()
        .position(|s| s["id"] == id)
        .unwrap_or_else(|| panic!("no section {id}"))
}

#[test]
fn the_feed_schema_has_no_member_that_could_name_a_holder_slot_owner_or_waiter() {
    let places = [
        "",
        "/glance/0",
        "/sections/0",
        "/sections/1/rows/0",
        "/sections/3/rows/0",
    ];
    for place in places {
        for member in [
            "holder", "owner", "waiter", "lead", "slot", "url", "tooltip", "note",
        ] {
            let doc = full_feed_with(|doc| {
                doc.pointer_mut(place)
                    .unwrap()
                    .as_object_mut()
                    .unwrap()
                    .insert(member.to_string(), Value::String("lead-a".to_string()));
            });
            assert!(
                !feed_errors(&doc).is_empty(),
                "the schema took {member} at {place:?}"
            );
        }
    }
}

#[test]
fn a_leads_or_queue_row_carries_a_count_or_an_age_never_a_name() {
    let leads = section(&full_feed_with(|_| {}), "leads");
    let queue = section(&full_feed_with(|_| {}), "queue");
    let with = |section: usize, label: &str, text: &str| {
        full_feed_with(|doc| {
            doc["sections"][section]["rows"][0] =
                serde_json::json!({ "kind": "text", "label": label, "text": text, "tone": "busy" });
        })
    };
    for (section, label, text) in [
        (leads, "running", "0"),
        (leads, "waiting on owner", "12"),
        (leads, "idle", "3"),
        (queue, "waiting", "2"),
        (queue, "oldest", "45s"),
        (queue, "oldest", "14m"),
        (queue, "oldest", "2h 5m"),
        (queue, "oldest", "0s"),
    ] {
        let errors = feed_errors(&with(section, label, text));
        assert!(errors.is_empty(), "{label} {text:?}: {errors:?}");
    }
    for (section, label, text) in [
        (leads, "running", "lead-a"),
        (leads, "running", "3 (lead-a, lead-b)"),
        (leads, "waiting on owner", "waiting: ci OWNER/REPO#1198"),
        (leads, "lead-a", "working"),
        (leads, "running", "03"),
        (queue, "waiting", "lead-b"),
        (queue, "oldest", "lead-b 14m"),
        (queue, "oldest", "14m lead-b"),
        (queue, "lead-b", "14m"),
    ] {
        assert!(
            !feed_errors(&with(section, label, text)).is_empty(),
            "the schema took {label} {text:?}"
        );
    }
}

#[test]
fn every_row_label_comes_from_its_sections_own_set() {
    let base = full_feed_with(|_| {});
    let with = |id: &str, label: &str, text: &str| {
        let at = section(&base, id);
        let row = if id == "systems" && label == "stacks" {
            serde_json::json!({ "kind": "meter", "label": label, "value": 0.75, "text": text, "tone": "warn" })
        } else if id == "systems" {
            serde_json::json!({ "kind": "text", "label": label, "text": text, "tone": "critical" })
        } else {
            serde_json::json!({ "kind": "meter", "label": label, "value": 0.5, "text": text, "tone": "ok" })
        };
        full_feed_with(|doc| doc["sections"][at]["rows"][0] = row)
    };
    let good = [
        ("systems", "daemon", "down"),
        ("systems", "herdr", "down"),
        ("systems", "docker", "down"),
        ("systems", "adb", "unknown"),
        ("systems", "pc runners", "down"),
        ("systems", "vps runners", "down"),
        ("systems", "github", "down"),
        ("systems", "stacks", "3/4 up"),
        ("harnesses", "claude 5h", "3%"),
        ("harnesses", "codex weekly", "40%"),
        ("harnesses", "agy 5h", "100%"),
        ("host", "memory", "19.3/31 GiB"),
        ("host", "room", "6.2 GiB"),
        ("host", "room", "-1.5 GiB"),
        ("host", "cpu", "38%"),
        ("lab", "slots", "2/4 active"),
        ("lab", "phones", "1/2 ready"),
        ("lab", "stacks memory", "4.1 GiB"),
        ("ci", "CPT-Dawn/Factory", "green"),
        ("ci", "OWNER/REPO", "unknown"),
    ];
    for (id, label, text) in good {
        let errors = feed_errors(&with(id, label, text));
        assert!(errors.is_empty(), "{id} {label:?} {text:?}: {errors:?}");
    }
    let bad = [
        ("systems", "lead-a", "down"),
        ("systems", "stack slot 2", "down"),
        ("harnesses", "lead-a 5h", "3%"),
        ("harnesses", "claude", "3%"),
        ("host", "lead-a", "38%"),
        ("lab", "slot 1", "2/4 active"),
        ("lab", "lead-a", "2/4 active"),
        ("ci", "lead-a", "green"),
        ("ci", "OWNER/REPO#1198", "green"),
        ("ci", "OWNER/REPO lead-a", "green"),
    ];
    for (id, label, text) in bad {
        assert!(
            !feed_errors(&with(id, label, text)).is_empty(),
            "the schema took {label:?} in {id}"
        );
    }
}

#[test]
fn the_feed_carries_each_of_the_seven_sections_once_and_at_most_one_chip_each() {
    let without_ci = full_feed_with(|doc| {
        doc["sections"]
            .as_array_mut()
            .unwrap()
            .retain(|s| s["id"] != "ci");
    });
    assert!(
        !feed_errors(&without_ci).is_empty(),
        "the schema took a feed without CI"
    );
    let twice = full_feed_with(|doc| {
        let leads = doc["sections"][1].clone();
        doc["sections"].as_array_mut().unwrap()[6] = leads;
    });
    assert!(
        !feed_errors(&twice).is_empty(),
        "the schema took Leads twice"
    );
    let unknown = full_feed_with(|doc| {
        doc["sections"][6]["id"] = Value::String("lead-a".to_string());
    });
    assert!(
        !feed_errors(&unknown).is_empty(),
        "the schema took a section lead-a"
    );
    let retitled = full_feed_with(|doc| {
        doc["sections"][1]["title"] = Value::String("lead-a".to_string());
    });
    assert!(
        !feed_errors(&retitled).is_empty(),
        "the schema took a section titled lead-a"
    );
    let two_chips = full_feed_with(|doc| {
        let chip = doc["glance"][0].clone();
        doc["glance"].as_array_mut().unwrap().push(chip);
    });
    assert!(
        !feed_errors(&two_chips).is_empty(),
        "the schema took two Systems chips"
    );
    let named_chip = full_feed_with(|doc| {
        doc["glance"][0]["id"] = Value::String("lead-a".to_string());
    });
    assert!(
        !feed_errors(&named_chip).is_empty(),
        "the schema took a chip lead-a"
    );
    let worded_chip = full_feed_with(|doc| {
        doc["glance"][0]["label"] = Value::String("lead-a".to_string());
    });
    assert!(
        !feed_errors(&worded_chip).is_empty(),
        "the schema took a chip labelled lead-a"
    );
    let fewer_chips = full_feed_with(|doc| {
        doc["glance"].as_array_mut().unwrap().truncate(1);
    });
    let errors = feed_errors(&fewer_chips);
    assert!(errors.is_empty(), "a feed may leave chips out: {errors:?}");
}

#[test]
fn a_version_1_bar_feed_is_no_version_2_feed() {
    let path = contract_dir().join("examples/v1/full.json");
    let snapshot: Value = serde_json::from_str(&fs::read_to_string(path).unwrap()).unwrap();
    assert_eq!(snapshot["bar_feed"]["feed"]["version"], 1);
    assert!(!feed_errors(&snapshot["bar_feed"]["feed"]).is_empty());
    let relabelled = full_feed_with(|doc| doc["version"] = 1.into());
    assert!(!feed_errors(&relabelled).is_empty());
}

#[test]
fn the_full_feed_example_shows_every_member_and_the_daemon_down_one_says_so() {
    let full = full_feed_with(|_| {});
    for (place, member) in [
        ("/glance/0", "tone"),
        ("/sections/6", "error"),
        ("/sections/6", "stale_since"),
        ("/sections/3/rows/0", "until"),
    ] {
        assert!(
            full.pointer(place).and_then(|v| v.get(member)).is_some(),
            "full.json has no {member} at {place}"
        );
    }
    let path = contract_dir().join("examples/cockpit-feed-v2/daemon-down.json");
    let down: Value = serde_json::from_str(&fs::read_to_string(path).unwrap()).unwrap();
    let systems = &down["sections"][section(&down, "systems")];
    assert_eq!(systems["rows"][0]["label"], "daemon");
    assert_eq!(systems["rows"][0]["tone"], "critical");
}

/// Every place the feed holds text the app shows: each chip's text, each row's text, and each
/// section's error, as JSON pointers into the full example.
fn text_places(doc: &Value) -> Vec<String> {
    let mut places = Vec::new();
    for (c, _) in doc["glance"].as_array().unwrap().iter().enumerate() {
        places.push(format!("/glance/{c}/text"));
    }
    for (s, section) in doc["sections"].as_array().unwrap().iter().enumerate() {
        places.push(format!("/sections/{s}/error"));
        for (r, _) in section["rows"].as_array().unwrap().iter().enumerate() {
            places.push(format!("/sections/{s}/rows/{r}/text"));
        }
    }
    places
}

/// The full example with `text` put at `place`; a section's error comes with a stale_since.
fn full_feed_with_text(place: &str, text: &str) -> Value {
    full_feed_with(|doc| {
        let (parent, member) = place.rsplit_once('/').unwrap();
        let object = doc.pointer_mut(parent).unwrap().as_object_mut().unwrap();
        object.insert(member.to_string(), Value::String(text.to_string()));
        if member == "error" {
            object.insert(
                "stale_since".to_string(),
                Value::String("2026-12-07T17:50:00.000Z".to_string()),
            );
        }
    })
}

#[test]
fn no_text_in_the_feed_has_room_for_a_holder_slot_owner_or_waiter() {
    let full = full_feed_with(|_| {});
    let places = text_places(&full);
    assert!(places.len() > 20, "{places:?}");
    for place in &places {
        for named in [
            "lead-a",
            "Lead A",
            "2/4 active (slot owner: lead-a)",
            "2/4 active, held by lead-a",
            "2/4 active owner codex",
            "2/4 active codex",
            "2 waiting: lead-c, lead-d",
            "2 waiting codex",
            "3 running lead-a",
            "3 running codex",
            "down codex",
            "daemon down codex",
            "green codex",
            "38% codex",
            "6.2 GiB codex",
            "codex",
        ] {
            assert!(
                !feed_errors(&full_feed_with_text(place, named)).is_empty(),
                "the schema took {named:?} at {place}"
            );
        }
    }
    let errors = feed_errors(&full_feed_with_text("/sections/2/error", "daemon down"));
    assert!(errors.is_empty(), "an error of its form: {errors:?}");
}

#[test]
fn a_system_that_is_up_has_no_row() {
    let systems = section(&full_feed_with(|_| {}), "systems");
    let with = |row: Value| full_feed_with(|doc| doc["sections"][systems]["rows"][0] = row);
    for down in [
        serde_json::json!({ "kind": "text", "label": "docker", "text": "down", "tone": "critical" }),
        serde_json::json!({ "kind": "text", "label": "github", "text": "unknown", "tone": "muted" }),
        serde_json::json!({ "kind": "meter", "label": "stacks", "value": 0.5, "text": "2/4 up", "tone": "warn" }),
        serde_json::json!({ "kind": "meter", "label": "stacks", "value": 0, "text": "0/1 up", "tone": "critical" }),
    ] {
        let errors = feed_errors(&with(down.clone()));
        assert!(errors.is_empty(), "{down}: {errors:?}");
    }
    for up in [
        serde_json::json!({ "kind": "text", "label": "docker", "text": "up", "tone": "ok" }),
        serde_json::json!({ "kind": "text", "label": "docker", "text": "down", "tone": "ok" }),
        serde_json::json!({ "kind": "text", "label": "daemon", "text": "running", "tone": "busy" }),
        serde_json::json!({ "kind": "meter", "label": "stacks", "value": 1, "text": "4/4 up", "tone": "ok" }),
        serde_json::json!({ "kind": "meter", "label": "stacks", "value": 1, "text": "4/4 up", "tone": "warn" }),
        serde_json::json!({ "kind": "meter", "label": "stacks", "value": 0.75, "text": "4/4 up", "tone": "warn" }),
        serde_json::json!({ "kind": "meter", "label": "stacks", "value": 0.5, "text": "1/1 up", "tone": "warn" }),
        serde_json::json!({ "kind": "meter", "label": "stacks", "value": 0.5, "text": "10/10 up", "tone": "warn" }),
        serde_json::json!({ "kind": "meter", "label": "stacks", "value": 1, "text": "3/4 up", "tone": "warn" }),
        serde_json::json!({ "kind": "text", "label": "stacks", "text": "3/4 up", "tone": "warn" }),
        serde_json::json!({ "kind": "meter", "label": "stacks", "value": 0.5, "text": "2 of 4", "tone": "warn" }),
    ] {
        assert!(
            !feed_errors(&with(up.clone())).is_empty(),
            "the schema took {up}"
        );
    }
}

#[test]
fn a_section_that_keeps_its_last_known_rows_says_since_when() {
    let ci = section(&full_feed_with(|_| {}), "ci");
    let unstamped = full_feed_with(|doc| {
        doc["sections"][ci]
            .as_object_mut()
            .unwrap()
            .remove("stale_since");
    });
    assert!(
        !feed_errors(&unstamped).is_empty(),
        "the schema took last known rows with no stale_since"
    );
    let emptied = full_feed_with(|doc| {
        let section = doc["sections"][ci].as_object_mut().unwrap();
        section.remove("stale_since");
        section.insert("rows".to_string(), serde_json::json!([]));
    });
    let errors = feed_errors(&emptied);
    assert!(
        errors.is_empty(),
        "an unread section with no rows: {errors:?}"
    );
    let unexplained = full_feed_with(|doc| {
        doc["sections"][ci].as_object_mut().unwrap().remove("error");
    });
    assert!(
        !feed_errors(&unexplained).is_empty(),
        "the schema took stale_since with no error"
    );
}

#[test]
fn a_chip_is_labelled_by_one_glyph() {
    let with = |label: &str| {
        full_feed_with(|doc| doc["glance"][0]["label"] = Value::String(label.to_string()))
    };
    for glyph in ["\u{e0a0}", "\u{f8ff}", "\u{f048b}", "\u{f0207}"] {
        let errors = feed_errors(&with(glyph));
        assert!(errors.is_empty(), "{glyph:?}: {errors:?}");
    }
    for word in ["", "A", "AB", "CI", "\u{f048b}\u{f0207}", "\u{e0a0}A"] {
        assert!(
            !feed_errors(&with(word)).is_empty(),
            "the schema took {word:?}"
        );
    }
}

#[test]
fn each_chip_text_has_its_sections_own_form() {
    let chip = |id: &str, text: &str| {
        full_feed_with(|doc| {
            let at = doc["glance"]
                .as_array()
                .unwrap()
                .iter()
                .position(|c| c["id"] == id)
                .unwrap();
            doc["glance"][at]["text"] = Value::String(text.to_string());
        })
    };
    for (id, text) in [
        ("systems", "all up"),
        ("systems", "daemon down"),
        ("systems", "2 down"),
        ("leads", "0 running"),
        ("queue", "empty"),
        ("queue", "12 waiting"),
        ("harnesses", "81%"),
        ("host", "62%"),
        ("lab", "2/4"),
        ("ci", "all green"),
        ("ci", "1 red"),
        ("ci", "unknown"),
    ] {
        let errors = feed_errors(&chip(id, text));
        assert!(errors.is_empty(), "{id} {text:?}: {errors:?}");
    }
    for (id, text) in [
        ("systems", "docker down"),
        ("leads", "3 running codex"),
        ("leads", "2 waiting"),
        ("queue", "2 waiting on codex"),
        ("harnesses", "codex 81%"),
        ("lab", "2/4 active"),
        ("ci", "red"),
    ] {
        let doc = chip(id, text);
        let found = feed_errors(&doc);
        if id == "leads" && text == "3 running" {
            assert!(found.is_empty(), "{found:?}");
        } else {
            assert!(
                !found.is_empty(),
                "the schema took {text:?} on the {id} chip"
            );
        }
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

// The cockpit feeds from version 3 on. Version 3 is version 2 without the Host section, with CI's
// green repos as a count and the Docket's typed counts of the owner's open issues and PRs. Version 4
// is version 3 without the Leads section and the Docket's agents in progress (ADR 0003). CockPit
// owns them; the factory makes them. Each check below holds for both, unless it says otherwise.

/// A cockpit feed version from 3 on: its schema and its examples.
#[derive(Clone, Copy, Debug, PartialEq)]
struct Feed(u64);

const V3: Feed = Feed(3);
const V4: Feed = Feed(4);

impl Feed {
    fn errors(self, doc: &Value) -> Vec<String> {
        let path = contract_dir().join(format!("cockpit-feed.v{}.schema.json", self.0));
        let text = fs::read_to_string(&path).unwrap_or_else(|e| panic!("{}: {e}", path.display()));
        let schema: Value = serde_json::from_str(&text).unwrap();
        jsonschema::options()
            .should_validate_formats(true)
            .build(&schema)
            .unwrap()
            .iter_errors(doc)
            .map(|e| format!("{e} at {}", e.instance_path()))
            .collect()
    }

    /// The folder of this version's examples, or of those it refuses with `-refused`.
    fn examples(self, suffix: &str) -> String {
        format!("cockpit-feed-v{}{suffix}", self.0)
    }

    fn example(self, name: &str) -> Value {
        let path = contract_dir()
            .join("examples")
            .join(self.examples(""))
            .join(name);
        serde_json::from_str(
            &fs::read_to_string(&path).unwrap_or_else(|e| panic!("{}: {e}", path.display())),
        )
        .unwrap()
    }

    /// This version's full example, changed by `change`.
    fn full_with(self, change: impl FnOnce(&mut Value)) -> Value {
        let mut doc = self.example("full.json");
        change(&mut doc);
        doc
    }

    fn assert_valid(self, doc: &Value, what: &str) {
        let errors = self.errors(doc);
        assert!(errors.is_empty(), "v{}: {what}: {errors:?}", self.0);
    }

    fn assert_refused(self, doc: &Value, what: &str) {
        assert!(
            !self.errors(doc).is_empty(),
            "the v{} schema took {what}",
            self.0
        );
    }
}

fn file_names(found: &[(PathBuf, Value)]) -> Vec<String> {
    found
        .iter()
        .map(|(p, _)| p.file_name().unwrap().to_string_lossy().into_owned())
        .collect()
}

#[test]
fn every_feed_example_is_a_valid_feed_of_its_version() {
    for feed in [V3, V4] {
        let found = examples(&feed.examples(""));
        let names = file_names(&found);
        for name in [
            "full.json",
            "docket-longest.json",
            "docket-stale.json",
            "daemon-down.json",
            "ci-all-green.json",
        ] {
            assert!(names.contains(&name.to_string()), "no {name} in {names:?}");
        }
        for (path, doc) in &found {
            feed.assert_valid(doc, &path.display().to_string());
        }
    }
}

#[test]
fn every_refused_feed_example_is_a_feed_of_its_version_its_schema_refuses() {
    for feed in [V3, V4] {
        let found = examples(&feed.examples("-refused"));
        let names = file_names(&found);
        let mut wanted = vec![
            "names-a-holder.json",
            "names-a-waiter.json",
            "host-section.json",
            "green-ci-row.json",
            "ci-names-a-runner.json",
            "ci-names-a-job.json",
        ];
        if feed == V4 {
            wanted.extend(["leads-section.json", "docket-in-progress.json"]);
        }
        for name in wanted {
            assert!(names.contains(&name.to_string()), "no {name} in {names:?}");
        }
        for (path, doc) in &found {
            assert_eq!(doc["version"], feed.0, "{}", path.display());
            feed.assert_refused(doc, &path.display().to_string());
        }
    }
}

#[test]
fn the_feed_examples_hold_a_docket_at_its_longest_and_a_stale_one() {
    for feed in [V3, V4] {
        let longest = feed.example("docket-longest.json");
        let docket = &longest["sections"][section(&longest, "docket")];
        for (group, parts) in [
            (
                "yours",
                &["triage", "build", "review", "opened_today", "closed_today"][..],
            ),
            (
                "agents",
                if feed == V3 {
                    &["waiting", "in_progress", "opened_today", "closed_today"][..]
                } else {
                    &["waiting", "opened_today", "closed_today"][..]
                },
            ),
        ] {
            for part in parts {
                assert_eq!(docket[group][part], 9999, "{group}.{part}");
            }
        }
        assert_eq!(docket["parked"], 9999);
        let repos = docket["repos"].as_array().unwrap();
        assert_eq!(repos.len(), 3);
        for repo in repos {
            let (owner, name) = repo["repo"].as_str().unwrap().split_once('/').unwrap();
            assert_eq!((owner.len(), name.len()), (39, 100), "{repo}");
            assert_eq!(
                (&repo["yours"], &repo["agents"]),
                (&9999.into(), &9999.into())
            );
        }
        assert_eq!(docket["error"], "vps runners unreachable");
        assert!(docket.get("stale_since").is_some());

        let stale = feed.example("docket-stale.json");
        let docket = &stale["sections"][section(&stale, "docket")];
        assert_eq!(docket["error"], "github unreachable");
        assert!(docket.get("stale_since").is_some() && docket.get("yours").is_some());

        let down = feed.example("daemon-down.json");
        let docket = &down["sections"][section(&down, "docket")];
        assert_eq!(docket["error"], "daemon down");
        assert!(docket.get("yours").is_none());
    }
}

#[test]
fn a_v2_feed_is_no_v3_feed_and_a_v3_feed_no_v2_feed() {
    V3.assert_refused(&full_feed_with(|_| {}), "the v2 example");
    V3.assert_refused(
        &full_feed_with(|doc| doc["version"] = 3.into()),
        "the v2 example as version 3",
    );
    assert!(
        !feed_errors(&V3.full_with(|_| {})).is_empty(),
        "the v2 schema took the v3 example"
    );
}

#[test]
fn a_v3_feed_is_no_v4_feed_and_a_v4_feed_no_v3_feed() {
    for (path, doc) in examples(&V3.examples("")) {
        V4.assert_refused(&doc, &path.display().to_string());
        // Relabelled, it still carries the Leads section and the Docket's agents in progress.
        let mut relabelled = doc.clone();
        relabelled["version"] = 4.into();
        V4.assert_refused(&relabelled, &format!("{} as version 4", path.display()));
    }
    for (path, doc) in examples(&V4.examples("")) {
        V3.assert_refused(&doc, &path.display().to_string());
        let mut relabelled = doc.clone();
        relabelled["version"] = 3.into();
        V3.assert_refused(&relabelled, &format!("{} as version 3", path.display()));
    }
    assert!(
        !feed_errors(&V4.full_with(|_| {})).is_empty(),
        "the v2 schema took the v4 example"
    );
}

#[test]
fn the_v4_feed_carries_no_leads_section_no_leads_chip_and_no_agents_in_progress() {
    let v3 = V3.full_with(|_| {});
    let leads = v3["sections"][section(&v3, "leads")].clone();
    let leads_chip = v3["glance"]
        .as_array()
        .unwrap()
        .iter()
        .find(|c| c["id"] == "leads")
        .unwrap()
        .clone();
    V4.assert_valid(&V4.full_with(|_| {}), "the v4 example");
    V4.assert_refused(
        &V4.full_with(|doc| doc["sections"].as_array_mut().unwrap().push(leads.clone())),
        "a Leads section",
    );
    V4.assert_refused(
        &V4.full_with(|doc| {
            let sections = doc["sections"].as_array_mut().unwrap();
            let queue = sections.iter().position(|s| s["id"] == "queue").unwrap();
            sections[queue] = leads.clone();
        }),
        "a Leads section in the Queue's place",
    );
    V4.assert_refused(
        &V4.full_with(|doc| {
            doc["glance"]
                .as_array_mut()
                .unwrap()
                .push(leads_chip.clone())
        }),
        "a Leads chip",
    );
    // The Leads rows' labels fit no other section.
    for label in ["running", "waiting on owner", "idle"] {
        V4.assert_refused(
            &V4.full_with(|doc| {
                let queue = section(doc, "queue");
                doc["sections"][queue]["rows"][0]["label"] = label.into();
            }),
            &format!("a Queue row labelled {label:?}"),
        );
    }
    // Six sections, each once: none may be missing, and a seventh has no place.
    for id in ["systems", "queue", "harnesses", "lab", "ci", "docket"] {
        V4.assert_refused(
            &V4.full_with(|doc| {
                doc["sections"]
                    .as_array_mut()
                    .unwrap()
                    .retain(|s| s["id"] != id)
            }),
            &format!("a feed without {id}"),
        );
    }
    // The Docket's agents count only those waiting.
    for in_progress in [0, 2] {
        V4.assert_refused(
            &V4.full_with(|doc| {
                let docket = section(doc, "docket");
                doc["sections"][docket]["agents"]["in_progress"] = in_progress.into();
            }),
            &format!("agents.in_progress {in_progress}"),
        );
    }
    V4.assert_refused(
        &V4.full_with(|doc| {
            let docket = section(doc, "docket");
            doc["sections"][docket]["agents"]
                .as_object_mut()
                .unwrap()
                .remove("waiting");
        }),
        "agents without waiting",
    );
}

#[test]
fn the_feed_carries_each_section_once_with_the_docket_and_no_host() {
    for feed in [V3, V4] {
        let v2 = full_feed_with(|_| {});
        let host = v2["sections"][section(&v2, "host")].clone();
        let host_chip = v2["glance"]
            .as_array()
            .unwrap()
            .iter()
            .find(|c| c["id"] == "host")
            .unwrap()
            .clone();
        feed.assert_refused(
            &feed.full_with(|doc| doc["sections"].as_array_mut().unwrap().push(host.clone())),
            "a Host section",
        );
        feed.assert_refused(
            &feed.full_with(|doc| {
                let sections = doc["sections"].as_array_mut().unwrap();
                let docket = sections.iter().position(|s| s["id"] == "docket").unwrap();
                sections[docket] = host.clone();
            }),
            "a Host section in the Docket's place",
        );
        feed.assert_refused(
            &feed.full_with(|doc| {
                doc["glance"]
                    .as_array_mut()
                    .unwrap()
                    .push(host_chip.clone())
            }),
            "a Host chip",
        );
        feed.assert_refused(
            &feed.full_with(|doc| {
                doc["sections"]
                    .as_array_mut()
                    .unwrap()
                    .retain(|s| s["id"] != "docket")
            }),
            "a feed without the Docket",
        );
        feed.assert_refused(
            &feed.full_with(|doc| {
                let docket = doc["sections"][section(doc, "docket")].clone();
                doc["sections"].as_array_mut().unwrap().push(docket);
            }),
            "the Docket twice",
        );
        feed.assert_refused(
        &feed.full_with(|doc| {
            doc["glance"].as_array_mut().unwrap().push(serde_json::json!({ "id": "docket", "label": "\u{f0c78}", "text": "12", "tone": "ok" }));
        }),
        "a Docket chip, which could raise an Alert",
    );
    }
}

#[test]
fn a_ci_section_has_rows_only_for_red_and_unknown_repos_and_counts_the_green_ones() {
    for feed in [V3, V4] {
        let ci = section(&feed.full_with(|_| {}), "ci");
        let with_row = |text: &str, tone: &str| {
            feed.full_with(|doc| {
            doc["sections"][ci]["rows"][0] = serde_json::json!({ "kind": "text", "label": "CPT-Dawn/Factory", "text": text, "tone": tone });
        })
        };
        for (text, tone) in [
            ("red", "critical"),
            ("red", "warn"),
            ("unknown", "muted"),
            ("unknown", "warn"),
        ] {
            feed.assert_valid(&with_row(text, tone), &format!("a {text} row in {tone}"));
        }
        for (text, tone) in [
            ("green", "ok"),
            ("green", "muted"),
            ("red", "ok"),
            ("passing", "ok"),
            ("1 red", "critical"),
        ] {
            feed.assert_refused(
                &with_row(text, tone),
                &format!("a CI row {text:?} in {tone}"),
            );
        }
        let meter = feed.full_with(|doc| {
        doc["sections"][ci]["rows"][0] = serde_json::json!({ "kind": "meter", "label": "CPT-Dawn/Factory", "value": 1, "text": "red", "tone": "critical" });
    });
        feed.assert_refused(&meter, "a CI meter");
        for green in [0, 31, 9999] {
            feed.assert_valid(
                &feed.full_with(|doc| doc["sections"][ci]["green"] = green.into()),
                &format!("green {green}"),
            );
        }
        for green in [
            serde_json::json!(-1),
            serde_json::json!(1.5),
            serde_json::json!("31"),
            serde_json::json!(10000),
        ] {
            feed.assert_refused(
                &feed.full_with(|doc| doc["sections"][ci]["green"] = green.clone()),
                &format!("green {green}"),
            );
        }
        let read = feed.full_with(|doc| {
            let section = doc["sections"][ci].as_object_mut().unwrap();
            section.remove("error");
            section.remove("stale_since");
            section.remove("green");
        });
        feed.assert_refused(&read, "a CI section read whole with no green count");
        let unread = feed.full_with(|doc| {
            let section = doc["sections"][ci].as_object_mut().unwrap();
            section.remove("stale_since");
            section.remove("green");
            section.remove("jobs");
            section.remove("runners");
            section.insert("rows".to_string(), serde_json::json!([]));
        });
        feed.assert_valid(&unread, "a CI section that could not be read");
        // Last known rows and green count come together, and say since when.
        let ci_with = |change: &dyn Fn(&mut serde_json::Map<String, Value>)| {
            feed.full_with(|doc| change(doc["sections"][ci].as_object_mut().unwrap()))
        };
        let stale_rows_no_count = ci_with(&|s| {
            s.remove("green");
        });
        feed.assert_refused(
            &stale_rows_no_count,
            "last known CI rows without their green count",
        );
        let stale_count_unstamped = ci_with(&|s| {
            s.remove("stale_since");
            s.insert("rows".to_string(), serde_json::json!([]));
        });
        feed.assert_refused(
            &stale_count_unstamped,
            "a last known green count with no stale_since",
        );
        let stale_rows_unstamped = ci_with(&|s| {
            s.remove("stale_since");
        });
        feed.assert_refused(
            &stale_rows_unstamped,
            "last known CI rows with no stale_since",
        );
        let stale_count_alone = ci_with(&|s| {
            s.insert("rows".to_string(), serde_json::json!([]));
        });
        feed.assert_valid(
            &stale_count_alone,
            "a last known green count, stamped, with no row",
        );
        for label in [
            "lead-a",
            "OWNER/REPO#1198",
            "OWNER/REPO lead-a",
            "owner_x/repo",
        ] {
            let doc = feed.full_with(|doc| doc["sections"][ci]["rows"][0]["label"] = label.into());
            feed.assert_refused(&doc, &format!("a CI row labelled {label:?}"));
        }
    }
}

#[test]
fn a_ci_section_counts_its_jobs_and_runners_and_names_none() {
    for feed in [V3, V4] {
        let full = feed.full_with(|_| {});
        let ci = section(&full, "ci");
        assert_eq!(
            full["sections"][ci]["jobs"],
            serde_json::json!({ "queued": 3, "queued_since": "2026-12-07T17:08:00.000Z", "running": 2 })
        );
        assert_eq!(
            full["sections"][ci]["runners"],
            serde_json::json!({ "busy": 2, "idle": 1, "total": 4 })
        );
        let ci_with = |change: &dyn Fn(&mut serde_json::Map<String, Value>)| {
            feed.full_with(|doc| change(doc["sections"][ci].as_object_mut().unwrap()))
        };
        let with = |part: &'static str, value: Value| {
            ci_with(&move |s| {
                s.insert(part.to_string(), value.clone());
            })
        };

        // Both are optional, so a feed from a factory that counts neither is still a feed of its version, and an
        // owner who runs no runner has no slots to show.
        let neither = ci_with(&|s| {
            s.remove("jobs");
            s.remove("runners");
        });
        feed.assert_valid(&neither, "a CI section without jobs or runners");
        let no_runners = ci_with(&|s| {
            s.remove("runners");
        });
        feed.assert_valid(&no_runners, "a CI section without runners");

        // Jobs: two counts, and since when the longest-waiting has waited, only while one waits.
        for jobs in [
            serde_json::json!({ "queued": 0, "running": 0 }),
            serde_json::json!({ "queued": 2, "running": 0 }),
            serde_json::json!({ "queued": 9999, "queued_since": "2025-01-01T00:00:00.000Z", "running": 9999 }),
        ] {
            feed.assert_valid(&with("jobs", jobs.clone()), &format!("jobs {jobs}"));
        }
        for jobs in [
            serde_json::json!({ "queued": 0, "queued_since": "2026-12-07T17:08:00.000Z", "running": 1 }),
            serde_json::json!({ "queued": 3 }),
            serde_json::json!({ "running": 2 }),
            serde_json::json!({ "queued": 3, "queued_since": "42m", "running": 2 }),
            serde_json::json!({ "queued": 3, "queued_since": 1796720394000_i64, "running": 2 }),
            serde_json::json!({ "queued": 3, "queued_since": "2026-12-07", "running": 2 }),
            serde_json::json!("3 queued, oldest 42m"),
            serde_json::json!([3, 2]),
        ] {
            feed.assert_refused(&with("jobs", jobs.clone()), &format!("jobs {jobs}"));
        }

        // Runners: the slots busy and idle out of all there should be, at least one.
        for runners in [
            serde_json::json!({ "busy": 0, "idle": 0, "total": 1 }),
            serde_json::json!({ "busy": 9999, "idle": 0, "total": 9999 }),
        ] {
            feed.assert_valid(
                &with("runners", runners.clone()),
                &format!("runners {runners}"),
            );
        }
        for runners in [
            serde_json::json!({ "busy": 0, "idle": 0, "total": 0 }),
            serde_json::json!({ "busy": 2, "idle": 1 }),
            serde_json::json!({ "busy": 2, "total": 4 }),
            serde_json::json!({ "idle": 1, "total": 4 }),
            serde_json::json!("2/4 busy"),
        ] {
            feed.assert_refused(
                &with("runners", runners.clone()),
                &format!("runners {runners}"),
            );
        }

        // Every count is a whole number from 0 to 9999, as everywhere in the feed.
        for (part, member) in [
            ("jobs", "queued"),
            ("jobs", "running"),
            ("runners", "busy"),
            ("runners", "idle"),
            ("runners", "total"),
        ] {
            for bad in [
                serde_json::json!(-1),
                serde_json::json!(1.5),
                serde_json::json!("3"),
                serde_json::json!(10000),
                Value::Null,
            ] {
                let doc = ci_with(&|s| {
                    s[part][member] = bad.clone();
                });
                feed.assert_refused(&doc, &format!("{part}.{member} {bad}"));
            }
        }

        // Neither has room for a name: no job, workflow, runner or repo.
        for part in ["jobs", "runners"] {
            for member in [
                "name", "repo", "label", "labels", "runner", "job", "workflow", "holder", "text",
                "oldest", "offline",
            ] {
                let doc = ci_with(&|s| {
                    s[part][member] = "smoke (driver)".into();
                });
                feed.assert_refused(&doc, &format!("{part}.{member}"));
            }
        }

        // They are counts of a read, so they come only with the green count: a section that was never
        // read carries neither, and last known ones say since when, as the rows do.
        for part in ["jobs", "runners"] {
            let unread = ci_with(&|s| {
                s.remove("stale_since");
                s.remove("green");
                s.insert("rows".to_string(), serde_json::json!([]));
                let other = if part == "jobs" { "runners" } else { "jobs" };
                s.remove(other);
            });
            feed.assert_refused(&unread, &format!("{part} in a CI section never read"));
            let unstamped = ci_with(&|s| {
                s.remove("stale_since");
                s.insert("rows".to_string(), serde_json::json!([]));
            });
            feed.assert_refused(
                &unstamped,
                &format!("last known {part} with no stale_since"),
            );
        }

        let longest = feed.example("docket-longest.json");
        let ci = &longest["sections"][section(&longest, "ci")];
        assert_eq!(
            (&ci["jobs"]["queued"], &ci["jobs"]["running"]),
            (&9999.into(), &9999.into())
        );
        assert_eq!(
            (&ci["runners"]["busy"], &ci["runners"]["total"]),
            (&9999.into(), &9999.into())
        );
        let green = feed.example("ci-all-green.json");
        let ci = &green["sections"][section(&green, "ci")];
        assert_eq!(ci["jobs"], serde_json::json!({ "queued": 0, "running": 0 }));
        assert_eq!(
            ci["runners"],
            serde_json::json!({ "busy": 0, "idle": 7, "total": 7 })
        );
    }
}

#[test]
fn the_docket_carries_typed_counts_with_no_room_for_a_name_a_title_or_an_author() {
    for feed in [V3, V4] {
        let docket = section(&feed.full_with(|_| {}), "docket");
        let at = |inner: &str| format!("/sections/{docket}{inner}");
        for place in [at(""), at("/yours"), at("/agents"), at("/repos/0")] {
            for member in [
                "holder", "owner", "waiter", "lead", "slot", "url", "tooltip", "note", "title",
                "author", "issue", "issues", "rows", "label",
            ] {
                let doc = feed.full_with(|doc| {
                    doc.pointer_mut(&place)
                        .unwrap()
                        .as_object_mut()
                        .unwrap()
                        .insert(member.to_string(), Value::String("lead-a".to_string()));
                });
                feed.assert_refused(&doc, &format!("{member} at {place}"));
            }
        }
        let mut count_places = vec![
            at("/yours/triage"),
            at("/yours/build"),
            at("/yours/review"),
            at("/yours/opened_today"),
            at("/yours/closed_today"),
            at("/agents/waiting"),
            at("/agents/opened_today"),
            at("/agents/closed_today"),
            at("/parked"),
            at("/repos/0/yours"),
            at("/repos/0/agents"),
        ];
        if feed == V3 {
            count_places.push(at("/agents/in_progress"));
        }
        let with = |place: &str, value: Value| {
            feed.full_with(|doc| *doc.pointer_mut(place).unwrap() = value)
        };
        for place in &count_places {
            for good in [serde_json::json!(1), serde_json::json!(9999)] {
                feed.assert_valid(&with(place, good.clone()), &format!("{good} at {place}"));
            }
            for bad in [
                serde_json::json!(-1),
                serde_json::json!(1.5),
                serde_json::json!("3"),
                serde_json::json!(10000),
                serde_json::json!("lead-a"),
                Value::Null,
            ] {
                feed.assert_refused(&with(place, bad.clone()), &format!("{bad} at {place}"));
            }
            let (parent, member) = place.rsplit_once('/').unwrap();
            let without = feed.full_with(|doc| {
                doc.pointer_mut(parent)
                    .unwrap()
                    .as_object_mut()
                    .unwrap()
                    .remove(member);
            });
            feed.assert_refused(&without, &format!("no {place}"));
        }
    }
}

#[test]
fn the_docket_names_at_most_three_busy_repos_each_as_owner_slash_name() {
    for feed in [V3, V4] {
        let docket = section(&feed.full_with(|_| {}), "docket");
        let with_repo =
            |repo: Value| feed.full_with(|doc| doc["sections"][docket]["repos"][0] = repo);
        let longest = format!("{}/{}", "o".repeat(39), "n".repeat(100));
        for name in [
            "CPT-Dawn/CockPit",
            "a/b",
            "OWNER/repo_with.dots-and_1",
            longest.as_str(),
        ] {
            feed.assert_valid(
                &with_repo(serde_json::json!({ "repo": name, "yours": 1, "agents": 0 })),
                name,
            );
        }
        let too_long_owner = format!("{}/repo", "o".repeat(40));
        let too_long_name = format!("owner/{}", "n".repeat(101));
        for name in [
            "lead-a",
            "OWNER/REPO#1198",
            "OWNER/REPO fix the login bug",
            "OWNER/REPO lead-a",
            "OWNER/REPO/extra",
            "owner_x/repo",
            "/repo",
            "owner/",
            too_long_owner.as_str(),
            too_long_name.as_str(),
        ] {
            feed.assert_refused(
                &with_repo(serde_json::json!({ "repo": name, "yours": 1, "agents": 0 })),
                &format!("repo {name:?}"),
            );
        }
        feed.assert_refused(
            &with_repo(serde_json::json!({ "repo": "OWNER/QUIET", "yours": 0, "agents": 0 })),
            "a repo with nothing open",
        );
        feed.assert_refused(
            &with_repo(serde_json::json!({ "repo": "OWNER/REPO", "yours": 1 })),
            "a repo without its Agents' count",
        );
        let four = feed.full_with(|doc| {
            doc["sections"][docket]["repos"] = serde_json::json!([
                { "repo": "OWNER/A", "yours": 4, "agents": 1 },
                { "repo": "OWNER/B", "yours": 3, "agents": 1 },
                { "repo": "OWNER/C", "yours": 2, "agents": 1 },
                { "repo": "OWNER/D", "yours": 1, "agents": 1 },
            ]);
        });
        feed.assert_refused(&four, "four repos");
        let none = feed.full_with(|doc| doc["sections"][docket]["repos"] = serde_json::json!([]));
        feed.assert_valid(&none, "no repo with anything open");
    }
}

#[test]
fn a_docket_that_could_not_be_read_says_why_and_since_when() {
    for feed in [V3, V4] {
        let docket = section(&feed.full_with(|_| {}), "docket");
        let counts = ["yours", "agents", "parked", "repos"];
        let with = |change: &dyn Fn(&mut serde_json::Map<String, Value>)| {
            feed.full_with(|doc| change(doc["sections"][docket].as_object_mut().unwrap()))
        };
        let stamp = |s: &mut serde_json::Map<String, Value>| {
            s.insert("error".into(), "github unreachable".into());
            s.insert("stale_since".into(), "2026-12-07T17:55:00.000Z".into());
        };
        feed.assert_valid(&with(&stamp), "last known counts, stamped");
        feed.assert_valid(
            &with(&|s| {
                s.insert("error".into(), "read failed".into());
                for c in counts {
                    s.remove(c);
                }
            }),
            "no counts, with an error",
        );
        feed.assert_refused(
            &with(&|s| {
                s.insert("error".into(), "github unreachable".into());
            }),
            "last known counts with no stale_since",
        );
        feed.assert_refused(
            &with(&|s| {
                s.insert("stale_since".into(), "2026-12-07T17:55:00.000Z".into());
            }),
            "stale_since with no error",
        );
        for count in counts {
            feed.assert_refused(
                &with(&|s| {
                    s.remove(count);
                }),
                &format!("a Docket without {count}"),
            );
            feed.assert_refused(
                &with(&|s| {
                    stamp(s);
                    s.remove(count);
                }),
                &format!("a stale Docket without {count}"),
            );
        }
        for error in ["github down for lead-a", "rate limited", "lead-a"] {
            feed.assert_refused(
                &with(&|s| {
                    s.insert("error".into(), error.into());
                    s.insert("stale_since".into(), "2026-12-07T17:55:00.000Z".into());
                }),
                &format!("error {error:?}"),
            );
        }
    }
}

#[test]
fn no_member_or_text_of_the_feed_has_room_for_a_holder_slot_owner_or_waiter() {
    for feed in [V3, V4] {
        let full = feed.full_with(|_| {});
        let mut places: Vec<String> = vec!["".into(), "/glance/0".into()];
        let mut texts = Vec::new();
        for (c, _) in full["glance"].as_array().unwrap().iter().enumerate() {
            texts.push(format!("/glance/{c}/text"));
        }
        for (s, section) in full["sections"].as_array().unwrap().iter().enumerate() {
            places.push(format!("/sections/{s}"));
            texts.push(format!("/sections/{s}/error"));
            for part in ["jobs", "runners"] {
                if section.get(part).is_some() {
                    places.push(format!("/sections/{s}/{part}"));
                }
            }
            for (r, _) in section["rows"]
                .as_array()
                .map(Vec::as_slice)
                .unwrap_or_default()
                .iter()
                .enumerate()
            {
                places.push(format!("/sections/{s}/rows/{r}"));
                texts.push(format!("/sections/{s}/rows/{r}/text"));
            }
        }
        assert!(texts.len() > 20, "{texts:?}");
        for place in &places {
            for member in [
                "holder", "owner", "waiter", "lead", "slot", "url", "tooltip", "note",
            ] {
                let doc = feed.full_with(|doc| {
                    doc.pointer_mut(place)
                        .unwrap()
                        .as_object_mut()
                        .unwrap()
                        .insert(member.to_string(), "lead-a".into());
                });
                feed.assert_refused(&doc, &format!("{member} at {place:?}"));
            }
        }
        for place in &texts {
            for named in [
                "lead-a",
                "3 running lead-a",
                "2 waiting: lead-c, lead-d",
                "2/4 active (slot owner: lead-a)",
                "red codex",
                "down codex",
                "38% codex",
            ] {
                let doc = feed.full_with(|doc| {
                    let (parent, member) = place.rsplit_once('/').unwrap();
                    let object = doc.pointer_mut(parent).unwrap().as_object_mut().unwrap();
                    object.insert(member.to_string(), named.into());
                    object.insert("stale_since".to_string(), "2026-12-07T17:50:00.000Z".into());
                });
                feed.assert_refused(&doc, &format!("{named:?} at {place}"));
            }
        }
    }
}

// Commands, version 1: what the app sends up the Link the Host dialed (ADR 0002). The Host
// refuses every line this schema refuses.

fn command_schema() -> jsonschema::Validator {
    let path = contract_dir().join("command.v1.schema.json");
    let text = fs::read_to_string(&path).unwrap_or_else(|e| panic!("{}: {e}", path.display()));
    let schema: Value = serde_json::from_str(&text).unwrap();
    jsonschema::options().build(&schema).unwrap()
}

fn command_errors(doc: &Value) -> Vec<String> {
    command_schema()
        .iter_errors(doc)
        .map(|e| format!("{e} at {}", e.instance_path()))
        .collect()
}

#[test]
fn every_command_v1_example_is_a_valid_command_and_each_command_has_one() {
    let found = examples("command-v1");
    let mut named = Vec::new();
    for (path, doc) in &found {
        let errors = command_errors(doc);
        assert!(errors.is_empty(), "{}: {errors:?}", path.display());
        named.push(doc["command"].as_str().unwrap().to_string());
    }
    for command in [
        "fan_mode",
        "volume",
        "output_mute",
        "mic_mute",
        "camera",
        "play_pause",
        "next",
        "previous",
    ] {
        assert!(
            named.iter().any(|n| n == command),
            "no example of {command}"
        );
    }
}

#[test]
fn every_refused_command_example_fails_the_command_schema() {
    let found = examples("command-refused");
    let names: Vec<String> = found
        .iter()
        .map(|(p, _)| p.file_name().unwrap().to_string_lossy().into_owned())
        .collect();
    for wanted in [
        "unknown-command.json",
        "unknown-version.json",
        "volume-too-loud.json",
        "fan-mode-half.json",
    ] {
        assert!(names.contains(&wanted.to_string()), "{names:?}");
    }
    let validator = command_schema();
    for (path, doc) in &found {
        assert!(
            !validator.is_valid(doc),
            "{} must be refused",
            path.display()
        );
    }
}

#[test]
fn the_command_schema_takes_each_value_only_in_its_range() {
    let command = |name: &str, args: Value| {
        let mut doc = serde_json::json!({ "version": 1, "id": "c1", "command": name });
        doc.as_object_mut()
            .unwrap()
            .extend(args.as_object().unwrap().clone());
        doc
    };
    let validator = command_schema();
    for good in [
        command("fan_mode", serde_json::json!({ "mode": "auto" })),
        command("fan_mode", serde_json::json!({ "mode": "max" })),
        command("volume", serde_json::json!({ "level": 0 })),
        command("volume", serde_json::json!({ "level": 1.0 })),
        command("output_mute", serde_json::json!({ "muted": true })),
        command("mic_mute", serde_json::json!({ "muted": false })),
        command("camera", serde_json::json!({ "on": false })),
        command("next", serde_json::json!({})),
        // JSON Schema compares numbers by value, so 1.0 is version 1: the Host must take it too.
        serde_json::json!({ "version": 1.0, "id": "c1", "command": "next" }),
    ] {
        assert!(validator.is_valid(&good), "{good}");
    }
    for wrong in [
        command("fan_mode", serde_json::json!({ "mode": "turbo" })),
        command("fan_mode", serde_json::json!({})),
        command("volume", serde_json::json!({ "level": 1.01 })),
        command("volume", serde_json::json!({ "level": -0.1 })),
        command("volume", serde_json::json!({ "level": "0.5" })),
        command("output_mute", serde_json::json!({ "muted": "yes" })),
        command("camera", serde_json::json!({})),
        // A member another command takes, or none takes, is refused.
        command("play_pause", serde_json::json!({ "level": 0.5 })),
        command(
            "fan_mode",
            serde_json::json!({ "mode": "max", "run": "rm -rf ~" }),
        ),
        serde_json::json!({ "version": 1, "command": "next" }),
        serde_json::json!({ "version": 1, "id": "", "command": "next" }),
        serde_json::json!({ "version": 1, "id": "c1" }),
        serde_json::json!({ "version": 2, "id": "c1", "command": "next" }),
        serde_json::json!(["next"]),
    ] {
        assert!(!validator.is_valid(&wrong), "{wrong}");
    }
}

#[test]
fn the_snapshot_schema_takes_fans_and_an_answer_only_in_their_forms() {
    let doc = |member: &str, value: Value| {
        serde_json::json!({
            "version": 1,
            "generated_at": "2026-12-06T18:00:01.250Z",
            "system": {},
            member: value,
        })
    };
    for good in [
        doc(
            "fans",
            serde_json::json!({ "mode": "max", "cpu_rpm": 5200, "gpu_rpm": 0 }),
        ),
        doc("fans", serde_json::json!({ "mode": "auto" })),
        doc("fans", serde_json::json!({ "cpu_rpm": 2100 })),
        doc("answer", serde_json::json!({ "id": "c1", "ok": true })),
        doc(
            "answer",
            serde_json::json!({ "id": "c1", "ok": false, "error": "refused" }),
        ),
        doc(
            "answer",
            serde_json::json!({ "ok": false, "error": "not a Command" }),
        ),
    ] {
        assert!(schema().is_valid(&good), "{good}");
    }
    for wrong in [
        doc("fans", serde_json::json!({ "mode": "turbo" })),
        doc("fans", serde_json::json!({ "cpu_rpm": -1 })),
        doc("fans", serde_json::json!({ "gpu_rpm": 5200.5 })),
        doc("answer", serde_json::json!({ "id": "c1" })),
        doc("answer", serde_json::json!({ "id": "c1", "ok": false })),
        doc(
            "answer",
            serde_json::json!({ "id": "c1", "ok": true, "error": "refused" }),
        ),
    ] {
        assert!(!schema().is_valid(&wrong), "{wrong}");
    }
}
