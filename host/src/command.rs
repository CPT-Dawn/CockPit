//! Commands the app sends up the Link the Host dialed (ADR 0002), read against
//! `contract/command.v1.schema.json`: a fixed list, each with only its own members. Anything else
//! is refused, and nothing a Command names is ever run.

use serde::Serialize;
use serde_json::{Map, Value};

use crate::fans::FanMode;

/// The longest Command line the Host reads, newline included; a longer one is refused whole.
pub const MAX_LINE: usize = 1024;

/// The longest `id` the contract allows.
const MAX_ID: usize = 64;

/// One Command the Host takes.
#[derive(Debug)]
pub struct Command {
    pub id: String,
    pub action: Action,
}

/// What a Command asks for. The Host carries out the Fan mode so far; the values of the others
/// are read and checked now, and carried out once the Host learns them.
#[derive(Debug)]
#[allow(dead_code)]
pub enum Action {
    FanMode(FanMode),
    Volume(f64),
    OutputMute(bool),
    MicMute(bool),
    Camera(bool),
    PlayPause,
    Next,
    Previous,
}

/// The Host's answer to the last Command, as a Snapshot carries it.
#[derive(Debug, Serialize)]
pub struct Answer {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub id: Option<String>,
    pub ok: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
}

impl Answer {
    pub fn ok(id: String) -> Answer {
        Answer {
            id: Some(id),
            ok: true,
            error: None,
        }
    }

    pub fn failed(id: Option<String>, error: impl Into<String>) -> Answer {
        Answer {
            id,
            ok: false,
            error: Some(error.into()),
        }
    }
}

/// A line the Host refuses: its id when it carried a valid one, and why.
#[derive(Debug)]
pub struct Refused {
    pub id: Option<String>,
    pub error: &'static str,
}

/// Reads one line (without its newline) as a Command, or says why it is refused.
pub fn parse(line: &[u8]) -> Result<Command, Refused> {
    let Ok(Value::Object(mut doc)) = serde_json::from_slice::<Value>(line) else {
        return Err(Refused {
            id: None,
            error: "not a Command",
        });
    };
    let id = doc
        .remove("id")
        .and_then(|id| id.as_str().filter(|id| valid_id(id)).map(str::to_string));
    let refuse = |error| Refused {
        id: id.clone(),
        error,
    };
    // Compared by value, as JSON Schema's const compares numbers: 1.0 is version 1.
    if doc.remove("version").and_then(|v| v.as_f64()) != Some(1.0) {
        return Err(refuse("unknown version"));
    }
    let Some(id) = id.clone() else {
        return Err(refuse("no id"));
    };
    let Some(Value::String(name)) = doc.remove("command") else {
        return Err(refuse("unknown command"));
    };
    let action = match name.as_str() {
        "fan_mode" => {
            take(&mut doc, "mode", |v| v.as_str().and_then(FanMode::named)).map(Action::FanMode)
        }
        "volume" => take(&mut doc, "level", |v| {
            v.as_f64().filter(|level| (0.0..=1.0).contains(level))
        })
        .map(Action::Volume),
        "output_mute" => take(&mut doc, "muted", Value::as_bool).map(Action::OutputMute),
        "mic_mute" => take(&mut doc, "muted", Value::as_bool).map(Action::MicMute),
        "camera" => take(&mut doc, "on", Value::as_bool).map(Action::Camera),
        "play_pause" => Some(Action::PlayPause),
        "next" => Some(Action::Next),
        "previous" => Some(Action::Previous),
        _ => return Err(refuse("unknown command")),
    };
    let Some(action) = action else {
        return Err(refuse("value out of range"));
    };
    if !doc.is_empty() {
        return Err(refuse("stray member"));
    }
    Ok(Command { id, action })
}

/// Takes the member `name` out of `doc`, read by `read`; None when it is missing or out of range.
fn take<T>(
    doc: &mut Map<String, Value>,
    name: &str,
    read: impl Fn(&Value) -> Option<T>,
) -> Option<T> {
    doc.remove(name).as_ref().and_then(read)
}

/// 1 to 64 letters, digits, dots, dashes or underscores, as the contract allows.
fn valid_id(id: &str) -> bool {
    (1..=MAX_ID).contains(&id.len())
        && id
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'_' | b'-'))
}
