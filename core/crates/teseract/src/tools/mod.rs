//! The code behind the one tool table. Every way in ends in [`Core::call`], so every tool behaves the same whether an
//! AI, a command line, a script or the editor uses it.

mod recordings;
mod rest;
mod scenes;
mod scout;
mod videos;

use std::panic::{AssertUnwindSafe, catch_unwind};
use std::sync::Arc;

use base64::Engine;
use base64::engine::general_purpose::STANDARD as BASE64;
use serde::Serialize;
use serde_json::{Value, json};
use teseract_core::{Actor, ClientId, Error, Handlers, Item, Surface, Text, TrashItemId, editor_tool, tool};
use teseract_timeline::Presence;

use crate::args::Args;
use crate::service::Core;

/// Who calls, and from where.
#[derive(Clone)]
pub(crate) struct Caller {
    pub who: Actor,
    /// How the core notices that an AI stopped working.
    pub presence: Presence,
    pub way: Surface,
    /// The game whose editor calls.
    pub game: Option<ClientId>,
    /// Whether nobody waits for the answer any more. Asked now and then by what takes long.
    pub gone: Arc<dyn Fn() -> bool + Send + Sync>,
    /// What a person at a terminal just agreed to remove for good.
    pub agreed: Option<Vec<TrashItemId>>,
}

/// A picture in an answer.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct Picture {
    /// Its place in `items`.
    pub at: usize,
    pub png: Vec<u8>,
}

/// What a tool answers: always a JSON object, and maybe pictures.
#[derive(Debug, Clone, PartialEq)]
pub(crate) struct Answer {
    pub value: Value,
    pub pictures: Vec<Picture>,
}

impl Answer {
    fn of(value: impl Serialize) -> Result<Self, Error> {
        let value = serde_json::to_value(value).map_err(Error::internal)?;
        Ok(Self { value, pictures: Vec::new() })
    }

    /// With every picture as `png` in base64 beside its facts.
    pub(crate) fn with_pictures_inside(self) -> Value {
        let mut value = self.value;
        for picture in self.pictures {
            if let Some(Value::Object(item)) =
                value.get_mut("items").and_then(|items| items.get_mut(picture.at))
            {
                item.insert("png".to_owned(), BASE64.encode(&picture.png).into());
            }
        }
        value
    }
}

/// The code of one tool.
pub(crate) type Handler = fn(&Core, &Caller, &Args) -> Result<Answer, Error>;

/// All of them by name. The tests make sure that none is missing.
pub(crate) fn handlers() -> Result<Handlers<Handler>, Error> {
    let mut all = Handlers::new();
    let groups: [&[(&str, Handler)]; 5] =
        [recordings::TOOLS, scenes::TOOLS, scout::TOOLS, videos::TOOLS, rest::TOOLS];
    for (name, handler) in groups.into_iter().flatten() {
        all.register(name, *handler)?;
    }
    Ok(all)
}

/// Tools that may wait for a game, for the disk or for a picture. Where calls are answered one after the other, these
/// get a thread of their own.
pub(crate) fn is_slow(name: &str) -> bool {
    const SLOW: &[&str] = &[
        "recording_start",
        "recording_pause",
        "recording_resume",
        "recording_stop",
        "recording_cancel",
        "marker_add",
        "recording_import",
        "recording_delete",
        "scout_frames",
        "scout_sight",
        "preview_frames",
        "export_delete",
        "camera_export",
        "trash_restore",
        "trash_empty",
        "settings_set",
    ];
    SLOW.contains(&name)
}

/// Of the slow ones, those that work with scenes. They have to come after the changes that were asked for before them.
pub(crate) fn sees_edits(name: &str) -> bool {
    matches!(name, "camera_export" | "preview_frames" | "recording_delete")
}

impl Core {
    /// Uses a tool. The arguments are checked, the caller counts as awake, and what goes wrong comes back as an error.
    pub(crate) fn call(&self, caller: &Caller, name: &str, given: Value) -> Result<Answer, Error> {
        let _at_work = self.at_work();
        let work = || {
            let find = if caller.way == Surface::Editor { editor_tool } else { tool };
            let spec = find(name).ok_or_else(|| Error::NotFound { what: Item::Tool, id: name.to_owned() })?;
            if !spec.surfaces.contains(&caller.way) {
                return Err(elsewhere(name));
            }
            if let Actor::Ai(ai) = &caller.who {
                self.scenes.heard_from(ai, self.rules());
            }
            let args = Args::check(spec, given)?;
            let handler =
                self.handlers.get(name).ok_or_else(|| Error::internal(format!("{name} does nothing")))?;
            handler(self, caller, &args)
        };
        // A mistake in one tool must not end the connection of whoever called it.
        let result = catch_unwind(AssertUnwindSafe(work))
            .unwrap_or_else(|_| Err(Error::internal(format!("{name} panicked"))));
        if let Err(error) = &result {
            self.note_error(name, error);
        }
        result
    }
}

/// `trash_empty` over MCP or the API, or without the yes of a person.
pub(crate) fn elsewhere(name: &str) -> Error {
    Error::Unsupported {
        problem: Text::new(
            format!("{name}는 여기서 쓸 수 없어요. 되돌릴 수 없는 일이라 사람이 직접 해요."),
            format!("{name} cannot be used here. It cannot be undone, so a person does it."),
        ),
        fix: Text::new(
            format!("게임 안 편집기에서 하거나, 터미널에서 teseract {name}을 써 달라고 부탁해 주세요."),
            format!("Ask the person to do it in the editor, or with teseract {name} in a terminal."),
        ),
    }
}

/// Entries in one page of a list.
const PAGE: usize = 100;

/// One page: `{items, next_cursor}`. The cursor is the place and the id of the last entry, so the next page goes on
/// behind it even if something was added or removed in the meantime.
fn page<T: Serialize>(items: &[T], id: impl Fn(&T) -> String, args: &Args) -> Result<Answer, Error> {
    let first = match args.find::<String>("cursor")? {
        None => 0,
        Some(cursor) => {
            let read = || {
                let (place, last) = cursor.split_once('.')?;
                let place: usize = place.parse().ok()?;
                // If the last entry is gone, the one that followed has moved up to its place.
                Some(items.iter().position(|item| id(item) == last).map_or(place, |at| at + 1))
            };
            read().ok_or_else(|| {
                Error::invalid(
                    Text::new("cursor를 읽을 수 없어요.", "This cursor cannot be read."),
                    Text::new(
                        "앞 결과의 next_cursor를 그대로 넣거나, 처음부터 보려면 cursor를 빼 주세요.",
                        "Use next_cursor of the previous answer as it is, or leave out cursor to begin anew.",
                    ),
                )
            })?
        }
    };
    let shown = items.get(first.min(items.len())..).unwrap_or_default();
    let shown = shown.get(..PAGE.min(shown.len())).unwrap_or_default();
    let is_last = first + shown.len() >= items.len();
    let next =
        shown.last().filter(|_| !is_last).map(|last| format!("{}.{}", first + shown.len() - 1, id(last)));
    Answer::of(json!({ "items": shown, "next_cursor": next }))
}

/// A short list that always fits on one page.
fn all<T: Serialize>(items: &[T]) -> Result<Answer, Error> {
    Answer::of(json!({ "items": items, "next_cursor": null }))
}

/// Fails unless `from <= to`.
fn check_range(from: u64, to: u64) -> Result<(), Error> {
    if from <= to {
        return Ok(());
    }
    Err(Error::invalid(
        Text::new("처음 틱이 마지막 틱보다 뒤에 있어요.", "The first tick is after the last one."),
        Text::new("from_tick을 to_tick보다 크지 않게 넣어 주세요.", "Set from_tick to at most to_tick."),
    ))
}

/// Fails for a tick after the end of a recording of this length.
fn check_tick(tick: u64, length: u64) -> Result<(), Error> {
    if tick < length || (tick == 0 && length == 0) {
        return Ok(());
    }
    let last = length.saturating_sub(1);
    Err(Error::invalid(
        Text::new(
            format!("녹화본이 그 틱({tick}) 전에 끝나요."),
            format!("The recording ends before this tick ({tick})."),
        ),
        Text::new(
            format!("0부터 {last}까지의 틱을 넣어 주세요. 20틱이 1초예요."),
            format!("Use a tick from 0 to {last}. 20 ticks are one second."),
        ),
    )
    .for_people(
        Text::new("녹화본이 그보다 먼저 끝나요.", "The recording ends before that."),
        Text::new("녹화본 안에 있는 때를 골라 주세요.", "Choose a moment inside the recording."),
    ))
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use teseract_core::{TOOLS, tool};

    use super::*;

    #[test]
    fn no_tool_is_without_code() {
        assert_eq!(handlers().unwrap().missing(), Vec::<&str>::new());
        assert!(TOOLS.iter().any(|tool| is_slow(tool.name)));
    }

    #[test]
    fn a_long_list_comes_in_pages_that_do_not_overlap() {
        let mut items: Vec<String> = (0..250).map(|n| format!("item-{n}")).collect();
        let mut cursor = Value::Null;
        let mut seen: Vec<String> = Vec::new();
        for round in 0.. {
            let args = Args::check(tool("recordings_list").unwrap(), json!({"cursor": cursor})).unwrap();
            let answer = page(&items, Clone::clone, &args).unwrap().value;
            seen.extend(
                answer["items"].as_array().unwrap().iter().map(|item| item.as_str().unwrap().to_owned()),
            );
            cursor = answer["next_cursor"].clone();
            if cursor.is_null() {
                assert_eq!(round, 2);
                break;
            }
            if round == 0 {
                // The last one that was seen is gone.
                items.remove(99);
            } else {
                // Something new at the top.
                items.insert(0, "new".to_owned());
            }
        }
        assert_eq!(seen.len(), 250);
        assert_eq!(seen[99..102], ["item-99", "item-100", "item-101"]);
        let args = Args::check(tool("recordings_list").unwrap(), json!({"cursor": "nonsense"})).unwrap();
        assert!(page(&items, Clone::clone, &args).is_err());
        let args = Args::check(tool("recordings_list").unwrap(), json!({"cursor": "999999.gone"})).unwrap();
        assert_eq!(page(&items, Clone::clone, &args).unwrap().value["items"], json!([]));
    }
}
