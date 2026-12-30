//! What a scene is made of, piece by piece, and the steps that changed it.
//!
//! A step lists the pieces it changed with their value before and after, as JSON. Undo writes the values from
//! before, redo the ones from after. Steps are found by comparing the scene before and after an edit, so an
//! edit cannot forget to record something.
//!
//! Undo and redo do not add a step. They mark the step they moved, with who did it and in which turn, so that
//! `undo_ai_turn` can take back an undo as well. The next edit normally drops the steps that were undone. If
//! that would lose something of someone else, they stay, followed by steps named `undo` that say the same.

use std::collections::{BTreeMap, BTreeSet, HashMap, HashSet};

use serde::de::DeserializeOwned;
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value, json};
use teseract_core::{
    Actor, Error, ExportSettings, HistoryEntry, Keyframe, KeyframeId, Scene, Thing, Timestamp, Track,
    TrackId, TrackKind, TrackSettings, TurnId,
};

use crate::Stamp;

/// One piece of a scene that is changed, undone and kept as a whole.
#[derive(Debug, Clone, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(tag = "part", rename_all = "snake_case")]
#[allow(missing_docs)]
pub enum ScenePart {
    Name,
    StartTick,
    /// `in_point` and `out_point`.
    Range,
    /// One field of the export settings.
    ExportSetting {
        name: String,
    },
    /// Whether one thing is shown. `null` if nobody chose.
    Visible {
        thing: Thing,
    },
    /// Whether the track exists. When it comes or goes, its keyframes come or go with it.
    Track {
        track_id: TrackId,
    },
    TrackName {
        track_id: TrackId,
    },
    TrackColor {
        track_id: TrackId,
    },
    TrackEnabled {
        track_id: TrackId,
    },
    TrackSettings {
        track_id: TrackId,
    },
    /// The order of all tracks.
    TrackOrder,
    Keyframe {
        track_id: TrackId,
        keyframe_id: KeyframeId,
    },
    /// Both keyframes of a `timelapse` track. They only make sense together.
    Timelapse {
        track_id: TrackId,
    },
}

impl ScenePart {
    /// The track this is a piece of.
    pub fn track_id(&self) -> Option<TrackId> {
        match self {
            Self::Track { track_id }
            | Self::TrackName { track_id }
            | Self::TrackColor { track_id }
            | Self::TrackEnabled { track_id }
            | Self::TrackSettings { track_id }
            | Self::Keyframe { track_id, .. }
            | Self::Timelapse { track_id } => Some(*track_id),
            Self::Name
            | Self::StartTick
            | Self::Range
            | Self::ExportSetting { .. }
            | Self::Visible { .. }
            | Self::TrackOrder => None,
        }
    }
}

/// One piece before and after. `null` for what is not there.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub(crate) struct PartChange {
    #[serde(flatten)]
    pub part: ScenePart,
    pub before: Value,
    pub after: Value,
    /// It was changed only so that another change moves nothing else. Nobody chose the new value, so the piece still
    /// belongs to whoever made it.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub follows: bool,
}

impl PartChange {
    /// The same change the other way round.
    pub(crate) fn reversed(self) -> Self {
        Self { part: self.part, before: self.after, after: self.before, follows: self.follows }
    }
}

/// `HistoryEntry::change`
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub(crate) struct Change {
    pub changes: Vec<PartChange>,
    /// Its place in time among all steps and moves of the scene.
    pub number: u64,
    /// The number of the step that this one took back, if it is an undo that became a step.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub undoes: Option<u64>,
    /// Every undo and redo of this step that still matters, by turns: undo, redo, undo and so on.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub moves: Vec<Move>,
    /// Only in the oldest step: turns that did something that fell out of the history.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub cut_turns: Vec<TurnId>,
}

/// One undo or redo of a step.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub(crate) struct Move {
    pub number: u64,
    pub by: Actor,
    pub at: Timestamp,
    pub turn_id: TurnId,
}

/// How a step changed one piece of the scene.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "snake_case")]
#[allow(missing_docs)]
pub enum Touch {
    Added,
    Removed,
    /// A keyframe went to another moment.
    Moved,
    Changed,
}

/// One piece that a step touched, for somebody who reads the history.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct Touched {
    /// The piece.
    #[serde(flatten)]
    pub part: ScenePart,
    /// What happened to it.
    pub how: Touch,
    /// The name of a track that came or went.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub name: Option<String>,
}

/// What a step touched. Empty if nobody can read it any more.
pub fn touched(entry: &HistoryEntry) -> Vec<Touched> {
    let changes = Change::read(entry).map(|change| change.changes).unwrap_or_default();
    let touched = |PartChange { part, before, after, .. }: PartChange| {
        let is_keyframe = matches!(part, ScenePart::Keyframe { .. });
        let how = match (before.is_null(), after.is_null()) {
            (true, false) => Touch::Added,
            (false, true) => Touch::Removed,
            _ if is_keyframe && before.get("t") != after.get("t") => Touch::Moved,
            _ => Touch::Changed,
        };
        let is_track = matches!(part, ScenePart::Track { .. });
        let track = if after.is_null() { &before } else { &after };
        let name = track.get("name").and_then(Value::as_str).filter(|_| is_track).map(str::to_owned);
        Touched { part, how, name }
    };
    changes.into_iter().map(touched).collect()
}

/// Whether an AI made or moved any of these steps.
pub(crate) fn has_ai(history: &[HistoryEntry]) -> bool {
    let is_ai = |by: &Actor| matches!(by, Actor::Ai(_));
    history.iter().any(|entry| is_ai(&entry.by) || Head::read(entry).moves.iter().any(|m| is_ai(&m.by)))
}

/// The keyframes of the scene that an AI was the last to touch, as far as it was not undone.
///
/// Looks only at the names of the pieces: their values can be many, and this is asked after every change.
pub fn made_by_ai(scene: &Scene) -> Vec<KeyframeId> {
    fn id(from: &Value, name: &str) -> Option<teseract_core::Uuid> {
        from.get(name)?.as_str()?.parse().ok()
    }
    let mut last: HashMap<KeyframeId, bool> = HashMap::new();
    for entry in scene.history.iter().rev().filter(|entry| !entry.undone) {
        let by_ai = matches!(entry.by, Actor::Ai(_));
        for change in entry.change.get("changes").and_then(Value::as_array).into_iter().flatten() {
            if change.get("follows") == Some(&Value::Bool(true)) {
                continue;
            }
            let mut touch = |id| {
                last.entry(KeyframeId(id)).or_insert(by_ai);
            };
            match change.get("part").and_then(Value::as_str) {
                Some("keyframe") => id(change, "keyframe_id").into_iter().for_each(&mut touch),
                Some(part @ ("track" | "timelapse")) => {
                    let after = change.get("after");
                    let all =
                        if part == "track" { after.and_then(|track| track.get("keyframes")) } else { after };
                    let all = all.and_then(Value::as_array).into_iter().flatten();
                    all.filter_map(|keyframe| id(keyframe, "id")).for_each(&mut touch);
                }
                _ => {}
            }
        }
    }
    let all = scene.tracks.iter().flat_map(|track| &track.keyframes);
    all.map(|keyframe| keyframe.id).filter(|id| last.get(id) == Some(&true)).collect()
}

impl Change {
    pub(crate) fn read(entry: &HistoryEntry) -> Result<Self, Error> {
        read(entry.change.clone())
    }
}

/// The small part of a [`Change`], read without the values, which can be many.
#[derive(Default, Deserialize)]
struct Head {
    number: u64,
    #[serde(default)]
    undoes: Option<u64>,
    #[serde(default)]
    moves: Vec<Move>,
    #[serde(default)]
    cut_turns: Vec<TurnId>,
}

impl Head {
    /// A step that cannot be read counts as a very old one. It must not stand in the way of new edits.
    fn read(entry: &HistoryEntry) -> Self {
        Self::deserialize(&entry.change).unwrap_or_default()
    }

    /// The turns that made or moved the step.
    fn turns(&self, entry: &HistoryEntry) -> impl Iterator<Item = TurnId> {
        self.moves.iter().map(|m| m.turn_id).chain([entry.turn_id])
    }
}

/// The number of the latest step or move.
fn newest<'a>(heads: impl IntoIterator<Item = &'a Head>) -> u64 {
    heads.into_iter().map(|h| h.moves.last().map_or(h.number, |m| m.number)).max().unwrap_or_default()
}

/// Everything of a scene that edits change and undo brings back.
#[derive(Clone, PartialEq)]
pub(crate) struct Content {
    pub name: String,
    pub start_tick: u64,
    pub range: Range,
    pub export_settings: ExportSettings,
    pub visible: BTreeMap<Thing, bool>,
    pub tracks: Vec<Track>,
}

#[derive(Clone, Copy, PartialEq, Serialize, Deserialize)]
pub(crate) struct Range {
    pub in_point: Option<f64>,
    pub out_point: Option<f64>,
}

fn read<T: DeserializeOwned>(value: Value) -> Result<T, Error> {
    serde_json::from_value(value).map_err(|e| Error::internal(format!("unreadable history: {e}")))
}

fn write(value: impl Serialize) -> Result<Value, Error> {
    serde_json::to_value(value).map_err(Error::internal)
}

fn fields(settings: &ExportSettings) -> Result<Map<String, Value>, Error> {
    read(write(settings)?)
}

fn order(tracks: &[Track]) -> Vec<TrackId> {
    tracks.iter().map(|t| t.id).collect()
}

impl Content {
    pub(crate) fn of(scene: &Scene) -> Self {
        Self {
            name: scene.name.clone(),
            start_tick: scene.start_tick,
            range: Range { in_point: scene.in_point, out_point: scene.out_point },
            export_settings: scene.export_settings,
            visible: scene.visible.clone(),
            tracks: scene.tracks.clone(),
        }
    }

    pub(crate) fn put_into(self, scene: &mut Scene) {
        scene.name = self.name;
        scene.start_tick = self.start_tick;
        scene.in_point = self.range.in_point;
        scene.out_point = self.range.out_point;
        scene.export_settings = self.export_settings;
        scene.visible = self.visible;
        scene.tracks = self.tracks;
    }

    pub(crate) fn order(&self) -> Vec<TrackId> {
        order(&self.tracks)
    }

    pub(crate) fn track(&self, id: TrackId) -> Option<&Track> {
        self.tracks.iter().find(|t| t.id == id)
    }

    /// The present value of a piece. `null` if it is not there.
    pub(crate) fn get(&self, part: &ScenePart) -> Result<Value, Error> {
        match part {
            ScenePart::Name => write(&self.name),
            ScenePart::StartTick => write(self.start_tick),
            ScenePart::Range => write(self.range),
            ScenePart::ExportSetting { name } => {
                Ok(fields(&self.export_settings)?.remove(name).unwrap_or_default())
            }
            ScenePart::Visible { thing } => write(self.visible.get(thing)),
            ScenePart::TrackOrder => write(self.order()),
            _ => part.track_id().and_then(|id| self.track(id)).map_or(Ok(Value::Null), |t| get(t, part)),
        }
    }

    /// Writes a value from the history back.
    pub(crate) fn set(&mut self, part: &ScenePart, value: Value) -> Result<(), Error> {
        match part {
            ScenePart::Name => self.name = read(value)?,
            ScenePart::StartTick => self.start_tick = read(value)?,
            ScenePart::Range => self.range = read(value)?,
            ScenePart::ExportSetting { name } => {
                let mut settings = fields(&self.export_settings)?;
                settings.insert(name.clone(), value);
                self.export_settings = read(Value::Object(settings))?;
            }
            ScenePart::Visible { thing } => {
                match read(value)? {
                    Some(shown) => self.visible.insert(thing.clone(), shown),
                    None => self.visible.remove(thing),
                };
            }
            ScenePart::TrackOrder => {
                let order: Vec<TrackId> = read(value)?;
                let place = |t: &Track| order.iter().position(|id| *id == t.id).unwrap_or(order.len());
                self.tracks.sort_by_key(place);
            }
            ScenePart::Track { track_id } => {
                let track: Option<Track> = read(value)?;
                self.tracks.retain(|t| t.id != *track_id);
                self.tracks.extend(track);
            }
            _ => {
                let track = part.track_id().and_then(|id| self.tracks.iter_mut().find(|t| t.id == id));
                let track =
                    track.ok_or_else(|| Error::internal("the history names a track that is not there"))?;
                match part {
                    ScenePart::TrackName { .. } => track.name = read(value)?,
                    ScenePart::TrackColor { .. } => track.color = read(value)?,
                    ScenePart::TrackEnabled { .. } => track.enabled = read(value)?,
                    ScenePart::TrackSettings { .. } => {
                        track.settings = TrackSettings::new(track.kind(), value)?;
                    }
                    ScenePart::Timelapse { .. } => {
                        track.keyframes = read::<Option<_>>(value)?.unwrap_or_default();
                    }
                    ScenePart::Keyframe { keyframe_id, .. } => {
                        track.keyframes.retain(|k| k.id != *keyframe_id);
                        if let Some(keyframe) = read(value)? {
                            insert(&mut track.keyframes, keyframe);
                        }
                    }
                    _ => {}
                }
            }
        }
        Ok(())
    }
}

/// The value of a piece of this track.
pub(crate) fn get(track: &Track, part: &ScenePart) -> Result<Value, Error> {
    match part {
        ScenePart::Track { .. } => write(track),
        ScenePart::TrackName { .. } => write(&track.name),
        ScenePart::TrackColor { .. } => write(&track.color),
        ScenePart::TrackEnabled { .. } => write(track.enabled),
        ScenePart::TrackSettings { .. } => Ok(track.settings.to_json()),
        ScenePart::Timelapse { .. } => write(&track.keyframes),
        ScenePart::Keyframe { keyframe_id, .. } => {
            write(track.keyframes.iter().find(|k| k.id == *keyframe_id))
        }
        _ => Ok(Value::Null),
    }
}

/// Puts a keyframe at its place in time.
pub(crate) fn insert(keyframes: &mut Vec<Keyframe>, keyframe: Keyframe) {
    let place = keyframes.partition_point(|k| k.t <= keyframe.t);
    keyframes.insert(place, keyframe);
}

/// Every piece that differs. The order of the tracks comes last, because the tracks must be there first.
pub(crate) fn compare(before: &Content, after: &Content) -> Result<Vec<PartChange>, Error> {
    let mut parts = Vec::new();
    if before.name != after.name {
        parts.push(ScenePart::Name);
    }
    if before.start_tick != after.start_tick {
        parts.push(ScenePart::StartTick);
    }
    if before.range != after.range {
        parts.push(ScenePart::Range);
    }
    if before.export_settings != after.export_settings {
        let new = fields(&after.export_settings)?;
        let changed = fields(&before.export_settings)?.into_iter().filter(|(k, v)| new.get(k) != Some(v));
        parts.extend(changed.map(|(name, _)| ScenePart::ExportSetting { name }));
    }
    let things: BTreeSet<&Thing> = before.visible.keys().chain(after.visible.keys()).collect();
    let changed = things.into_iter().filter(|thing| before.visible.get(thing) != after.visible.get(thing));
    parts.extend(changed.map(|thing| ScenePart::Visible { thing: thing.clone() }));
    for old in &before.tracks {
        match after.track(old.id) {
            Some(new) => compare_track(old, new, &mut parts),
            None => parts.push(ScenePart::Track { track_id: old.id }),
        }
    }
    let added = after.tracks.iter().filter(|t| before.track(t.id).is_none());
    parts.extend(added.map(|t| ScenePart::Track { track_id: t.id }));
    if before.order() != after.order() {
        parts.push(ScenePart::TrackOrder);
    }
    parts
        .into_iter()
        .map(|part| {
            Ok(PartChange { before: before.get(&part)?, after: after.get(&part)?, part, follows: false })
        })
        .collect()
}

/// Adds the pieces in which two states of a track differ.
pub(crate) fn compare_track(old: &Track, new: &Track, parts: &mut Vec<ScenePart>) {
    let track_id = old.id;
    if old.name != new.name {
        parts.push(ScenePart::TrackName { track_id });
    }
    if old.color != new.color {
        parts.push(ScenePart::TrackColor { track_id });
    }
    if old.enabled != new.enabled {
        parts.push(ScenePart::TrackEnabled { track_id });
    }
    if old.settings != new.settings {
        parts.push(ScenePart::TrackSettings { track_id });
    }
    if old.keyframes == new.keyframes {
        return;
    }
    if old.kind() == TrackKind::Timelapse {
        parts.push(ScenePart::Timelapse { track_id });
        return;
    }
    let by_id = |track: &Track| track.keyframes.iter().map(|k| (k.id, k.clone())).collect::<HashMap<_, _>>();
    let (before, after) = (by_id(old), by_id(new));
    let changed = old.keyframes.iter().filter(|k| after.get(&k.id) != Some(*k));
    let added = new.keyframes.iter().filter(|k| !before.contains_key(&k.id));
    parts.extend(changed.chain(added).map(|k| ScenePart::Keyframe { track_id, keyframe_id: k.id }));
}

/// Marks a step as undone or done again.
pub(crate) fn mark(history: &mut [HistoryEntry], place: usize, stamp: &Stamp) -> Result<(), Error> {
    let heads: Vec<Head> = history.iter().map(Head::read).collect();
    let newest = newest(&heads);
    let entry = &mut history[place];
    let mut change = Change::read(entry)?;
    // Undo and redo right after each other by the same one are as good as nothing.
    let same_one = |last: &Move| {
        last.turn_id == stamp.turn_id() || last.by == Actor::Human && *stamp.by() == Actor::Human
    };
    if change.moves.last().is_some_and(|last| last.number == newest && same_one(last)) {
        change.moves.pop();
    } else {
        let (by, at, turn_id) = (stamp.by().clone(), stamp.at(), stamp.turn_id());
        change.moves.push(Move { number: newest + 1, by, at, turn_id });
    }
    entry.change = write(change)?;
    entry.undone = !entry.undone;
    Ok(())
}

/// Whether nobody misses this undone step when `stamp` makes a new one. The person replaces what they undid
/// themselves, as everywhere. An AI only replaces what it did and undid in this very turn. And an undo by an AI
/// must stay, because its turn can be taken back.
fn may_go(entry: &HistoryEntry, head: &Head, stamp: &Stamp) -> bool {
    let own = |m: &Move| m.turn_id == entry.turn_id;
    match stamp.by() {
        Actor::Human => head.moves.iter().all(|m| own(m) || m.by == Actor::Human),
        Actor::Ai(_) => head.moves.iter().all(own) && entry.turn_id == stamp.turn_id(),
    }
}

/// Adds a step. Undone steps go or become steps for good, and the oldest steps above `limit` go.
pub(crate) fn push(
    history: &mut Vec<HistoryEntry>,
    stamp: &Stamp,
    action: &str,
    changes: Vec<PartChange>,
    limit: usize,
) -> Result<(), Error> {
    let mut heads: Vec<Head> = history.iter().map(Head::read).collect();
    let number = newest(&heads) + 1;
    let undone = history.iter().position(|e| e.undone).unwrap_or(history.len());
    let stay = (undone..history.len()).rfind(|i| !may_go(&history[*i], &heads[*i], stamp));
    let stay = stay.map_or(undone, |i| i + 1);

    // Where an undo that had become a step goes, the step it took back must still tell what happened to it.
    let mut told = HashSet::new();
    for i in (stay..history.len()).rev() {
        let Some(target) = (0..i).rfind(|t| Some(heads[*t].number) == heads[i].undoes) else { continue };
        let HistoryEntry { by, at, turn_id, .. } = &history[i];
        let undo = Move { number: heads[i].number, by: by.clone(), at: *at, turn_id: *turn_id };
        let moves = std::mem::take(&mut heads[i].moves);
        heads[target].moves.extend([undo].into_iter().chain(moves));
        heads[target].moves.sort_by_key(|m| m.number);
        told.insert(target);
    }

    // The steps that stay count as done, and what undid them follows, the last step first.
    let (mut again, mut undos) = (Vec::new(), Vec::new());
    for (entry, head) in history[undone..stay].iter().zip(&heads[undone..stay]).rev() {
        let mut change = Change { moves: head.moves.clone(), ..Change::read(entry)? };
        let last = change.moves.pop().ok_or_else(|| Error::internal("an undone step without its undo"))?;
        let undo = Change {
            changes: change.changes.iter().cloned().map(PartChange::reversed).collect(),
            number: last.number,
            undoes: Some(change.number),
            moves: Vec::new(),
            cut_turns: Vec::new(),
        };
        undos.push(step(last.by, last.at, last.turn_id, UNDO, undo)?);
        again.push(HistoryEntry { undone: false, change: write(change)?, ..entry.clone() });
    }
    let change = Change { changes, number, undoes: None, moves: Vec::new(), cut_turns: Vec::new() };
    let new = step(stamp.by().clone(), stamp.at(), stamp.turn_id(), action, change)?;

    // Nothing can fail from here on.
    for i in told.into_iter().filter(|i| *i < undone) {
        if let Some(change) = history[i].change.as_object_mut() {
            change.insert(MOVES.to_owned(), json!(heads[i].moves));
        }
    }
    history.truncate(undone);
    history.extend(again.into_iter().rev().chain(undos).chain([new]));
    let mut cut: Vec<TurnId> = heads.into_iter().flat_map(|h| h.cut_turns).collect();
    for entry in history.drain(..history.len().saturating_sub(limit)) {
        cut.extend(Head::read(&entry).turns(&entry));
    }
    // A turn that is gone altogether cannot be asked for any more.
    let known: HashSet<TurnId> =
        history.iter().flat_map(|e| Head::read(e).turns(e).collect::<Vec<_>>()).collect();
    let mut seen = HashSet::new();
    cut.retain(|id| known.contains(id) && seen.insert(*id));
    if let Some(change) = history.first_mut().and_then(|e| e.change.as_object_mut()) {
        change.remove(CUT_TURNS);
        if !cut.is_empty() {
            change.insert(CUT_TURNS.to_owned(), json!(cut));
        }
    }
    Ok(())
}

const MOVES: &str = "moves";
const CUT_TURNS: &str = "cut_turns";

/// The name of a step that was an undo.
const UNDO: &str = "undo";

fn step(
    by: Actor,
    at: Timestamp,
    turn_id: TurnId,
    action: &str,
    change: Change,
) -> Result<HistoryEntry, Error> {
    Ok(HistoryEntry { by, at, turn_id, action: action.to_owned(), undone: false, change: write(change)? })
}
