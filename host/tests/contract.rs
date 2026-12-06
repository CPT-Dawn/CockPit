//! The Snapshot contract's own checks: every v1 example is valid, every example from a
//! later version is not, so a v1 reader must show "update the app" for it.

mod support;

use std::fs;
use std::path::PathBuf;

use serde_json::Value;
use support::{assert_valid, contract_dir, schema};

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
