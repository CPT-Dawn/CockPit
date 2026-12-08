//! Commands the app sends up the Link the Host dialed (ADR 0002), read against
//! `contract/command.v1.schema.json`: a fixed list, each with only its own members. Anything else
//! is refused, and nothing a Command names is ever run.

use std::cmp::Ordering;
use std::collections::HashMap;

use serde::Serialize;
use serde_json::Value;
use serde_json::value::RawValue;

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

/// Reads one line (without its newline) as a Command, or says why it is refused. Numbers are read
/// exactly, as JSON Schema compares them, never rounded to a double first: `1.0` is version 1, and
/// `1.0000000000000001` is not.
pub fn parse(line: &[u8]) -> Result<Command, Refused> {
    let Ok(mut doc) = serde_json::from_slice::<HashMap<String, Box<RawValue>>>(line) else {
        return Err(Refused {
            id: None,
            error: "not a Command",
        });
    };
    let id = take(&mut doc, "id", |v| {
        v.as_str().filter(|id| valid_id(id)).map(str::to_string)
    });
    let refuse = |error| Refused {
        id: id.clone(),
        error,
    };
    let version = doc.remove("version");
    if !version
        .as_deref()
        .and_then(exactly)
        .is_some_and(|n| n.against_one == Ordering::Equal)
    {
        return Err(refuse("unknown version"));
    }
    let Some(id) = id.clone() else {
        return Err(refuse("no id"));
    };
    let Some(name) = take(&mut doc, "command", |v| v.as_str().map(str::to_string)) else {
        return Err(refuse("unknown command"));
    };
    let action = match name.as_str() {
        "fan_mode" => {
            take(&mut doc, "mode", |v| v.as_str().and_then(FanMode::named)).map(Action::FanMode)
        }
        "volume" => doc
            .remove("level")
            .filter(|level| within_0_and_1(level))
            .and_then(|level| level.get().parse().ok())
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
    doc: &mut HashMap<String, Box<RawValue>>,
    name: &str,
    read: impl Fn(&Value) -> Option<T>,
) -> Option<T> {
    let raw = doc.remove(name)?;
    read(&serde_json::from_str(raw.get()).ok()?)
}

/// Whether `raw` is a number from 0 to 1, both included.
fn within_0_and_1(raw: &RawValue) -> bool {
    exactly(raw).is_some_and(|n| !n.below_zero && n.against_one != Ordering::Greater)
}

/// A JSON number as its decimal digits say, never rounded.
struct Exact {
    /// Less than 0 (`-0` is not).
    below_zero: bool,
    /// How it compares with 1.
    against_one: Ordering,
}

/// The JSON number `raw`, read exactly; None when `raw` is no number.
fn exactly(raw: &RawValue) -> Option<Exact> {
    let token = raw.get();
    let (negative, unsigned) = match token.strip_prefix('-') {
        Some(rest) => (true, rest),
        None => (false, token),
    };
    let (mantissa, exponent) = match unsigned.split_once(['e', 'E']) {
        Some((mantissa, exponent)) => (mantissa, Some(exponent)),
        None => (unsigned, None),
    };
    let (whole, fraction) = mantissa.split_once('.').unwrap_or((mantissa, ""));
    let digits = format!("{whole}{fraction}");
    if whole.is_empty() || !digits.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    let shift: i128 = match exponent {
        None => 0,
        Some(exponent) => {
            let (below, size) = match exponent.strip_prefix('-') {
                Some(size) => (true, size),
                None => (false, exponent.trim_start_matches('+')),
            };
            if size.is_empty() || !size.bytes().all(|b| b.is_ascii_digit()) {
                return None;
            }
            // An exponent past any line's length puts the number far from 1 either way.
            let size = size.parse().unwrap_or(i128::MAX / 4).min(i128::MAX / 4);
            if below { -size } else { size }
        }
    };
    let significant = digits.trim_start_matches('0');
    if significant.is_empty() {
        // Zero, whatever its sign or exponent.
        return Some(Exact {
            below_zero: false,
            against_one: Ordering::Less,
        });
    }
    if negative {
        return Some(Exact {
            below_zero: true,
            against_one: Ordering::Less,
        });
    }
    // The place of the leading significant digit: 0 for units, 1 for tens, -1 for tenths.
    let leading_zeros = (digits.len() - significant.len()) as i128;
    let place = whole.len() as i128 - leading_zeros - 1 + shift;
    let against_one = match place.cmp(&0) {
        Ordering::Equal if significant.trim_end_matches('0') == "1" => Ordering::Equal,
        Ordering::Equal => Ordering::Greater,
        other => other,
    };
    Some(Exact {
        below_zero: false,
        against_one,
    })
}

/// 1 to 64 letters, digits, dots, dashes or underscores, as the contract allows.
fn valid_id(id: &str) -> bool {
    (1..=MAX_ID).contains(&id.len())
        && id
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'_' | b'-'))
}
