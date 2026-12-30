//! Status, trash and settings.

use std::path::{Path, PathBuf};

use serde_json::{Map, Value, json};
use teseract_core::{Error, ExportState, Settings, Surface, Text, check_local};
use teseract_link::Library;
use teseract_store::{Left, Part, TrashKind, WhyLeft};
use teseract_workers::{Memory, SystemMemory};

use super::{Answer, Caller, Handler, elsewhere, page};
use crate::VERSION;
use crate::args::Args;
use crate::service::Core;

pub(super) const TOOLS: &[(&str, Handler)] = &[
    ("status", status),
    ("trash_list", trash_list),
    ("trash_restore", trash_restore),
    ("trash_empty", trash_empty),
    ("settings_get", settings_get),
    ("settings_set", settings_set),
];

fn status(core: &Core, caller: &Caller, _: &Args) -> Result<Answer, Error> {
    let lang = core.language();
    let endpoint = core.endpoint.lock().clone();
    let mut exports = core.exports().map(|exports| exports.jobs()).unwrap_or_default();
    exports.retain(|job| !matches!(job.state, ExportState::Done | ExportState::Cancelled));
    let gigabytes = |bytes: u64| (bytes as f64 / f64::from(1 << 30) * 10.0).round() / 10.0;
    let mut answer = json!({
        "core": {
            "version": VERSION,
            "started_at": core.started_at,
            "folder": core.store.folder().path(),
            "recordings_folder": core.store.place(Part::Recordings),
            "exports_folder": core.store.place(Part::Exports),
            "log": crate::log::path(core.store.folder().path()),
            "http": endpoint.map(|endpoint| json!({ "api": endpoint.api, "mcp": endpoint.mcp })),
        },
        "you_are": caller.who,
        "games": core.players.view(),
        "recording": core.recorder.active(lang),
        "background_games": core.workers.view(lang),
        "exports": exports,
        "memory": { "free_gb": SystemMemory.measure().map(|memory| gigabytes(memory.free)) },
        "problems": problems(core, caller),
    });
    let getting = *core.getting_ffmpeg.lock();
    if let (Some((done, total)), Value::Object(answer)) = (getting, &mut answer) {
        answer.insert("getting_ffmpeg".to_owned(), json!({ "bytes_done": done, "bytes_total": total }));
    }
    Answer::of(answer)
}

/// What the user should know and put right: mistakes in the settings, a disk that is not connected, files that a move
/// left behind. Each has words, and `setting` if choosing a folder there puts it right.
fn problems(core: &Core, caller: &Caller) -> Vec<Value> {
    let editor = caller.way == Surface::Editor;
    let lang = if editor { core.language_for(caller.game) } else { core.language() };
    let mut errors = Vec::new();
    match core.store.settings() {
        Ok(loaded) => errors.extend(loaded.problems),
        Err(error) => errors.push(error),
    }
    match core.store.recordings() {
        Ok(listing) => errors.extend(listing.problems),
        Err(error) => errors.push(error),
    }
    let body = |error: &Error| if editor { error.plain_body(lang) } else { error.body(lang) };
    let mut problems: Vec<Value> = errors.iter().map(|error| json!(body(error))).collect();
    for (part, folder) in core.store.given_up() {
        let place = folder.display();
        let (ko, en) = match part {
            Part::Recordings => ("녹화본", "Recordings"),
            Part::Exports => ("영상", "Videos"),
        };
        // Its disk may be connected again.
        let there = folder.is_dir();
        let message = Text::new(
            format!("전에 쓰던 {ko}은 지워지지 않았어요. 다른 디스크에 그대로 있어요 ({place})."),
            format!("{en} from before are not lost. They are still on another disk ({place})."),
        );
        let hint = if there {
            Text::new(
                format!(
                    "지금은 그 디스크가 연결돼 있어요. 설정의 {ko} 폴더에서 그 폴더를 다시 고르면 지금 것과 합쳐져요."
                ),
                "That disk is connected now. Choose this folder again in the settings, and everything comes together.",
            )
        } else {
            Text::new(
                format!(
                    "그 디스크를 연결하고, 설정의 {ko} 폴더에서 그 폴더를 다시 골라 주세요. 지금 것과 합쳐져요."
                ),
                "Connect that disk and choose this folder again in the settings. Everything comes together then.",
            )
        };
        let hint = advice(&folder, hint);
        problems.push(json!({
            "error": "not_found", "message": message.get(lang), "hint": hint.get(lang),
            "setting": part.setting(), "folder": folder, "there": there,
        }));
    }
    for folder in core.store.left_behind() {
        let place = folder.display();
        let message = Text::new(
            format!("폴더를 옮길 때 함께 가지 못한 파일이 예전 폴더에 있어요 ({place})."),
            format!(
                "Some files could not come along when a folder was moved. They are in the old one ({place})."
            ),
        );
        let hint = Text::new(
            "설정에서 그 폴더를 다시 고르면 지금 것과 합쳐져요.",
            "Choose that folder again in the settings, and everything comes together.",
        );
        let hint = advice(&folder, hint);
        problems.push(json!({
            "error": "in_use", "message": message.get(lang), "hint": hint.get(lang),
            "left_behind": folder, "folder": folder,
        }));
    }
    problems
}

/// What to do about files in an earlier folder. One on the network cannot be chosen by its address any more.
fn advice(folder: &Path, usual: Text) -> Text {
    if check_local(folder).is_ok() {
        return usual;
    }
    Text::new(
        "네트워크 주소로는 고를 수 없어요. 그 폴더를 통째로 이 컴퓨터에 복사하고 설정에서 복사한 폴더를 골라 주세요. 지금 것과 합쳐져요.",
        "A network address cannot be chosen. Copy that whole folder to this computer and choose the copy in the settings. Everything comes together then.",
    )
}

fn trash_list(core: &Core, _: &Caller, args: &Args) -> Result<Answer, Error> {
    let listing = core.store.trash()?;
    for problem in &listing.problems {
        core.log.line(format!("trash_list: {problem}"));
    }
    page(&listing.items, |item| item.id.to_string(), args)
}

fn trash_restore(core: &Core, _: &Caller, args: &Args) -> Result<Answer, Error> {
    let id = args.get("item_id")?;
    let restore = || core.store.restore(id);
    let is_video =
        core.store.trash()?.items.iter().any(|item| item.id == id && item.kind == TrashKind::Export);
    // A scene must not come to a recording that is being deleted. Videos can be on another disk, and nobody waits for that.
    let restored = if is_video { restore() } else { core.scenes.coming(restore) }?;
    for what in [Library::Recordings, Library::Scenes, Library::Trash] {
        core.tell_library(what);
    }
    core.look_for_upkeep();
    Answer::of(json!({ "items": restored.items, "files": restored.files }))
}

fn trash_empty(core: &Core, caller: &Caller, _: &Args) -> Result<Answer, Error> {
    let emptied = match &caller.agreed {
        Some(shown) => core.store.empty_trash_of(shown)?,
        // The editor has asked already.
        None if caller.way == Surface::Editor => core.store.empty_trash()?,
        // The key is not enough: a script has it too, and this cannot be undone.
        None => return Err(elsewhere("trash_empty")),
    };
    core.tell_library(Library::Trash);
    Answer::of(emptied)
}

// Settings

fn shown(settings: &Settings) -> Result<Value, Error> {
    let mut all = serde_json::to_value(settings).map_err(Error::internal)?;
    let shown: Map<_, _> = Settings::KEYS.iter().map(|key| ((*key).to_owned(), all[*key].take())).collect();
    Ok(Value::Object(shown))
}

fn settings_get(core: &Core, _: &Caller, _: &Args) -> Result<Answer, Error> {
    Answer::of(shown(&core.store.settings()?.settings)?)
}

fn settings_set(core: &Core, _: &Caller, args: &Args) -> Result<Answer, Error> {
    let key: String = args.get("key")?;
    let value = args.raw("value");
    let part = Part::ALL.into_iter().find(|part| part.setting() == key);
    let left = match (part, &value) {
        // Here the files move too, and what happens to them matters.
        (Some(part), Value::Null) => core.move_folder(part, None)?.left,
        (Some(part), Value::String(folder)) => core.move_folder(part, Some(&PathBuf::from(folder)))?.left,
        // Anything else is refused in there, in the words for this setting.
        _ => {
            if let ("ffmpeg_path", Value::String(program)) = (key.as_str(), &value)
                && Path::new(program).is_absolute()
            {
                teseract_render::check_ffmpeg(Path::new(program))?;
            }
            core.store.set_setting(&key, &value)?;
            Vec::new()
        }
    };
    let settings = core.store.settings()?.settings;
    core.workers.set_settings(&settings);
    core.games_changed();
    core.tell_library(Library::Settings);
    core.wake();
    let mut now = shown(&settings)?;
    let mut answer = json!({ "key": key, "value": now[&key].take() });
    if !left.is_empty()
        && let Value::Object(answer) = &mut answer
    {
        answer.insert("left".to_owned(), left.iter().map(left_view).collect());
    }
    Answer::of(answer)
}

fn left_view(left: &Left) -> Value {
    let why = match left.why {
        WhyLeft::Unreadable => "unreadable",
        WhyLeft::Different => "different",
    };
    json!({ "path": left.path, "why": why })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn nobody_is_told_to_choose_what_is_refused() {
        let usual = || Text::new("다시", "again");
        let away = if cfg!(windows) { r"\\nas\recordings" } else { "/net/nas/recordings" };
        assert_eq!(advice(&std::env::temp_dir(), usual()), usual());
        assert!(advice(Path::new(away), usual()).get(teseract_core::Language::En).contains("Copy"));
    }
}
