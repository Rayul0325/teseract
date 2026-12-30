//! Scenes, turns, tracks, keyframes, undo, and the camera in numbers.

use std::collections::BTreeMap;

use serde::Serialize;
use serde_json::{Value, json};
use teseract_core::{
    Actor, CameraState, EaseShape, ExportSettings, HistoryEntry, KeyframeId, RecordingId, Scene, SceneId,
    Thing, Timestamp, ToolSpec, TrackId, Turn, TurnId, tool,
};
use teseract_core::{Error, Item, Surface, Text, Track};
use teseract_link::Library;
use teseract_timeline::{
    Graph, NewTrack, RangeEdit, SceneCamera, SceneEditor, Stays, Touched, TrackEdit, TrackPut, ai_turn,
    made_by_ai, read_visible, touched, track_graph,
};

use super::recordings::missing;
use super::{Answer, Caller, Handler, check_tick, page};
use crate::args::{Args, in_track};
use crate::scenes::new_name;
use crate::service::Core;

pub(super) const TOOLS: &[(&str, Handler)] = &[
    ("scenes_list", list),
    ("scene_get", get),
    ("scene_create", create),
    ("scene_copy", copy),
    ("scene_rename", rename),
    ("scene_set_range", set_range),
    ("scene_set_export_settings", set_export_settings),
    ("scene_set_visible", set_visible),
    ("scene_delete", delete),
    ("turn_take", turn_take),
    ("turn_release", turn_release),
    ("turn_status", turn_status),
    ("track_add", track_add),
    ("track_update", track_update),
    ("track_remove", track_remove),
    ("keyframe_set", keyframe_set),
    ("keyframe_remove", keyframe_remove),
    ("keyframes_set_bulk", keyframes_set_bulk),
    ("keyframes_stretch", keyframes_stretch),
    ("keyframes_ease", keyframes_ease),
    ("keyframes_one_speed", keyframes_one_speed),
    ("track_graph", graph),
    ("tracks_put", tracks_put),
    ("track_add_with_keyframes", track_add_with_keyframes),
    ("keyframes_remove_bulk", keyframes_remove_bulk),
    ("keyframe_add", keyframe_add),
    ("undo", undo),
    ("redo", redo),
    ("undo_ai_turn", undo_ai_turn),
    ("camera_at", camera_at),
];

/// The latest steps of the history that `scene_get` shows. Enough to see who did what, and small enough to read.
const STEPS: usize = 50;
/// Moments in one question.
pub(super) const MOST_MOMENTS: usize = 5000;

/// One scene in a list.
#[derive(Serialize)]
struct Short<'a> {
    id: SceneId,
    recording_id: RecordingId,
    name: &'a str,
    created_by: &'a Actor,
    start_tick: u64,
    in_point: Option<f64>,
    out_point: Option<f64>,
    track_count: usize,
    turn: Turn,
}

/// A turn as everybody may see it. How the core notices that its holder is gone is no news for anybody.
fn shown(turn: &Turn) -> Turn {
    Turn { connected: false, ..turn.clone() }
}

impl<'a> From<&'a Scene> for Short<'a> {
    fn from(scene: &'a Scene) -> Self {
        Self {
            id: scene.id,
            recording_id: scene.recording_id,
            name: &scene.name,
            created_by: &scene.created_by,
            start_tick: scene.start_tick,
            in_point: scene.in_point,
            out_point: scene.out_point,
            track_count: scene.tracks.len(),
            turn: shown(&scene.turn),
        }
    }
}

/// A whole scene. The history is without what only undo and redo understand.
#[derive(Serialize)]
struct Whole<'a> {
    #[serde(flatten)]
    short: Short<'a>,
    tracks: &'a [Track],
    visible: &'a BTreeMap<Thing, bool>,
    export_settings: &'a ExportSettings,
    history: Vec<Step<'a>>,
    /// How many steps there are in all.
    history_count: usize,
    /// Only for the editor: the turn that `undo_ai_turn` would take back now, if that would change anything.
    #[serde(skip_serializing_if = "Option::is_none")]
    ai_turn: Option<TurnId>,
    /// Only for the editor: the keyframes that an AI was the last to touch.
    #[serde(skip_serializing_if = "Option::is_none")]
    by_ai: Option<Vec<KeyframeId>>,
    /// Only for the editor: the bitrate of a video if the settings leave it open.
    #[serde(skip_serializing_if = "Option::is_none")]
    automatic_mbps: Option<f64>,
}

#[derive(Serialize)]
struct Step<'a> {
    by: &'a Actor,
    at: Timestamp,
    turn_id: TurnId,
    action: &'a str,
    undone: bool,
    /// What it touched. Only for the editor, which tells people in words what each step did. For an AI it would be long.
    #[serde(skip_serializing_if = "Option::is_none")]
    parts: Option<Vec<Touched>>,
}

impl<'a> From<&'a HistoryEntry> for Step<'a> {
    fn from(entry: &'a HistoryEntry) -> Self {
        let HistoryEntry { by, at, turn_id, action, undone, .. } = entry;
        Self { by, at: *at, turn_id: *turn_id, action, undone: *undone, parts: None }
    }
}

fn whole(core: &Core, scene: &Scene, caller: &Caller) -> Result<Answer, Error> {
    let history = &scene.history;
    let editor = caller.way == Surface::Editor;
    let step = |entry| Step { parts: editor.then(|| touched(entry)), ..Step::from(entry) };
    let mut last = history.len();
    if editor {
        // Somebody may have undone a lot. What the next undo and the next redo do has to be among them.
        let done = history.iter().position(|entry| entry.undone).unwrap_or(last);
        last = last.min(done + STEPS);
    }
    let shown = if editor { 2 * STEPS } else { STEPS };
    Answer::of(Whole {
        short: scene.into(),
        tracks: &scene.tracks,
        visible: &scene.visible,
        export_settings: &scene.export_settings,
        history: history[last.saturating_sub(shown)..last].iter().map(step).collect(),
        history_count: history.len(),
        ai_turn: if editor { ai_turn(scene) } else { None },
        by_ai: editor.then(|| made_by_ai(scene)),
        automatic_mbps: editor.then(|| {
            teseract_render::bitrate_for(
                &scene.export_settings,
                core.settings().advanced.bitrate_mbps_at_1080p60,
            )
        }),
    })
}

fn list(core: &Core, _: &Caller, args: &Args) -> Result<Answer, Error> {
    let recording = args.get("recording_id")?;
    core.store.recording(recording)?;
    let (scenes, problems) = core.scenes.of_recording(recording)?;
    for problem in &problems {
        core.log.line(format!("scenes_list: {problem}"));
    }
    let short: Vec<Short<'_>> = scenes.iter().map(|scene| Short::from(&**scene)).collect();
    page(&short, |scene| scene.id.to_string(), args)
}

fn get(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    whole(core, &core.scenes.get(args.get("scene_id")?)?.0, caller)
}

/// The name as it was given, or the first free one.
fn name_for(
    core: &Core,
    caller: &Caller,
    recording: RecordingId,
    given: Option<String>,
) -> Result<String, Error> {
    match given.map(|name| name.trim().to_owned()).filter(|name| !name.is_empty()) {
        Some(name) => Ok(name),
        None => Ok(new_name(&core.scenes.of_recording(recording)?.0, core.language_of_names(caller.game))),
    }
}

fn create(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let recording: RecordingId = args.get("recording_id")?;
    let info = core.store.recording(recording)?;
    let start_tick = args.find("start_tick")?.unwrap_or(0);
    if start_tick > 0 {
        check_tick(start_tick, info.duration_ticks)?;
    }
    let scene = core.scenes.create(Scene {
        id: SceneId::random(),
        recording_id: recording,
        name: name_for(core, caller, recording, args.find("name")?)?,
        created_by: caller.who.clone(),
        start_tick,
        in_point: None,
        out_point: None,
        tracks: Vec::new(),
        visible: BTreeMap::new(),
        export_settings: ExportSettings::default(),
        turn: Turn::free(Timestamp::now()),
        history: Vec::new(),
    })?;
    core.tell_library(Library::Scenes);
    whole(core, &scene, caller)
}

fn copy(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let (old, _) = core.scenes.get(args.get("scene_id")?)?;
    let scene = core.scenes.create(Scene {
        id: SceneId::random(),
        name: name_for(core, caller, old.recording_id, args.find("name")?)?,
        created_by: caller.who.clone(),
        turn: Turn::free(Timestamp::now()),
        history: Vec::new(),
        ..(*old).clone()
    })?;
    core.tell_library(Library::Scenes);
    whole(core, &scene, caller)
}

/// Changes a scene for whoever calls.
fn edit<T>(
    core: &Core,
    caller: &Caller,
    args: &Args,
    change: impl FnOnce(&mut SceneEditor<'_>) -> Result<T, Error>,
) -> Result<(T, std::sync::Arc<Scene>), Error> {
    core.scenes.edit(args.get("scene_id")?, &caller.who, core.rules(), change)
}

fn rename(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let name: String = args.get("name")?;
    let ((), scene) = edit(core, caller, args, |scene| scene.rename(&name))?;
    core.tell_library(Library::Scenes);
    Answer::of(Short::from(&*scene))
}

fn set_range(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let start_tick = args.find("start_tick")?;
    if let Some(tick) = start_tick.filter(|tick| *tick > 0) {
        let (scene, _) = core.scenes.get(args.get("scene_id")?)?;
        check_tick(tick, core.store.recording(scene.recording_id)?.duration_ticks)?;
    }
    let change = RangeEdit {
        start_tick,
        in_point: args.find_or_null("in_point")?,
        out_point: args.find_or_null("out_point")?,
    };
    let ((), scene) = edit(core, caller, args, |scene| scene.set_range(change))?;
    Answer::of(Short::from(&*scene))
}

fn set_export_settings(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let settings = args.raw("settings");
    let ((), scene) = edit(core, caller, args, |scene| scene.set_export_settings(&settings))?;
    core.get_video_ready(scene.id);
    Answer::of(json!({ "scene_id": scene.id, "export_settings": scene.export_settings }))
}

fn set_visible(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let visible = read_visible(&args.raw("visible"))?;
    let single: Vec<_> = visible.iter().filter_map(|(thing, _)| Some((thing, thing.uuid()?))).collect();
    if !single.is_empty() {
        let (scene, _) = core.scenes.get(args.get("scene_id")?)?;
        let summary = core.summary(scene.recording_id)?;
        let recorder = summary.recorder(0)?.map(|one| one.uuid);
        for (thing, uuid) in single {
            // What is in the scene already can always be changed or taken back.
            let known = recorder == Some(uuid) || scene.visible.contains_key(thing);
            if !known && summary.entity_spans(uuid).is_empty() {
                return Err(missing(Item::Entity, uuid));
            }
        }
    }
    let ((), scene) = edit(core, caller, args, |scene| scene.set_visible(visible))?;
    Answer::of(json!({ "scene_id": scene.id, "visible": scene.visible }))
}

fn delete(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let id: SceneId = args.get("scene_id")?;
    let videos = core.videos()?;
    let item = core.scenes.delete(id, &caller.who, core.rules(), |scene| {
        core.close_in_games(&caller.who, None, &[id], &scene.name)?;
        let item = core.store.trash_scene(id)?;
        videos.scene_deleted(id);
        Ok(item)
    })?;
    for watches in core.players.watches() {
        watches.scene_changed(id);
    }
    core.tell_library(Library::Scenes);
    core.tell_library(Library::Trash);
    Answer::of(json!({ "item": item }))
}

// Turns

fn turn(scene: SceneId, turn: &Turn) -> Result<Answer, Error> {
    let mut answer = Answer::of(shown(turn))?;
    if let Value::Object(fields) = &mut answer.value {
        fields.insert("scene_id".to_owned(), json!(scene));
    }
    Ok(answer)
}

fn turn_take(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let id = args.get("scene_id")?;
    turn(id, &core.scenes.take(id, &caller.who, caller.presence, core.rules())?)
}

fn turn_release(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let id = args.get("scene_id")?;
    turn(id, &core.scenes.release(id, &caller.who)?)
}

fn turn_status(core: &Core, _: &Caller, args: &Args) -> Result<Answer, Error> {
    let id = args.get("scene_id")?;
    turn(id, &core.scenes.turn_of(id, core.rules())?)
}

// Tracks and keyframes

fn find_track(scene: &Scene, id: TrackId) -> Result<&Track, Error> {
    scene.tracks.iter().find(|track| track.id == id).ok_or_else(|| missing(Item::Track, id))
}

/// The track without its keyframes: whoever only wants to turn one off need not read them all again.
fn track(scene: &Scene, id: TrackId) -> Result<Answer, Error> {
    let found = find_track(scene, id)?;
    let order = scene.tracks.iter().position(|track| track.id == id);
    Answer::of(json!({
        "track_id": id,
        "scene_id": scene.id,
        "kind": found.kind(),
        "name": found.name,
        "color": found.color,
        "order": order,
        "enabled": found.enabled,
        "settings": found.settings.to_json(),
        "keyframe_count": found.keyframes.len(),
    }))
}

fn new_track(args: &Args) -> Result<NewTrack, Error> {
    Ok(NewTrack {
        id: TrackId::random(),
        kind: args.get("kind")?,
        settings: args.raw("settings"),
        name: args.find("name")?,
        color: args.find_parsed("color")?,
    })
}

/// The tool that takes a single keyframe, with the same fields as an entry of a list.
fn one_keyframe() -> Result<&'static ToolSpec, Error> {
    tool("keyframe_set").ok_or_else(|| Error::internal("keyframe_set is gone"))
}

/// One entry of `tracks_put`, and the id of its track.
fn track_put(args: &Args) -> Result<(TrackId, TrackPut), Error> {
    let there: Option<TrackId> = args.find("track_id")?;
    let more = ["kind", "settings", "name", "color"].iter().any(|name| !args.raw(name).is_null());
    let kind = !args.raw("kind").is_null();
    let (id, new) = match there {
        Some(id) if !more => (id, None),
        None if kind => {
            let new = new_track(args)?;
            (new.id, Some(new))
        }
        _ => {
            return Err(Error::invalid(
                Text::new(
                    "이미 있는 트랙인지 새 트랙인지 알 수 없어요.",
                    "It is not clear whether this track is there or new.",
                ),
                Text::new(
                    "이미 있는 트랙은 track_id만, 새 트랙은 track_id 없이 kind를 넣어 주세요.",
                    "Give only track_id for a track that is there, or kind without track_id for a new one.",
                ),
            ));
        }
    };
    let stays = Stays {
        until: args.find("stays_until")?,
        holds: args.find("holds")?.unwrap_or(false),
        from: args.find("stays_from")?,
    };
    Ok((id, TrackPut { new, keyframes: args.keyframes_of(id, one_keyframe()?)?, stays }))
}

fn put_tracks(
    core: &Core,
    caller: &Caller,
    args: &Args,
    tracks: Vec<(TrackId, TrackPut)>,
) -> Result<Vec<Value>, Error> {
    let (ids, tracks): (Vec<_>, Vec<_>) = tracks.into_iter().unzip();
    let (keyframes, _) = edit(core, caller, args, |scene| scene.tracks_put(tracks, KeyframeId::random))?;
    let put = ids.into_iter().zip(keyframes);
    Ok(put.map(|(id, keyframes)| json!({ "track_id": id, "keyframe_ids": keyframes })).collect())
}

/// Only for the editor.
fn tracks_put(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let tracks = args.tracks()?.into_iter().enumerate();
    let tracks = tracks.map(|(at, track)| track_put(&track).map_err(|error| in_track(at, error)));
    let tracks = tracks.collect::<Result<_, _>>()?;
    Answer::of(json!({ "tracks": put_tracks(core, caller, args, tracks)? }))
}

/// Only for the editor of an earlier mod, and for what it could not send: `tracks_put` with one new track.
fn track_add_with_keyframes(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let put = put_tracks(core, caller, args, vec![track_put(args)?])?;
    Answer::of(put.first())
}

fn track_add(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let new = new_track(args)?;
    let id = new.id;
    let ((), scene) = edit(core, caller, args, |scene| scene.track_add(new))?;
    track(&scene, id)
}

fn track_update(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let id = args.get("track_id")?;
    let change = TrackEdit {
        name: args.find("name")?,
        color: args.find_parsed("color")?,
        order: args.find("order")?,
        enabled: args.find("enabled")?,
        settings: args.find("settings")?,
    };
    let ((), scene) = edit(core, caller, args, |scene| scene.track_update(id, change))?;
    track(&scene, id)
}

fn track_remove(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let id = args.get("track_id")?;
    edit(core, caller, args, |scene| scene.track_remove(id))?;
    Answer::of(json!({ "track_id": id, "removed": true }))
}

fn keyframe_set(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let keyframe = args.keyframe()?;
    let (id, scene) =
        edit(core, caller, args, |scene| scene.keyframe_set(keyframe.clone(), KeyframeId::random()))?;
    let set = find_track(&scene, keyframe.track_id)?.keyframes.iter().find(|one| one.id == id);
    Answer::of(json!({ "keyframe_id": id, "track_id": keyframe.track_id, "keyframe": set }))
}

/// Only for the editor.
fn keyframe_add(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let (track, t) = (args.get("track_id")?, args.get("t")?);
    let (id, _) = edit(core, caller, args, |scene| scene.keyframe_add(track, t, KeyframeId::random()))?;
    Answer::of(json!({ "keyframe_id": id, "track_id": track }))
}

fn keyframes_set_bulk(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let keyframes = args.keyframes(one_keyframe()?)?;
    let (ids, _) = edit(core, caller, args, |scene| scene.keyframes_set_bulk(keyframes, KeyframeId::random))?;
    Answer::of(json!({ "keyframe_ids": ids }))
}

fn keyframes_stretch(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let ids: Vec<KeyframeId> = args.get("keyframe_ids")?;
    let (pivot, factor) = (args.get("pivot")?, args.get("factor")?);
    edit(core, caller, args, |scene| scene.keyframes_stretch(&ids, pivot, factor))?;
    Answer::of(json!({ "keyframe_ids": ids }))
}

fn keyframes_ease(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let ids: Vec<KeyframeId> = args.get("keyframe_ids")?;
    let shape = args.get("shape")?;
    let (shaped, _) = edit(core, caller, args, |scene| scene.keyframes_ease(&ids, shape))?;
    Answer::of(json!({ "keyframe_ids": shaped, "shape": shape }))
}

fn keyframes_one_speed(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let ids: Vec<KeyframeId> = args.get("keyframe_ids")?;
    let (all, _) = edit(core, caller, args, |scene| scene.keyframes_one_speed(&ids))?;
    let all = all.into_iter().map(|(id, t)| json!({ "keyframe_id": id, "t": t })).collect::<Vec<_>>();
    Answer::of(json!({ "keyframes": all }))
}

/// Only for the editor.
fn graph(core: &Core, _: &Caller, args: &Args) -> Result<Answer, Error> {
    #[derive(Serialize)]
    struct Drawn {
        #[serde(flatten)]
        graph: Graph,
        shape: Option<EaseShape>,
    }
    let (scene, _) = core.scenes.get(args.get("scene_id")?)?;
    let changes = if args.raw("keyframes").is_null() { Vec::new() } else { args.keyframes(one_keyframe()?)? };
    let steps = args.find("steps")?.unwrap_or(64).min(1000);
    let ends = (args.get("from")?, args.get("to")?);
    let picked: Vec<KeyframeId> = args.find("picked")?.unwrap_or_default();
    let (graph, shape) = track_graph(&scene, args.get("track_id")?, ends, &picked, changes, steps)?;
    Answer::of(Drawn { graph, shape })
}

fn keyframe_remove(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let id = args.get("keyframe_id")?;
    edit(core, caller, args, |scene| scene.keyframe_remove(id))?;
    Answer::of(json!({ "keyframe_id": id, "removed": true }))
}

/// Only for the editor.
fn keyframes_remove_bulk(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let ids: Vec<KeyframeId> = args.get("keyframe_ids")?;
    edit(core, caller, args, |scene| scene.keyframes_remove(&ids))?;
    Answer::of(json!({ "keyframe_ids": ids, "removed": true }))
}

// Undo

/// The step that was undone or done again.
fn step(entry: &HistoryEntry) -> Value {
    json!(Step::from(entry))
}

fn undo(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let (undone, _) = edit(core, caller, args, |scene| scene.undo().map(step))?;
    Answer::of(json!({ "step": undone }))
}

fn redo(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let (redone, _) = edit(core, caller, args, |scene| scene.redo().map(step))?;
    Answer::of(json!({ "step": redone }))
}

fn undo_ai_turn(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let turn_id = args.find("turn_id")?;
    let (cancelled, _) = edit(core, caller, args, |scene| scene.undo_ai_turn(turn_id))?;
    Answer::of(cancelled)
}

// The camera

fn camera_at(core: &Core, _: &Caller, args: &Args) -> Result<Answer, Error> {
    #[derive(Serialize)]
    struct At {
        t: f64,
        #[serde(flatten)]
        camera: CameraState,
    }
    let (scene, _) = core.scenes.get(args.get("scene_id")?)?;
    let times: Vec<f64> = args.get("t")?;
    super::videos::check_moments(times.len(), MOST_MOMENTS)?;
    let camera =
        SceneCamera::new(&scene, core.summary(scene.recording_id)?, core.settings().advanced.default_fov);
    let all: Vec<_> = times.into_iter().map(|t| At { t, camera: camera.at(t) }).collect();
    super::all(&all)
}
