//! Recording, saved recordings, markers, and the scene summary.

use std::path::PathBuf;
use std::time::Duration;

use serde::Serialize;
use serde_json::{Value, json};
use teseract_core::{
    Actor, ClientRole, Color, EntitySpan, Error, Item, KnownChange, Marker, MarkerId, RecordingId,
    RecordingInfo, RecordingState, Text, Uuid, Vec3,
};
use teseract_link::{Library, Place, RecordAction, ToGame};

use super::{Answer, Caller, Handler, all, check_range, check_tick, page};
use crate::args::Args;
use crate::games::ask_main;
use crate::routing::{Wish, game_for};
use crate::service::Core;

pub(super) const TOOLS: &[(&str, Handler)] = &[
    ("recording_start", |core, caller, args| record(core, caller, args, RecordAction::Start)),
    ("recording_pause", |core, caller, args| record(core, caller, args, RecordAction::Pause)),
    ("recording_resume", |core, caller, args| record(core, caller, args, RecordAction::Resume)),
    ("recording_stop", |core, caller, args| record(core, caller, args, RecordAction::Stop)),
    ("recording_cancel", |core, caller, args| record(core, caller, args, RecordAction::Cancel)),
    ("marker_add", |core, caller, args| record(core, caller, args, RecordAction::Marker)),
    ("recordings_list", list),
    ("recording_info", info),
    ("recording_import", import),
    ("import_status", import_status),
    ("import_cancel", import_cancel),
    ("recording_rename", rename),
    ("recording_delete", delete),
    ("marker_insert", marker_insert),
    ("marker_update", marker_update),
    ("marker_remove", marker_remove),
    ("summary_at", summary_at),
    ("summary_entity_path", summary_entity_path),
    ("summary_entities_in_range", summary_entities_in_range),
    ("summary_block_changes", summary_block_changes),
    ("markers_list", markers_list),
];

/// How long a finished recording may take to be saved before `recording_stop` answers anyway.
const SAVING: Duration = Duration::from_secs(10);
/// Points in one path. More would fill the memory of any AI.
const MOST_POINTS: u64 = 5000;

/// The six controls of a recording in progress: the only thing anybody but the user may ask of the user's game.
fn record(core: &Core, caller: &Caller, args: &Args, action: RecordAction) -> Result<Answer, Error> {
    if game_for(&caller.who, Wish::Record) != Some(ClientRole::Main) {
        return Err(Error::internal("recordings are made by the user's game"));
    }
    let name = args.find::<String>("name")?;
    let label = args.find::<String>("label")?;
    let color = args.find_parsed::<Color>("color")?;
    let game = core.players.main(args.find("client_id")?.or(caller.game))?;
    if action == RecordAction::Start {
        // The game says the same, but it may be busy loading.
        match core.players.with(game.id(), |player| player.place).flatten() {
            Some(Place::Menu) => return Err(Error::NotInWorld),
            Some(Place::Replay) => {
                return Err(Error::ClientBusy(teseract_core::BusyReason::WatchingReplay));
            }
            Some(Place::World | Place::Server) | None => {}
        }
    }
    let by = caller.who.clone();
    let mut answer = ask_main(&game, |id| ToGame::RecordingControl { id, action, by, name, label, color });
    // The game does not always say which recording is in the way.
    if let Err(Error::RecordingActive { name }) = &mut answer
        && name.is_empty()
        && let Some(active) = core.recorder.active(core.language()).into_iter().next()
    {
        *name = active.name;
    }
    let mut answer = answer?;
    if let Actor::Ai(_) = &caller.who {
        let _ = game.send(&ToGame::RecordingNotice { action, by: caller.who.clone() }, Vec::new());
    }
    if matches!(action, RecordAction::Stop | RecordAction::Cancel)
        && let Some(id) =
            answer.get("recording_id").and_then(|id| serde_json::from_value::<RecordingId>(id.clone()).ok())
    {
        // Whoever stops a recording wants to use it next.
        core.recorder.wait_until_ended(id, SAVING);
        if let (Some(state), Value::Object(answer)) = (core.store.state_of(id)?, &mut answer) {
            answer.insert("state".to_owned(), json!(state));
        }
    }
    if !answer.is_object() {
        return Err(Error::internal(format!("the game answered {answer} to a recording control")));
    }
    Answer::of(answer)
}

fn list(core: &Core, _: &Caller, args: &Args) -> Result<Answer, Error> {
    let listing = core.store.recordings()?;
    for problem in &listing.problems {
        core.log.line(format!("recordings_list: {problem}"));
    }
    page(&listing.items, |info| info.id.to_string(), args)
}

fn info(core: &Core, _: &Caller, args: &Args) -> Result<Answer, Error> {
    Answer::of(core.store.recording(args.get("recording_id")?)?)
}

fn import(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let path = PathBuf::from(args.get::<String>("path")?);
    Answer::of(core.begin_import(&caller.who, &path, args.find("name")?)?)
}

fn import_status(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let lang = core.language_for(caller.game);
    match args.find("recording_id")? {
        Some(id) => Answer::of(core.imports.find(id, lang)?),
        None => all(&core.imports.all(lang)),
    }
}

fn import_cancel(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let id = args.get("recording_id")?;
    core.imports.cancel(id)?;
    Answer::of(core.imports.find(id, core.language_for(caller.game))?)
}

fn rename(core: &Core, _: &Caller, args: &Args) -> Result<Answer, Error> {
    let info = core.store.rename_recording(args.get("recording_id")?, &args.get::<String>("name")?)?;
    core.tell_library(Library::Recordings);
    Answer::of(info)
}

fn delete(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let id: RecordingId = args.get("recording_id")?;
    let info = core.store.recording(id)?;
    if is_going_on(&info) {
        return Err(Error::RecordingActive { name: info.name });
    }
    let videos = core.videos()?;
    let scenes: Vec<_> = core.store.scenes(id)?.items.iter().map(|scene| scene.id).collect();
    core.close_in_games(&caller.who, Some(id), &scenes, &info.name)?;
    let (item, scenes) = core.scenes.delete_recording(id, |scenes| {
        if caller.who != Actor::Human {
            // A person may have opened it in the meantime. This only looks: nobody but a person closes anything.
            core.close_in_games(&caller.who, Some(id), scenes, &info.name)?;
        }
        let item = again_if_in_use(|| {
            core.summaries.forget(id);
            core.store.trash_recording(id)
        })?;
        // Only now, when it is really gone, and before anybody can bring it back.
        videos.recording_deleted(id, scenes);
        Ok((item, scenes.to_vec()))
    })?;
    for watches in core.players.watches() {
        scenes.iter().for_each(|scene| watches.scene_changed(*scene));
    }
    core.tell_library(Library::Recordings);
    core.tell_library(Library::Trash);
    Answer::of(json!({ "item": item }))
}

/// Windows moves no folder while one of its files is open, and a game may be reading one in this moment.
pub(super) fn again_if_in_use<T>(work: impl Fn() -> Result<T, Error>) -> Result<T, Error> {
    let mut tries = 0;
    loop {
        match work() {
            Err(Error::Internal { .. }) if cfg!(windows) && tries < 20 => {
                tries += 1;
                std::thread::sleep(Duration::from_millis(50));
            }
            result => return result,
        }
    }
}

const fn is_going_on(info: &RecordingInfo) -> bool {
    matches!(info.state, RecordingState::Recording | RecordingState::Paused)
}

fn marker_insert(core: &Core, _: &Caller, args: &Args) -> Result<Answer, Error> {
    let id: RecordingId = args.get("recording_id")?;
    let info = core.store.recording(id)?;
    if is_going_on(&info) {
        return Err(Error::RecordingActive { name: info.name });
    }
    let tick = args.get("tick")?;
    check_tick(tick, info.duration_ticks)?;
    let marker = Marker {
        id: MarkerId::random(),
        tick,
        label: args.find("label")?,
        color: args.find_parsed("color")?.unwrap_or_default(),
    };
    let marker = core.store.add_marker(id, marker)?;
    core.tell_library(Library::Recordings);
    Answer::of(marker)
}

fn marker_update(core: &Core, _: &Caller, args: &Args) -> Result<Answer, Error> {
    // `null` takes the name away, which the store knows as an empty one.
    let label = args.find_or_null::<String>("label")?.map(Option::unwrap_or_default);
    let marker = core.store.update_marker(
        args.get("recording_id")?,
        args.get("marker_id")?,
        label,
        args.find_parsed("color")?,
    )?;
    core.tell_library(Library::Recordings);
    Answer::of(marker)
}

fn marker_remove(core: &Core, _: &Caller, args: &Args) -> Result<Answer, Error> {
    let marker: MarkerId = args.get("marker_id")?;
    core.store.remove_marker(args.get("recording_id")?, marker)?;
    core.tell_library(Library::Recordings);
    Answer::of(json!({ "marker_id": marker, "removed": true }))
}

fn markers_list(core: &Core, _: &Caller, args: &Args) -> Result<Answer, Error> {
    let info = core.store.recording(args.get("recording_id")?)?;
    page(&info.markers, |marker| marker.id.to_string(), args)
}

// The summary

fn summary_at(core: &Core, _: &Caller, args: &Args) -> Result<Answer, Error> {
    let summary = core.summary(args.get("recording_id")?)?;
    let tick = args.get("tick")?;
    check_tick(tick, summary.duration_ticks())?;
    let found = summary.at(tick)?.ok_or_else(|| {
        Error::invalid(
            Text::new(
                format!("이 틱({tick})의 요약이 없어요. 녹화 파일의 그 부분이 상했거나, 나온 이름이 너무 많아서 요약이 먼저 끝났어요."),
                format!(
                    "There is no summary of this tick ({tick}). That part of the recording file is damaged, or the summary ended early because it had too many names."
                ),
            ),
            Text::new("다른 틱을 골라 주세요.", "Choose another tick."),
        )
    })?;
    Answer::of(found)
}

fn summary_entity_path(core: &Core, _: &Caller, args: &Args) -> Result<Answer, Error> {
    #[derive(Serialize)]
    struct Path {
        uuid: Uuid,
        points: Vec<teseract_store::PathPoint>,
    }
    let (from, to): (u64, u64) = (args.get("from_tick")?, args.get("to_tick")?);
    let step: u64 = args.find("step")?.unwrap_or(1);
    check_range(from, to)?;
    let summary = core.summary(args.get("recording_id")?)?;
    // Behind the end there is nothing, however far away `to` is.
    let last = to.min(summary.duration_ticks());
    let points = last.saturating_sub(from) / step + 1;
    if points > MOST_POINTS {
        let step = last.saturating_sub(from) / MOST_POINTS + 1;
        return Err(Error::invalid(
            Text::new(
                format!("한 번에 볼 수 있는 것은 {MOST_POINTS}점까지인데 {points}점이에요."),
                format!("That is {points} points, and one answer has at most {MOST_POINTS}."),
            ),
            Text::new(
                format!("step을 {step} 이상으로 하거나 구간을 줄여 주세요."),
                format!("Set step to at least {step}, or choose a shorter range."),
            ),
        ));
    }
    let uuid: Uuid = args.get("uuid")?;
    let points = summary.entity_path(uuid, from, last, step)?;
    Answer::of(Path { uuid, points })
}

fn summary_entities_in_range(core: &Core, _: &Caller, args: &Args) -> Result<Answer, Error> {
    let (from, to) = (args.get("from_tick")?, args.get("to_tick")?);
    check_range(from, to)?;
    let summary = core.summary(args.get("recording_id")?)?;
    let (whom, radius) = (args.find::<Uuid>("near_uuid")?, args.find::<f64>("radius")?);
    if whom.is_none() && radius.is_none() {
        let found: Vec<EntitySpan> = summary.entities_in_range(from, to)?;
        return all(&found);
    }
    let mut found = summary.entities_near(from, to, whom)?;
    if let Some(radius) = radius {
        found.retain(|one| one.nearest.is_some_and(|nearest| nearest.distance <= radius));
    }
    all(&found)
}

fn summary_block_changes(core: &Core, _: &Caller, args: &Args) -> Result<Answer, Error> {
    #[derive(Serialize)]
    struct Numbered {
        /// The same place can change more than once in a tick, so only the number tells them apart.
        #[serde(skip)]
        number: usize,
        #[serde(flatten)]
        change: KnownChange,
    }
    let (from, to) = (args.get("from_tick")?, args.get("to_tick")?);
    check_range(from, to)?;
    let around = match (args.find::<Vec3>("near")?, args.find::<f64>("radius")?) {
        (Some(near), Some(radius)) => Some((near, radius)),
        (None, None) => None,
        _ => {
            return Err(Error::invalid(
                Text::new("near와 radius 가운데 하나만 있어요.", "Only one of near and radius is there."),
                Text::new(
                    "둘을 함께 주거나, 모든 자리를 보려면 둘 다 빼 주세요.",
                    "Give both, or leave out both to see every place.",
                ),
            ));
        }
    };
    let id: RecordingId = args.get("recording_id")?;
    let summary = core.summary(id)?;
    // After a pause the world may be another one. A start state is there for each.
    let anew: Vec<u64> = core.store.read_game(id)?.own_starts();
    let is_near = |pos: [i32; 3]| {
        around.is_none_or(|(near, radius): (Vec3, f64)| {
            // To the middle of the block.
            let square: f64 =
                pos.iter().zip(near).map(|(at, near)| (f64::from(*at) + 0.5 - near).powi(2)).sum();
            square.sqrt() <= radius
        })
    };
    let changes = summary.block_history(from, to, &anew, is_near)?;
    let changes: Vec<_> =
        changes.into_iter().enumerate().map(|(number, change)| Numbered { number, change }).collect();
    page(&changes, |one| one.number.to_string(), args)
}

impl Core {
    /// Before something is deleted. What a person has open in the editor, or is making a video of, is only for a person to
    /// delete; then the games close it (spec 14).
    pub(super) fn close_in_games(
        &self,
        who: &Actor,
        recording: Option<RecordingId>,
        scenes: &[teseract_core::SceneId],
        name: &str,
    ) -> Result<(), Error> {
        let open = self.players.editing(recording, scenes);
        // A video goes with its scene.
        let drawn = self.exports().is_some_and(|exports| {
            exports.jobs().iter().any(|job| super::videos::is_persons(job) && scenes.contains(&job.scene_id))
        });
        if open.is_empty() && !drawn {
            return Ok(());
        }
        if game_for(who, Wish::Interrupt).is_none() {
            return Err(Error::InUse { name: name.to_owned() });
        }
        for game in open.iter().filter(|_| recording.is_some()) {
            let by = who.clone();
            if let Err(error) = ask_main(game, |id| ToGame::CloseRecording { id, by }) {
                // It is deleted all the same. The game finds out when it reads on.
                self.log.line(format!("a game did not close a recording that is being deleted: {error}"));
            }
        }
        Ok(())
    }
}

/// `not_found` for something that was named.
pub(super) fn missing(what: Item, id: impl ToString) -> Error {
    Error::NotFound { what, id: id.to_string() }
}
