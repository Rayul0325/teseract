use std::collections::HashSet;

use serde::de::DeserializeOwned;
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value};
use teseract_core::{
    Color, Ease, EaseShape, Error, ExportFormat, ExportSettings, HistoryEntry, Interpolation, Item, Keyframe,
    KeyframeId, KeyframeValue, OrbitCenter, Scene, Text, Thing, Track, TrackId, TrackKind, TrackSettings,
    TurnId,
};

use crate::cancel::{self, CancelledTurn};
use crate::ease::{runs, shape};
use crate::graph::Graph;
use crate::history::{Change, Content, PartChange, Range, ScenePart, compare, insert, mark, push};
use crate::split::{keep_outside, numbers, slower, split, stands};
use crate::steady::steady;
use crate::{LARGEST_NUMBER, SAME_MOMENT, Stamp};

/// One keyframe as `keyframe_set` and `keyframes_set_bulk` give it.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct KeyframeEdit {
    /// The track.
    pub track_id: TrackId,
    /// Changes and moves this keyframe. `None`: the one at `t`, or a new one.
    #[serde(default)]
    pub keyframe_id: Option<KeyframeId>,
    /// Seconds of the video.
    pub t: f64,
    /// Must fit the kind of the track.
    pub value: KeyframeValue,
    /// `None`: as it was with `keyframe_id`, else `smooth`.
    #[serde(default)]
    pub interpolation: Option<Interpolation>,
    /// `None`: as it was with `keyframe_id`, else chosen by itself.
    #[serde(default)]
    pub tangent_in: Option<KeyframeValue>,
    /// `None`: as it was with `keyframe_id`, else chosen by itself.
    #[serde(default)]
    pub tangent_out: Option<KeyframeValue>,
    /// `None`: as it was with `keyframe_id`, else a third for the reach and as on the other side of the keyframe for the pace.
    #[serde(flatten)]
    pub ease: Ease,
}

/// What `track_add` needs.
#[derive(Debug, Clone, PartialEq)]
pub struct NewTrack {
    /// Its new id.
    pub id: TrackId,
    /// What it controls.
    pub kind: TrackKind,
    /// The `settings` object, or `null`.
    pub settings: Value,
    /// `None`: the name of the kind.
    pub name: Option<String>,
    /// `None`: the default color.
    pub color: Option<Color>,
}

/// One track of `tracks_put`.
#[derive(Debug, Clone, PartialEq)]
pub struct TrackPut {
    /// A new track to add first. `None`: the keyframes go to tracks that are there.
    pub new: Option<NewTrack>,
    /// The keyframes to set, each with the id of its track.
    pub keyframes: Vec<KeyframeEdit>,
    /// What the keyframes must not change.
    pub stays: Stays,
}

/// The part of a track that stays as it was when keyframes are put on it. Without keyframes nothing can stay.
#[derive(Debug, Clone, Copy, Default, PartialEq)]
pub struct Stays {
    /// Up to this moment, in seconds.
    pub until: Option<f64>,
    /// It does not move towards the first of the new keyframes but jumps there: as with a camera that stands still until
    /// it cuts. A track that moves between `until` and that keyframe goes on as it was until one frame before.
    pub holds: bool,
    /// From this moment on.
    pub from: Option<f64>,
}

/// What `track_update` changes. `None` stays as it is.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct TrackEdit {
    /// The name people see.
    pub name: Option<String>,
    /// Its color.
    pub color: Option<Color>,
    /// The place from the top. Past the end means the bottom.
    pub order: Option<usize>,
    /// On or off.
    pub enabled: Option<bool>,
    /// The settings to change. Those left out stay.
    pub settings: Option<Value>,
}

/// What `scene_set_range` changes. `None` stays as it is, `Some(None)` removes the point.
#[derive(Debug, Clone, Copy, Default, PartialEq)]
pub struct RangeEdit {
    /// The recording tick at second 0 of the video.
    pub start_tick: Option<u64>,
    /// Where the video begins, in seconds.
    pub in_point: Option<Option<f64>>,
    /// Where the video ends, in seconds.
    pub out_point: Option<Option<f64>>,
}

/// Changes a scene. One method for each tool that changes the content of a scene.
///
/// Each call is one step in the history, or none if nothing is different afterwards. A call that fails leaves
/// the scene as it was. Needs a [`Stamp`], which [`crate::begin_edit`] gives to whoever has the turn.
/// (`scene_delete` also needs the turn, but moving a scene to the trash is the work of the store.)
pub struct SceneEditor<'a> {
    scene: &'a mut Scene,
    stamp: Stamp,
    history_limit: usize,
}

impl<'a> SceneEditor<'a> {
    /// `history_limit` is `Advanced::history_limit`.
    pub fn new(scene: &'a mut Scene, stamp: Stamp, history_limit: u32) -> Self {
        Self { scene, stamp, history_limit: usize::try_from(history_limit).unwrap_or(usize::MAX) }
    }

    fn change<T>(
        &mut self,
        action: &str,
        edit: impl FnOnce(&mut Content) -> Result<T, Error>,
    ) -> Result<T, Error> {
        let before = Content::of(self.scene);
        let mut after = before.clone();
        let answer = edit(&mut after)?;
        self.save(action, &before, after)?;
        Ok(answer)
    }

    fn save(&mut self, action: &str, before: &Content, after: Content) -> Result<(), Error> {
        self.save_for(action, before, after, |_| false)
    }

    /// `follows` names the pieces that nobody chose to change. They only follow the others.
    fn save_for(
        &mut self,
        action: &str,
        before: &Content,
        after: Content,
        follows: impl Fn(&PartChange) -> bool,
    ) -> Result<(), Error> {
        let mut changes = compare(before, &after)?;
        changes.iter_mut().for_each(|change| change.follows = follows(change));
        if !changes.is_empty() {
            push(&mut self.scene.history, &self.stamp, action, changes, self.history_limit)?;
            after.put_into(self.scene);
        }
        Ok(())
    }

    /// `scene_rename`
    pub fn rename(&mut self, name: &str) -> Result<(), Error> {
        self.change("scene_rename", |scene| {
            scene.name = clean_name(name)?;
            Ok(())
        })
    }

    /// `scene_set_range`
    pub fn set_range(&mut self, edit: RangeEdit) -> Result<(), Error> {
        self.change("scene_set_range", |scene| {
            for t in [edit.in_point, edit.out_point].into_iter().flatten().flatten() {
                check_moment(t)?;
            }
            scene.start_tick = edit.start_tick.unwrap_or(scene.start_tick);
            let range = Range {
                in_point: edit.in_point.unwrap_or(scene.range.in_point),
                out_point: edit.out_point.unwrap_or(scene.range.out_point),
            };
            if range != scene.range
                && let Some(end) = range.out_point
                && end <= range.in_point.unwrap_or(0.0)
            {
                return Err(Error::invalid(
                    Text::new(
                        "영상의 끝(out_point)이 시작(in_point)보다 뒤에 있지 않아요.",
                        "The end of the video (out_point) is not after its start (in_point).",
                    ),
                    Text::new(
                        "out_point를 in_point보다 큰 수로 정해 주세요. in_point가 없으면 0보다 커야 해요.",
                        "Set out_point to a larger number than in_point, or above 0 without an in_point.",
                    ),
                )
                .for_people(
                    Text::new(
                        "영상의 끝이 시작보다 뒤에 있지 않아요.",
                        "The video would end before it starts.",
                    ),
                    Text::new("끝을 시작보다 뒤로 옮겨 주세요.", "Move the end behind the start."),
                ));
            }
            scene.range = range;
            Ok(())
        })
    }

    /// `scene_set_export_settings`. `settings` is an object with the fields to change.
    pub fn set_export_settings(&mut self, settings: &Value) -> Result<(), Error> {
        self.change("scene_set_export_settings", |scene| {
            scene.export_settings = patch_export_settings(&scene.export_settings, settings)?;
            Ok(())
        })
    }

    /// `scene_set_visible`: shown, hidden, or `None` for as usual. What is not named stays.
    pub fn set_visible(&mut self, visible: Vec<(Thing, Option<bool>)>) -> Result<(), Error> {
        self.change("scene_set_visible", |scene| {
            for (thing, shown) in visible {
                match shown {
                    Some(shown) => scene.visible.insert(thing, shown),
                    None => scene.visible.remove(&thing),
                };
            }
            if scene.visible.len() > MOST_THINGS {
                return Err(Error::invalid(
                    Text::new(
                        format!("한 장면에서 보이거나 숨기는 것은 {MOST_THINGS}개까지예요."),
                        format!("A scene cannot name more than {MOST_THINGS} things to show or hide."),
                    ),
                    Text::new(
                        "하나씩 적는 대신 종류나 모두를 숨기고, 쓰지 않는 것은 되돌려 주세요.",
                        "Hide a whole kind or all of them instead of single ones, and take back what is not needed.",
                    ),
                ));
            }
            Ok(())
        })
    }

    /// `track_add`. The new track is on, has no keyframes and lies on top, so that it wins.
    pub fn track_add(&mut self, new: NewTrack) -> Result<(), Error> {
        self.change("track_add", |scene| add_track(scene, new))
    }

    /// `tracks_put`: keyframes on several tracks, of which some may be new, as one step. New tracks lie on top, the
    /// first one uppermost. Answers the ids of the keyframes of each track, in the order given. In the history it is a
    /// `track_add`, or a `keyframes_set_bulk` if no track is new.
    pub fn tracks_put(
        &mut self,
        tracks: Vec<TrackPut>,
        mut new_id: impl FnMut() -> KeyframeId,
    ) -> Result<Vec<Vec<KeyframeId>>, Error> {
        let is_new = tracks.iter().any(|track| track.new.is_some());
        let before = Content::of(self.scene);
        let mut after = before.clone();
        let scene = &mut after;
        let frame = 1.0 / scene.export_settings.fps;
        let counts: Vec<usize> = tracks.iter().map(|track| track.keyframes.len()).collect();
        let (mut new, mut keyframes, mut kept) = (Vec::new(), Vec::new(), Vec::new());
        for track in tracks {
            if track.stays != Stays::default()
                && track.new.is_none()
                && let Some(id) = track.keyframes.first().map(|edit| edit.track_id)
            {
                let place = track_place(scene, id)?;
                let first = track.keyframes.iter().map(|edit| edit.t).fold(f64::INFINITY, f64::min);
                let stays = pin(&mut scene.tracks[place], track.stays, first, frame, &mut new_id)?;
                kept.push((id, stays, scene.tracks[place].keyframes.clone()));
            }
            new.extend(track.new);
            keyframes.extend(track.keyframes);
        }
        // Each goes on top, so the first one is the last to go there.
        new.into_iter().rev().try_for_each(|new| add_track(scene, new))?;
        let ids = set_keyframes(scene, keyframes, new_id)?;
        for (id, stays, old) in kept {
            let place = track_place(scene, id)?;
            keep_outside(&mut scene.tracks[place], &old, stays.until, stays.from);
        }
        // Keyframes that were there and that nobody named only keep their curve, so they stay with whoever made them.
        let follows = |change: &PartChange| match change.part {
            ScenePart::Keyframe { keyframe_id, .. } => {
                !change.before.is_null() && !ids.contains(&keyframe_id)
            }
            _ => false,
        };
        self.save_for(if is_new { "track_add" } else { "keyframes_set_bulk" }, &before, after, follows)?;
        let mut ids = ids.into_iter();
        Ok(counts.into_iter().map(|count| ids.by_ref().take(count).collect()).collect())
    }

    /// `track_update`
    pub fn track_update(&mut self, id: TrackId, edit: TrackEdit) -> Result<(), Error> {
        self.change("track_update", |scene| {
            let place = track_place(scene, id)?;
            let track = &mut scene.tracks[place];
            if let Some(name) = edit.name {
                track.name = clean_name(&name)?;
            }
            if let Some(patch) = edit.settings {
                track.settings = patch_track_settings(&track.settings, patch)?;
                check_settings(&track.settings)?;
            }
            track.color = edit.color.unwrap_or_else(|| track.color.clone());
            track.enabled = edit.enabled.unwrap_or(track.enabled);
            if let Some(order) = edit.order {
                let track = scene.tracks.remove(place);
                scene.tracks.insert(order.min(scene.tracks.len()), track);
            }
            Ok(())
        })
    }

    /// `track_remove`
    pub fn track_remove(&mut self, id: TrackId) -> Result<(), Error> {
        self.change("track_remove", |scene| {
            let place = track_place(scene, id)?;
            scene.tracks.remove(place);
            Ok(())
        })
    }

    /// `keyframe_set`. Answers the id of the keyframe. `new_id` is used if it is a new one.
    pub fn keyframe_set(&mut self, edit: KeyframeEdit, new_id: KeyframeId) -> Result<KeyframeId, Error> {
        self.change("keyframe_set", |scene| {
            let ids = set_keyframes(scene, vec![edit], || new_id)?;
            ids.first().copied().ok_or_else(|| Error::internal("no keyframe was set"))
        })
    }

    /// `keyframe_add`: one more keyframe on a track that has some, without a change to what was seen. Answers its
    /// id, or that of the one that is at `t` already. In the history it is a `keyframe_set`.
    ///
    /// A track that works only from its first to its last keyframe works longer if `t` is outside. Where it worked
    /// already an orbit is where it was: the angle it starts with makes up for the way it now has before that. The
    /// pattern of a shake counts from its beginning, and nothing can make up for that.
    pub fn keyframe_add(&mut self, id: TrackId, t: f64, new_id: KeyframeId) -> Result<KeyframeId, Error> {
        check_moment(t)?;
        let before = Content::of(self.scene);
        let mut after = before.clone();
        let place = track_place(&after, id)?;
        let track = &mut after.tracks[place];
        if let Some(there) = track.keyframes.iter().find(|k| (k.t - t).abs() < SAME_MOMENT) {
            return Ok(there.id);
        }
        if let (TrackSettings::Orbit { start_angle, .. }, [first, _, ..]) =
            (&mut track.settings, track.keyframes.as_slice())
            && let KeyframeValue::Orbit { degrees_per_second, .. } = first.value
            && t < first.t
        {
            *start_angle -= degrees_per_second * (first.t - t);
        }
        check_settings(&track.settings)?;
        track.keyframes = split(track, t, new_id).ok_or_else(|| {
            Error::invalid(
                Text::new("이 트랙에는 아직 키프레임이 없어요.", "This track has no keyframes yet."),
                Text::new(
                    "keyframe_set으로 첫 키프레임을 넣어 주세요.",
                    "Set the first one with keyframe_set.",
                ),
            )
        })?;
        let mut only = ScenePart::Keyframe { track_id: id, keyframe_id: new_id };
        if track.kind() == TrackKind::Timelapse {
            check_lapse(track)?;
            only = ScenePart::Timelapse { track_id: id };
        }
        self.save_for("keyframe_set", &before, after, |change| change.part != only)?;
        Ok(new_id)
    }

    /// `keyframes_set_bulk`. Answers the id of each keyframe, in the order given. All of them move at the same
    /// time, so keyframes can swap places. Of two given for the same moment of a track the later one stays.
    pub fn keyframes_set_bulk(
        &mut self,
        edits: Vec<KeyframeEdit>,
        new_id: impl FnMut() -> KeyframeId,
    ) -> Result<Vec<KeyframeId>, Error> {
        self.change("keyframes_set_bulk", |scene| set_keyframes(scene, edits, new_id))
    }

    /// `keyframes_stretch`: the time from `pivot` to each of these keyframes becomes `factor` times as long, and
    /// their slopes change along, so that a curve between them keeps its shape. Refused if one would land before
    /// second 0 or on another one. Those that are not named stay, and a stretched one may pass them.
    pub fn keyframes_stretch(&mut self, ids: &[KeyframeId], pivot: f64, factor: f64) -> Result<(), Error> {
        check_moment(pivot)?;
        if !(0.01..=100.0).contains(&factor) {
            return Err(Error::invalid(
                Text::new(
                    format!("이만큼 늘이거나 줄일 수는 없어요(factor: {factor})."),
                    format!("Keyframes cannot be stretched this much (factor: {factor})."),
                ),
                Text::new(
                    "factor에는 0.01에서 100 사이의 수를 넣어 주세요. 2면 두 배로 길어져요.",
                    "Set factor to a number from 0.01 to 100. 2 makes it twice as long.",
                ),
            )
            .for_people(
                Text::new("이만큼 늘이거나 줄일 수는 없어요.", "Keyframes cannot be stretched this much."),
                Text::new(
                    "100분의 1에서 100배 사이로 해 주세요.",
                    "Stay between a hundredth and a hundred times the length.",
                ),
            ));
        }
        self.change("keyframes_stretch", |scene| {
            let mut left: HashSet<KeyframeId> = ids.iter().copied().collect();
            for track in &mut scene.tracks {
                let mut touched = false;
                for keyframe in track.keyframes.iter_mut().filter(|k| left.remove(&k.id)) {
                    stretch(keyframe, pivot, factor)?;
                    touched = true;
                }
                if !touched {
                    continue;
                }
                track.keyframes.sort_by(|a, b| a.t.total_cmp(&b.t));
                if let Some(pair) = track.keyframes.windows(2).find(|k| k[1].t - k[0].t < SAME_MOMENT) {
                    return Err(lands_on_another(pair[0].t));
                }
                if track.kind() == TrackKind::Timelapse {
                    check_lapse(track)?;
                }
            }
            match ids.iter().find(|id| left.contains(id)) {
                Some(id) => Err(not_found(Item::Keyframe, id)),
                None => Ok(()),
            }
        })
    }

    /// `keyframes_ease`: gives the moves between these keyframes a ready-made shape. Those that follow each other on a
    /// track are one move, which begins at the first and ends at the last. A single one means itself: how the camera
    /// arrives at it and leaves it. Answers those that were asked for and are part of something that has this shape now.
    pub fn keyframes_ease(&mut self, ids: &[KeyframeId], to: EaseShape) -> Result<Vec<KeyframeId>, Error> {
        self.change("keyframes_ease", |scene| {
            if let Some(id) =
                ids.iter().find(|id| !scene.tracks.iter().any(|t| t.keyframes.iter().any(|k| k.id == **id)))
            {
                return Err(not_found(Item::Keyframe, id));
            }
            let picked: HashSet<KeyframeId> = ids.iter().copied().collect();
            let mut shaped = HashSet::new();
            for track in &mut scene.tracks {
                shaped.extend(shape(track, &picked, to));
            }
            if shaped.is_empty() {
                return Err(nothing_to_shape());
            }
            Ok(ids.iter().copied().filter(|id| shaped.contains(id)).collect())
        })
    }

    /// `keyframes_one_speed`: the camera goes over all of these keyframes at one speed. The first and the last of those that
    /// follow each other stay, and those between them move in time. The path stays as it is. Answers where each of them is
    /// now, in the order given.
    pub fn keyframes_one_speed(&mut self, ids: &[KeyframeId]) -> Result<Vec<(KeyframeId, f64)>, Error> {
        self.change("keyframes_one_speed", |scene| {
            let picked: HashSet<KeyframeId> = ids.iter().copied().collect();
            let mut moved = false;
            for track in scene.tracks.iter_mut().filter(|track| track.kind().has_path()) {
                for (first, last) in runs(track, &picked) {
                    if first < last {
                        track.keyframes = steady(track, first, last).ok_or_else(stands_still)?;
                        moved = true;
                    }
                }
            }
            let at = |id: &KeyframeId| {
                let mut all = scene.tracks.iter().flat_map(|track| &track.keyframes);
                let found = all.find(|k| k.id == *id).ok_or_else(|| not_found(Item::Keyframe, id));
                found.map(|k| (*id, k.t))
            };
            let all = ids.iter().map(at).collect::<Result<_, _>>()?;
            if moved { Ok(all) } else { Err(no_path_between()) }
        })
    }

    /// `keyframe_remove`
    pub fn keyframe_remove(&mut self, id: KeyframeId) -> Result<(), Error> {
        self.change("keyframe_remove", |scene| {
            let track = scene.tracks.iter_mut().find(|t| t.keyframes.iter().any(|k| k.id == id));
            let track = track.ok_or_else(|| not_found(Item::Keyframe, id))?;
            track.keyframes.retain(|k| k.id != id);
            Ok(())
        })
    }

    /// Removes many keyframes as one step. Those that are gone already do not matter, unless all of them are.
    pub fn keyframes_remove(&mut self, ids: &[KeyframeId]) -> Result<(), Error> {
        self.change("keyframe_remove", |scene| {
            let count = |scene: &Content| scene.tracks.iter().map(|t| t.keyframes.len()).sum::<usize>();
            let before = count(scene);
            for track in &mut scene.tracks {
                track.keyframes.retain(|k| !ids.contains(&k.id));
            }
            match ids.first() {
                Some(id) if count(scene) == before => Err(not_found(Item::Keyframe, id)),
                _ => Ok(()),
            }
        })
    }

    /// `undo`: takes back the last step, whoever made it, and answers it.
    pub fn undo(&mut self) -> Result<&HistoryEntry, Error> {
        let Some(place) = self.scene.history.iter().rposition(|e| !e.undone) else {
            return Err(Error::invalid(
                Text::new("되돌릴 것이 없어요.", "There is nothing to undo."),
                Text::new(
                    "이 장면은 편집 기록의 맨 처음에 있어요.",
                    "This scene is at the start of its history.",
                ),
            ));
        };
        self.step(place, true)
    }

    /// `redo`: does the last undone step again and answers it.
    pub fn redo(&mut self) -> Result<&HistoryEntry, Error> {
        let Some(place) = self.scene.history.iter().position(|e| e.undone) else {
            return Err(Error::invalid(
                Text::new("다시 할 것이 없어요.", "There is nothing to redo."),
                Text::new(
                    "되돌린 뒤에 다른 것을 고치면, 되돌린 것은 다시 할 수 없어요.",
                    "After undoing, a new change removes what could be redone.",
                ),
            ));
        };
        self.step(place, false)
    }

    fn step(&mut self, place: usize, undone: bool) -> Result<&HistoryEntry, Error> {
        let mut content = Content::of(self.scene);
        for change in Change::read(&self.scene.history[place])?.changes {
            content.set(&change.part, if undone { change.before } else { change.after })?;
        }
        mark(&mut self.scene.history, place, &self.stamp)?;
        content.put_into(self.scene);
        Ok(&self.scene.history[place])
    }

    /// `undo_ai_turn`: takes back everything an AI did in one turn, undo and redo included, by default the
    /// latest AI turn, except what someone changed after that. It is a step in the history like any other.
    pub fn undo_ai_turn(&mut self, turn_id: Option<TurnId>) -> Result<CancelledTurn, Error> {
        let before = Content::of(self.scene);
        let (after, answer) = cancel::cancel(&before, &self.scene.history, turn_id)?;
        self.save(cancel::ACTION, &before, after)?;
        Ok(answer)
    }
}

/// How many things a scene may show or hide by name.
const MOST_THINGS: usize = 500;

/// The `visible` of `scene_set_visible`: an object of names with `true`, `false` or `null`. Names the entry that is
/// wrong.
pub fn read_visible(visible: &Value) -> Result<Vec<(Thing, Option<bool>)>, Error> {
    let Value::Object(visible) = visible else {
        return Err(Error::invalid(
            Text::new(
                "visible이 이름과 값의 짝으로 되어 있지 않아요.",
                "visible is not made of pairs of a name and a value.",
            ),
            Text::new("{\"players\": false}처럼 넣어 주세요.", "Write it like this: {\"players\": false}."),
        ));
    };
    let read = |(name, shown): (&String, &Value)| match shown {
        Value::Null => Ok((name.parse()?, None)),
        Value::Bool(shown) => Ok((name.parse()?, Some(*shown))),
        _ => Err(Error::invalid(
            Text::new(
                format!("{name}에 넣은 값이 맞지 않아요."),
                format!("The value of {name} does not fit."),
            ),
            Text::new(
                "true(보이기), false(숨기기), 되돌리려면 null을 넣어 주세요.",
                "Use true (shown), false (hidden), or null to take it back.",
            ),
        )),
    };
    visible.iter().map(read).collect()
}

/// The curves of a track from one of its keyframes to another, as they would be with `changes`. The scene stays as it
/// is. With them comes the ready-made shape that the `picked` ones have, if it is one.
pub fn track_graph(
    scene: &Scene,
    id: TrackId,
    (from, to): (KeyframeId, KeyframeId),
    picked: &[KeyframeId],
    changes: Vec<KeyframeEdit>,
    steps: u32,
) -> Result<(Graph, Option<EaseShape>), Error> {
    let mut content = Content::of(scene);
    set_keyframes(&mut content, changes, KeyframeId::random)?;
    let track = &content.tracks[track_place(&content, id)?];
    for id in [from, to].iter().chain(picked) {
        if !track.keyframes.iter().any(|k| k.id == *id) {
            return Err(not_found(Item::Keyframe, id));
        }
    }
    let picked: HashSet<KeyframeId> = picked.iter().copied().collect();
    let with = |to: EaseShape| {
        let mut other = track.clone();
        (!shape(&mut other, &picked, to).is_empty()).then_some(other.keyframes)
    };
    let has = |to: &EaseShape| with(*to).is_some_and(|keyframes| keyframes == track.keyframes);
    // Whatever is gentle on both sides is so on each. Where there is only one side, that one says it better.
    let both = with(EaseShape::GentleStart).is_some() && with(EaseShape::GentleStop).is_some();
    let shape = [EaseShape::Gentle].iter().filter(|_| both).chain(EaseShape::ALL).copied().find(has);
    Ok((Graph::new(track, from, to, steps), shape))
}

fn no_path_between() -> Error {
    let problem = Text::new(
        "여기에는 카메라가 지나갈 길이 없어요.",
        "There is no path here that a camera could go along.",
    );
    let fix = Text::new(
        "카메라나 대상을 따라가는 트랙에서, 이어진 키프레임을 두 개 이상 골라 주세요.",
        "Choose at least two keyframes that follow each other, on a track that moves the camera or follows somebody.",
    );
    Error::invalid(problem.clone(), fix.clone()).for_people(problem, fix)
}

fn stands_still() -> Error {
    let problem = Text::new(
        "카메라가 같은 자리에 서 있는 두 키프레임이 있어서 한 속도로 지나갈 수 없어요.",
        "The camera stands still between two of these keyframes, so there is no one speed for all of them.",
    );
    let fix = Text::new(
        "자리와 방향이 똑같은 키프레임 하나를 지우거나, 그 앞과 뒤를 따로 골라 주세요.",
        "Remove one of the two that have the same place and direction, or choose what is before and after them on its own.",
    );
    Error::invalid(problem.clone(), fix.clone()).for_people(problem, fix)
}

fn nothing_to_shape() -> Error {
    let problem = Text::new("여기에는 움직임이 없어요.", "There is no move here that could be shaped.");
    Error::invalid(
        problem.clone(),
        Text::new(
            "키프레임이 두 개 이상 있는 트랙에서 골라 주세요. 첫 키프레임에서는 멈출 수 없고, 마지막 키프레임에서는 출발할 수 없어요. timelapse는 언제나 고르게 흘러요.",
            "Choose keyframes of a track that has at least two. Nothing stops at the first one, and nothing starts at the last one. A timelapse always runs evenly.",
        ),
    )
    .for_people(
        problem,
        Text::new(
            "첫 키프레임에서는 멈출 수 없고, 마지막 키프레임에서는 출발할 수 없어요. 키프레임이 하나뿐이면 하나 더 넣어 주세요.",
            "Nothing stops at the first keyframe, and nothing starts at the last one. If there is only one, add another.",
        ),
    )
}

/// Moves one keyframe away from `pivot` or towards it.
fn stretch(keyframe: &mut Keyframe, pivot: f64, factor: f64) -> Result<(), Error> {
    let t = pivot + (keyframe.t - pivot) * factor;
    if t <= -SAME_MOMENT {
        return Err(Error::invalid(
            Text::new(
                "키프레임이 영상의 0초보다 앞으로 가게 돼요. 아무것도 바꾸지 않았어요.",
                "A keyframe would land before second 0 of the video. Nothing was changed.",
            ),
            Text::new(
                "factor를 줄이거나, pivot을 첫 키프레임의 시각으로 해 주세요.",
                "Use a smaller factor, or the moment of the first keyframe as pivot.",
            ),
        )
        .for_people(
            Text::new(
                "키프레임이 영상의 처음보다 앞으로 가게 돼요.",
                "A keyframe would land before the video begins.",
            ),
            Text::new("덜 늘이거나, 뒤쪽을 끌어 늘여 주세요.", "Stretch less, or pull the later end."),
        ));
    }
    // What is off by a rounding is second 0.
    keyframe.t = t.max(0.0);
    check_moment(keyframe.t)?;
    for slope in [&mut keyframe.tangent_in, &mut keyframe.tangent_out].into_iter().flatten() {
        *slope = slower(slope, factor);
        check_size(&numbers(slope))?;
    }
    Ok(())
}

fn lands_on_another(t: f64) -> Error {
    let near = (t * 1000.0).round() / 1000.0;
    Error::invalid(
        Text::new(
            format!("{near}초에서 키프레임 두 개가 겹치게 돼요. 아무것도 바꾸지 않았어요."),
            format!("Two keyframes would meet at second {near}. Nothing was changed."),
        ),
        Text::new(
            "factor를 바꾸거나, 겹치는 키프레임도 keyframe_ids에 넣거나 먼저 옮겨 주세요.",
            "Use another factor, add the keyframe in the way to keyframe_ids, or move it first.",
        ),
    )
    .for_people(
        Text::new("키프레임 두 개가 한자리에 겹치게 돼요.", "Two keyframes would meet at the same moment."),
        Text::new(
            "조금 더 늘이거나 줄이고, 아니면 겹치는 키프레임도 함께 골라 주세요.",
            "Stretch a little more or less, or pick the keyframe in the way too.",
        ),
    )
}

fn not_found(what: Item, id: impl ToString) -> Error {
    Error::NotFound { what, id: id.to_string() }
}

fn add_track(scene: &mut Content, new: NewTrack) -> Result<(), Error> {
    if scene.track(new.id).is_some() {
        return Err(Error::internal(format!("track id {} is used twice", new.id)));
    }
    let settings = TrackSettings::new(new.kind, new.settings)?;
    check_settings(&settings)?;
    let track = Track {
        id: new.id,
        name: new.name.map_or(Ok(new.kind.to_string()), |name| clean_name(&name))?,
        color: new.color.unwrap_or_default(),
        enabled: true,
        settings,
        keyframes: Vec::new(),
    };
    scene.tracks.insert(0, track);
    Ok(())
}

fn track_place(scene: &Content, id: TrackId) -> Result<usize, Error> {
    scene.tracks.iter().position(|t| t.id == id).ok_or_else(|| not_found(Item::Track, id))
}

/// The scene as `keyframes_set_bulk` would make it, without a step in the history. For what somebody drags and may
/// still give up.
pub fn with_keyframes(
    scene: &Scene,
    edits: Vec<KeyframeEdit>,
    new_id: impl FnMut() -> KeyframeId,
) -> Result<Scene, Error> {
    let mut content = Content::of(scene);
    set_keyframes(&mut content, edits, new_id)?;
    let mut with = scene.clone();
    content.put_into(&mut with);
    Ok(with)
}

/// Gives a track keyframes where the part of it that stays ends and begins. They change nothing that is seen, but for
/// the hold. `first` is the moment of the first keyframe that will be put. Answers what stays in the end.
fn pin(
    track: &mut Track,
    mut stays: Stays,
    first: f64,
    frame: f64,
    new_id: &mut impl FnMut() -> KeyframeId,
) -> Result<Stays, Error> {
    if track.kind().has_path() {
        return Err(Error::internal("a part of a path cannot stay"));
    }
    let mut at = |track: &mut Track, t: f64| {
        if !track.keyframes.iter().any(|k| (k.t - t).abs() < SAME_MOMENT)
            && let Some(keyframes) = split(track, t, new_id())
        {
            track.keyframes = keyframes;
        }
    };
    for t in [stays.until, stays.from].into_iter().flatten() {
        check_moment(t)?;
        at(track, t);
    }
    if let Some(until) = stays.until.filter(|until| stays.holds && until + SAME_MOMENT < first) {
        let last = first - frame;
        if last > until + SAME_MOMENT && !stands(track, until, first) {
            at(track, last);
        }
        if let Some(last) = track.keyframes.iter_mut().rfind(|k| k.t < first - SAME_MOMENT) {
            last.interpolation = Interpolation::Hold;
            stays.until = Some(last.t);
        }
    }
    Ok(stays)
}

fn set_keyframes(
    scene: &mut Content,
    edits: Vec<KeyframeEdit>,
    mut new_id: impl FnMut() -> KeyframeId,
) -> Result<Vec<KeyframeId>, Error> {
    // First take out every keyframe that is named, so that they do not get in each other's way.
    let mut named = HashSet::new();
    let mut taken = Vec::new();
    for edit in &edits {
        let place = track_place(scene, edit.track_id)?;
        let track = &mut scene.tracks[place];
        check_keyframe(track.kind(), edit)?;
        let Some(id) = edit.keyframe_id else {
            taken.push(None);
            continue;
        };
        if !named.insert(id) {
            return Err(Error::invalid(
                Text::new(
                    format!("같은 키프레임이 두 번 들어 있어요 ({id})."),
                    format!("The same keyframe is given twice ({id})."),
                ),
                Text::new("키프레임마다 한 번씩만 넣어 주세요.", "Give each keyframe only once."),
            ));
        }
        let at = track.keyframes.iter().position(|k| k.id == id);
        let at = at.ok_or_else(|| not_found(Item::Keyframe, id))?;
        taken.push(Some(track.keyframes.remove(at)));
    }

    let mut ids = Vec::with_capacity(edits.len());
    let mut lapses = HashSet::new();
    for (edit, old) in edits.into_iter().zip(taken) {
        let place = track_place(scene, edit.track_id)?;
        let track = &mut scene.tracks[place];
        let is_here = |k: &Keyframe| (k.t - edit.t).abs() < SAME_MOMENT;
        let id = match &old {
            Some(old) => old.id,
            None => track.keyframes.iter().find(|k| is_here(k)).map_or_else(&mut new_id, |k| k.id),
        };
        track.keyframes.retain(|k| !is_here(k));
        let (way, slope_in, slope_out, ease) =
            old.map_or_else(Default::default, |k| (k.interpolation, k.tangent_in, k.tangent_out, k.ease));
        let keyframe = Keyframe {
            id,
            t: edit.t,
            value: edit.value,
            interpolation: edit.interpolation.unwrap_or(way),
            tangent_in: edit.tangent_in.or(slope_in),
            tangent_out: edit.tangent_out.or(slope_out),
            ease: edit.ease.or(ease),
        };
        insert(&mut track.keyframes, keyframe);
        ids.push(id);
        if track.kind() == TrackKind::Timelapse {
            lapses.insert(track.id);
        }
    }
    // Only the result counts, not the way there.
    scene.tracks.iter().filter(|t| lapses.contains(&t.id)).try_for_each(check_lapse)?;
    Ok(ids)
}

/// A timelapse may have fewer than two keyframes while it is being built. It does nothing until then.
fn check_lapse(track: &Track) -> Result<(), Error> {
    if track.keyframes.len() > 2 {
        return Err(Error::invalid(
            Text::new(
                "timelapse 트랙에는 키프레임을 두 개까지만 넣을 수 있어요.",
                "A timelapse track cannot have more than two keyframes.",
            ),
            Text::new(
                "이미 있는 키프레임을 옮기려면 keyframe_id를 함께 넣고, 구간이 더 필요하면 timelapse 트랙을 하나 더 만들어 주세요.",
                "To move one of the two, give its keyframe_id. For another stretch, add another timelapse track.",
            ),
        )
        .for_people(
            Text::new(
                "타임랩스 트랙에는 키프레임을 두 개까지만 넣을 수 있어요.",
                "A timelapse track cannot have more than two keyframes.",
            ),
            Text::new(
                "이미 있는 키프레임을 끌어 옮기거나, 타임랩스 트랙을 하나 더 만들어 주세요.",
                "Drag one of the two, or add another timelapse track.",
            ),
        ));
    }
    match track.keyframes.as_slice() {
        [
            Keyframe { value: KeyframeValue::Number(a), .. },
            Keyframe { value: KeyframeValue::Number(b), .. },
        ] if b < a => Err(Error::invalid(
            Text::new(
                format!("timelapse가 거꾸로 흐르게 돼요. 녹화 틱이 {a}에서 {b}(으)로 가요."),
                format!("The timelapse would run backwards, from recording tick {a} to {b}."),
            ),
            Text::new(
                "둘째 키프레임의 녹화 틱을 첫째와 같거나 더 크게 해 주세요. 두 개를 함께 바꾸려면 keyframes_set_bulk를 쓰면 돼요.",
                "Make the recording tick of the second keyframe the same as the first or larger. keyframes_set_bulk changes both at once.",
            ),
        )
        .for_people(
            Text::new("타임랩스가 거꾸로 흐르게 돼요.", "The timelapse would run backwards."),
            Text::new(
                "뒤 키프레임의 녹화 시각을 앞 키프레임보다 늦게 해 주세요. 둘 다 바꾸려면 뒤엣것부터 바꾸면 돼요.",
                "Give the later keyframe a later moment of the recording. To change both, begin with the later one.",
            ),
        )),
        _ => Ok(()),
    }
}

fn check_moment(t: f64) -> Result<(), Error> {
    if (0.0..=LARGEST_NUMBER).contains(&t) {
        return Ok(());
    }
    Err(Error::invalid(
        Text::new(
            format!("영상 시각으로 쓸 수 없는 값이에요: {t}."),
            format!("This is not a moment of the video: {t}."),
        ),
        Text::new("0초나 그 뒤의 시각을 초로 넣어 주세요.", "Use a time in seconds, 0 or later."),
    ))
}

fn check_size(numbers: &[f64]) -> Result<(), Error> {
    if numbers.iter().all(|n| n.abs() <= LARGEST_NUMBER) {
        return Ok(());
    }
    Err(Error::invalid(
        Text::new("너무 큰 수가 들어 있어요.", "One of the numbers is too large."),
        Text::new(
            "모든 수는 -1000000000에서 1000000000 사이여야 해요.",
            "Every number must be between -1000000000 and 1000000000.",
        ),
    ))
}

fn check_settings(settings: &TrackSettings) -> Result<(), Error> {
    match settings {
        TrackSettings::Orbit { around, start_angle } => {
            check_size(&[*start_angle])?;
            if let OrbitCenter::Point(center) = around { check_size(center) } else { Ok(()) }
        }
        _ => Ok(()),
    }
}

fn check_keyframe(kind: TrackKind, edit: &KeyframeEdit) -> Result<(), Error> {
    check_moment(edit.t)?;
    let tangents = || edit.tangent_in.iter().chain(&edit.tangent_out);
    if !edit.value.fits_tangent(kind) {
        return Err(wrong_shape(kind, "value"));
    }
    if !tangents().all(|t| t.fits_tangent(kind)) {
        return Err(wrong_shape(kind, "tangent_in, tangent_out"));
    }
    [edit.value].iter().chain(tangents()).try_for_each(|value| check_size(&numbers(value)))?;
    edit.value.check_limits(kind)?;
    edit.ease.check(kind)?;
    match edit.value {
        KeyframeValue::Number(tick) if kind == TrackKind::Timelapse && tick < 0.0 => Err(Error::invalid(
            Text::new("녹화 틱은 0보다 작을 수 없어요.", "A recording tick cannot be below 0."),
            Text::new(
                "녹화의 처음이 0이고 1초에 20씩 늘어요. 0 이상의 수를 넣어 주세요.",
                "The recording starts at 0 and has 20 ticks per second. Use 0 or more.",
            ),
        )
        .for_people(
            Text::new("녹화가 시작하기 전은 고를 수 없어요.", "This is before the recording starts."),
            Text::new("0:00이나 그 뒤를 넣어 주세요.", "Use 0:00 or later."),
        )),
        _ => Ok(()),
    }
}

fn wrong_shape(kind: TrackKind, field: &str) -> Error {
    let shape = match kind {
        TrackKind::Camera => r#"{"pos": [0, 64, 0], "yaw": 0, "pitch": 0}"#,
        TrackKind::Fov => "70",
        TrackKind::Roll => "0",
        TrackKind::Speed => "1",
        TrackKind::TimeOfDay => "6000",
        TrackKind::Timelapse => "200",
        TrackKind::TrackEntity => r#"{"offset": [0, 1, -3]}"#,
        TrackKind::Orbit => r#"{"radius": 5, "height": 2, "degrees_per_second": 30}"#,
        TrackKind::CameraShake => r#"{"intensity": 1, "frequency": 2}"#,
        TrackKind::Fog => r#"{"start": 10, "end": 60}"#,
        TrackKind::FogColor => r#"{"red": 200, "green": 210, "blue": 220}"#,
        TrackKind::SkyColor => r#"{"red": 0, "green": 177, "blue": 64}"#,
        TrackKind::Weather => r#"{"rain": 1, "thunder": 0}"#,
        TrackKind::NightVision => "1",
    };
    Error::invalid(
        Text::new(
            format!("{kind} 트랙에 맞지 않는 모양의 값이에요({field})."),
            format!("A value has the wrong shape for a {kind} track ({field})."),
        ),
        Text::new(format!("이런 모양으로 넣어 주세요: {shape}"), format!("Write it like this: {shape}")),
    )
}

fn clean_name(name: &str) -> Result<String, Error> {
    let name = name.trim();
    if name.is_empty() {
        return Err(Error::invalid(
            Text::new("이름이 비어 있어요.", "The name is empty."),
            Text::new("한 글자 이상 써 주세요.", "Use at least one letter."),
        ));
    }
    Ok(name.to_owned())
}

/// The old settings with the new ones on top.
fn patch_track_settings(old: &TrackSettings, patch: Value) -> Result<TrackSettings, Error> {
    let kind = old.kind();
    let patch = match patch {
        Value::Null => return Ok(*old),
        Value::Object(patch) => patch,
        // Explains what is wrong.
        other => return TrackSettings::new(kind, other),
    };
    let mut settings: Map<String, Value> = serde_json::from_value(old.to_json()).map_err(Error::internal)?;
    // An orbit has one center: naming the other kind replaces it.
    let names = |name: &str| patch.get(name).is_some_and(|v| !v.is_null());
    if names("center") != names("target_uuid") {
        settings.remove(if names("center") { "target_uuid" } else { "center" });
    }
    settings.extend(patch);
    TrackSettings::new(kind, Value::Object(settings))
}

/// The export settings with some fields changed. `patch` is an object with the fields to change, as in
/// `scene_set_export_settings` and `export_start`.
pub fn patch_export_settings(old: &ExportSettings, patch: &Value) -> Result<ExportSettings, Error> {
    const NAMES: &str = "width, height, fps, format, bitrate_mbps, show_hud, show_hand, show_nametags, show_chat, show_boss_bar, show_scoreboard, show_titles, show_action_bar, show_hotbar, audio, game_music";
    let names = || {
        Text::new(
            format!("쓸 수 있는 설정은 이것이에요: {NAMES}."),
            format!("These settings exist: {NAMES}."),
        )
    };
    let mut new = *old;
    let patch = match patch {
        Value::Null => return Ok(new),
        Value::Object(patch) => patch,
        _ => {
            return Err(Error::invalid(
                Text::new(
                    "영상 설정이 이름과 값의 짝으로 되어 있지 않아요.",
                    "The export settings are not pairs of a name and a value.",
                ),
                names(),
            ));
        }
    };
    for (name, value) in patch {
        match name.as_str() {
            "width" => new.width = field(name, value)?,
            "height" => new.height = field(name, value)?,
            "fps" => new.fps = field(name, value)?,
            "format" => new.format = field(name, value)?,
            "bitrate_mbps" => new.bitrate_mbps = field(name, value)?,
            "show_hud" => new.show_hud = field(name, value)?,
            "show_hand" => new.show_hand = field(name, value)?,
            "show_nametags" => new.show_nametags = field(name, value)?,
            "show_chat" => new.show_chat = field(name, value)?,
            "show_boss_bar" => new.show_boss_bar = field(name, value)?,
            "show_scoreboard" => new.show_scoreboard = field(name, value)?,
            "show_titles" => new.show_titles = field(name, value)?,
            "show_action_bar" => new.show_action_bar = field(name, value)?,
            "show_hotbar" => new.show_hotbar = field(name, value)?,
            "audio" => new.audio = field(name, value)?,
            "game_music" => new.game_music = field(name, value)?,
            _ => {
                return Err(Error::invalid(
                    Text::new(
                        format!("이런 영상 설정은 없어요: {name}."),
                        format!("There is no export setting called {name}."),
                    ),
                    names(),
                ));
            }
        }
    }
    new.check()?;
    Ok(new)
}

fn field<T: DeserializeOwned>(name: &str, value: &Value) -> Result<T, Error> {
    let formats = ExportFormat::NAMES.join(", ");
    let (ko, en) = match name {
        "width" | "height" => {
            ("1920처럼 0보다 큰 짝수".to_owned(), "an even number above 0, like 1920".to_owned())
        }
        "fps" => ("60처럼 0보다 큰 수".to_owned(), "a number above 0, like 60".to_owned()),
        "bitrate_mbps" => {
            ("40처럼 0보다 큰 수나 null".to_owned(), "a number above 0, like 40, or null".to_owned())
        }
        "format" => (format!("이 가운데 하나({formats})"), format!("one of these: {formats}")),
        _ => ("true(켜기)나 false(끄기)".to_owned(), "true (on) or false (off)".to_owned()),
    };
    serde_json::from_value(value.clone()).map_err(|_| {
        Error::invalid(
            Text::new(
                format!("{name} 설정의 값이 맞지 않아요."),
                format!("The value of {name} does not fit."),
            ),
            Text::new(format!("{name}에는 {ko}를 넣어 주세요."), format!("Set {name} to {en}.")),
        )
    })
}
