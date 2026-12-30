//! The last line before a file: login data of the game is taken out of whatever is about to be saved. The mod, the
//! link and the workers do the same before.

use serde_json::{Map, Value};

/// Options of the game that say who is playing.
const LOGIN_OPTIONS: &[&str] =
    &["username", "uuid", "xuid", "clientid", "usertype", "userproperties", "profileproperties"];
/// Any option or field with one of these in its name.
const SECRET_WORDS: &[&str] = &["token", "password", "secret", "credential", "session"];

/// Whether a field with this name, or an option without its dashes, holds login data.
fn is_login(name: &str) -> bool {
    let plain: String = name.chars().filter(|c| !matches!(c, '-' | '_')).collect();
    let plain = plain.to_ascii_lowercase();
    LOGIN_OPTIONS.contains(&plain.as_str()) || SECRET_WORDS.iter().any(|word| plain.contains(word))
}

/// Whether this is an option such as `--accessToken`, `--accessToken=x` or `-Dsome.token=x`.
fn is_login_option(argument: &str) -> bool {
    argument.starts_with('-') && is_login(argument.split('=').next().unwrap_or_default())
}

/// The arguments without login options and their values.
fn arguments<T>(all: Vec<T>, text: impl Fn(&T) -> Option<&str>) -> Vec<T> {
    let mut kept = Vec::with_capacity(all.len());
    let mut all = all.into_iter().peekable();
    while let Some(argument) = all.next() {
        match text(&argument) {
            Some(option) if is_login_option(option) => {
                if !option.contains('=') {
                    all.next_if(|value| text(value).is_some_and(|value| !value.starts_with("--")));
                }
            }
            _ => kept.push(argument),
        }
    }
    kept
}

pub(crate) fn without_login(value: Value) -> Value {
    match value {
        Value::Object(fields) => {
            let kept = fields.into_iter().filter(|(name, _)| !is_login(name));
            Value::Object(kept.map(|(name, value)| (name, without_login(value))).collect::<Map<_, _>>())
        }
        Value::Array(items) => {
            Value::Array(arguments(items, Value::as_str).into_iter().map(without_login).collect())
        }
        // A whole command line in one text.
        Value::String(text) if text.split_whitespace().any(is_login_option) => {
            let words = text.split_whitespace().collect();
            Value::String(arguments(words, |word: &&str| Some(word)).join(" "))
        }
        other => other,
    }
}
