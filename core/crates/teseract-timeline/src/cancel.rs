//! `undo_ai_turn`: takes back what an AI did in one turn and keeps what was changed after it.

use std::collections::{HashMap, HashSet};

use serde::{Deserialize, Serialize};
use serde_json::Value;
use teseract_core::{Actor, Error, HistoryEntry, Item, Keyframe, Scene, Text, Track, TrackId, TurnId};

use crate::SAME_MOMENT;
use crate::history::{Change, Content, PartChange, ScenePart, compare_track, get, has_ai, insert};

/// The name of the step in the history.
pub(crate) const ACTION: &str = "undo_ai_turn";

/// What `undo_ai_turn` did.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct CancelledTurn {
    /// The turn that was taken back.
    pub turn_id: TurnId,
    /// False if there was nothing left to take back. Then the history has no new step.
    pub changed: bool,
    /// What stayed as it is because someone changed it after that turn.
    pub kept: Vec<ScenePart>,
    /// True if the oldest steps of the turn were no longer in the history, so they could not be taken back.
    pub partial: bool,
}

/// Something that was done to the scene: a step, or an undo or redo of one.
#[derive(Clone)]
struct Event {
    /// Its place in time.
    number: u64,
    turn_id: TurnId,
    by_ai: bool,
    kind: Kind,
    changes: Vec<PartChange>,
}

#[derive(Clone, Copy, PartialEq)]
enum Kind {
    /// Someone chose these values.
    Edit,
    /// Taking back an AI turn. It only puts older values back, so it protects nothing.
    Cancel,
    /// Undo and redo. They protect nothing either.
    Move,
}

/// One change after the turn.
struct Later<'a> {
    change: &'a PartChange,
    /// Whether someone chose this value.
    wanted: bool,
}

/// The events of each step, in order, each the reverse of the one before. An undo that became a step belongs to
/// the step it took back.
fn events(history: &[HistoryEntry]) -> Result<Vec<Vec<Event>>, Error> {
    let mut groups: Vec<Vec<Event>> = Vec::new();
    let mut group_of: HashMap<u64, usize> = HashMap::new();
    for entry in history {
        let Change { changes, number, undoes, moves, .. } = Change::read(entry)?;
        let group = undoes.and_then(|number| group_of.get(&number).copied()).unwrap_or_else(|| {
            groups.push(Vec::new());
            groups.len() - 1
        });
        group_of.insert(number, group);
        let kind = match entry.action.as_str() {
            _ if undoes.is_some() => Kind::Move,
            ACTION => Kind::Cancel,
            _ => Kind::Edit,
        };
        let by_ai = |by: &Actor| matches!(by, Actor::Ai(_));
        let back: Vec<_> = changes.iter().cloned().map(PartChange::reversed).collect();
        groups[group].push(Event {
            number,
            turn_id: entry.turn_id,
            by_ai: by_ai(&entry.by),
            kind,
            changes: changes.clone(),
        });
        groups[group].extend(moves.into_iter().enumerate().map(|(i, m)| Event {
            number: m.number,
            turn_id: m.turn_id,
            by_ai: by_ai(&m.by),
            kind: Kind::Move,
            changes: if i % 2 == 0 { back.clone() } else { changes.clone() },
        }));
    }
    groups.iter_mut().for_each(|group| group.sort_by_key(|e| e.number));
    Ok(groups)
}

/// The events that count when this turn is taken back, in order. What someone else undid, be it of the turn or
/// from after it, counts as if it had never been.
fn that_count(groups: &[Vec<Event>], turn_id: TurnId) -> Vec<&Event> {
    let numbers = groups.iter().flatten().filter(|e| e.turn_id == turn_id).map(|e| e.number);
    let end = numbers.max().unwrap_or_default();
    let mut all = Vec::new();
    for group in groups {
        let mut count: Vec<&Event> = Vec::new();
        let mut hidden: Option<&Event> = None;
        for event in group {
            if event.turn_id == turn_id {
                hidden = None;
                count.push(event);
                continue;
            }
            // Redoing a step gives it back to whoever made it. An undo has no such maker.
            if let Some(again) = hidden.take().filter(|e| e.kind != Kind::Move) {
                count.push(again);
                continue;
            }
            match count.pop_if(|last| last.turn_id == turn_id || last.number > end) {
                Some(last) => hidden = Some(last),
                None => count.push(event),
            }
        }
        all.extend(count);
    }
    all.sort_by_key(|e| e.number);
    all
}

/// The scene without the AI turn. Without `turn_id`: the latest one of which something is left.
pub(crate) fn cancel(
    now: &Content,
    history: &[HistoryEntry],
    turn_id: Option<TurnId>,
) -> Result<(Content, CancelledTurn), Error> {
    let groups = events(history)?;
    let mut ai_events: Vec<&Event> = groups.iter().flatten().filter(|e| e.by_ai).collect();
    ai_events.sort_by_key(|e| e.number);
    let turn_id = match turn_id {
        Some(id) if ai_events.iter().any(|e| e.turn_id == id) => id,
        Some(id) => return Err(Error::NotFound { what: Item::Turn, id: id.to_string() }),
        None => {
            let mut turns: Vec<TurnId> = ai_events.iter().rev().map(|e| e.turn_id).collect();
            turns.dedup();
            let left = |id: &TurnId| that_count(&groups, *id).iter().any(|e| e.turn_id == *id);
            turns.into_iter().find(left).ok_or_else(nothing_by_ai)?
        }
    };
    let partial =
        history.first().map(Change::read).transpose()?.is_some_and(|c| c.cut_turns.contains(&turn_id));

    let events = that_count(&groups, turn_id);
    let end = events.iter().rposition(|e| e.turn_id == turn_id).map_or(events.len(), |i| i + 1);
    let (until, after) = events.split_at(end);
    let mine = until.iter().filter(|e| e.turn_id == turn_id).flat_map(|e| &e.changes).collect();
    let later = after
        .iter()
        .flat_map(|e| e.changes.iter().map(|change| Later { change, wanted: e.kind == Kind::Edit }))
        .collect();

    let mut work = Work { now, then: now.clone(), mine, later, kept: Vec::new() };
    let whole = work.tracks()?;
    work.pieces(&whole)?;
    work.order()?;
    let changed = work.then != *now;
    Ok((work.then, CancelledTurn { turn_id, changed, kept: work.kept, partial }))
}

fn nothing_by_ai() -> Error {
    Error::invalid(
        Text::new(
            "이 장면의 편집 기록에 AI가 고친 것이 없어요.",
            "The history of this scene has nothing an AI changed.",
        ),
        Text::new(
            "마지막으로 고친 것 하나를 되돌리려면 undo를 써 주세요.",
            "To take back the last change, use undo.",
        ),
    )
    .for_people(
        Text::new("AI가 고친 것이 남아 있지 않아요.", "Nothing that an AI changed is left."),
        Text::new("더 할 일은 없어요.", "There is nothing to do."),
    )
}

/// The latest turn of an AI, if taking it back would still change something: what `undo_ai_turn` is for.
pub fn ai_turn(scene: &Scene) -> Option<TurnId> {
    // Most scenes were never touched by an AI, and then nobody has to read all of it.
    if !has_ai(&scene.history) {
        return None;
    }
    let (_, cancelled) = cancel(&Content::of(scene), &scene.history, None).ok()?;
    cancelled.changed.then_some(cancelled.turn_id)
}

struct Work<'a> {
    now: &'a Content,
    then: Content,
    mine: Vec<&'a PartChange>,
    later: Vec<Later<'a>>,
    kept: Vec<ScenePart>,
}

impl Work<'_> {
    fn keep(&mut self, part: ScenePart) {
        if !self.kept.contains(&part) {
            self.kept.push(part);
        }
    }

    /// Whether someone changed this piece after the turn and it still shows.
    fn is_protected(&self, part: &ScenePart) -> Result<bool, Error> {
        let mut seen = Vec::new();
        for later in &self.later {
            // A curve that was only written down is no choice of anybody.
            if later.change.follows && matches!(part, ScenePart::Keyframe { .. }) {
                continue;
            }
            if let Some((before, _)) = look(later.change, part)? {
                seen.push((before, later.wanted));
            }
        }
        let (Some((first, _)), Some((_, wanted))) = (seen.first(), seen.last()) else { return Ok(false) };
        let now = self.now.get(part)?;
        Ok(*wanted
            || match part {
                // What is inside a track is looked at piece by piece.
                ScenePart::Track { .. } => now.is_null() != first.is_null(),
                _ => now != *first,
            })
    }

    /// Tracks the turn added or removed. Answers the ones that stay whole.
    fn tracks(&mut self) -> Result<HashSet<TrackId>, Error> {
        let mut whole = HashSet::new();
        let mut done = HashSet::new();
        for change in self.mine.clone() {
            let ScenePart::Track { track_id } = change.part else { continue };
            // The first change tells what was there before the turn.
            if !done.insert(track_id) || self.now.track(track_id).is_some() != change.before.is_null() {
                continue;
            }
            if !change.before.is_null() {
                if self.is_protected(&change.part)? {
                    self.keep(change.part.clone());
                } else {
                    self.then.set(&change.part, change.before.clone())?;
                }
                continue;
            }
            // Added by the turn. If someone cared about the track itself, all of it stays; if only about
            // some of its keyframes, the track stays with those. A keyframe they removed needs no track.
            let mut touched = Vec::new();
            for later in self.later.iter().filter(|later| !later.change.follows) {
                let part = &later.change.part;
                let removed = matches!(part, ScenePart::Keyframe { .. }) && self.now.get(part)?.is_null();
                if part.track_id() == Some(track_id) && !removed && self.is_protected(part)? {
                    touched.push(part);
                }
            }
            let only_keyframes = touched.iter().all(|part| matches!(part, ScenePart::Keyframe { .. }));
            if !only_keyframes || self.was_moved(track_id)? {
                whole.insert(track_id);
                self.keep(change.part.clone());
            } else if !touched.is_empty() {
                self.keep(change.part.clone());
            } else {
                self.then.set(&change.part, Value::Null)?;
            }
        }
        Ok(whole)
    }

    /// Everything but the coming, going and order of tracks.
    fn pieces(&mut self, whole: &HashSet<TrackId>) -> Result<(), Error> {
        let mut done = HashSet::new();
        let mut keyframes = Vec::new();
        let mut parts: Vec<ScenePart> = self.mine.iter().map(|c| c.part.clone()).collect();
        // A track that went and came back in the turn may have come back different.
        for change in self.mine.iter().filter(|c| matches!(c.part, ScenePart::Track { .. })) {
            let now = change.part.track_id().and_then(|id| self.now.track(id));
            if let (Some(now), Some(before)) = (now, read_track(&change.before)?) {
                compare_track(&before, now, &mut parts);
            }
        }
        parts.retain(|p| !matches!(p, ScenePart::Track { .. } | ScenePart::TrackOrder));
        for part in &parts {
            if !done.insert(part) {
                continue;
            }
            if let Some(id) = part.track_id() {
                if whole.contains(&id) {
                    continue;
                }
                if self.then.track(id).is_none() {
                    // Gone because the turn had added it, or because someone removed it later.
                    let was_there = self.mine.iter().find(|c| c.part == ScenePart::Track { track_id: id });
                    if was_there.is_none_or(|c| !c.before.is_null()) {
                        self.keep(ScenePart::Track { track_id: id });
                    }
                    continue;
                }
            }
            let before = self.before(part)?;
            let is_piece_of_new_track = before.is_null()
                && !matches!(
                    part,
                    ScenePart::Keyframe { .. } | ScenePart::ExportSetting { .. } | ScenePart::Visible { .. }
                );
            if is_piece_of_new_track || self.then.get(part)? == before {
                continue;
            }
            if self.is_protected(part)? {
                self.keep(part.clone());
            } else if let ScenePart::Keyframe { track_id, .. } = part {
                // All of them go first, so that two that swapped places do not meet.
                self.then.set(part, Value::Null)?;
                if let Ok(keyframe) = serde_json::from_value::<Keyframe>(before) {
                    keyframes.push((*track_id, keyframe));
                }
            } else {
                self.then.set(part, before)?;
            }
        }
        for (track_id, keyframe) in keyframes {
            let Some(track) = self.then.tracks.iter_mut().find(|t| t.id == track_id) else { continue };
            // Someone put another keyframe at this moment later. That one wins.
            match track.keyframes.iter().find(|k| (k.t - keyframe.t).abs() < SAME_MOMENT).map(|k| k.id) {
                Some(keyframe_id) => self.keep(ScenePart::Keyframe { track_id, keyframe_id }),
                None => insert(&mut track.keyframes, keyframe),
            }
        }
        Ok(())
    }

    /// The value before the turn.
    fn before(&self, part: &ScenePart) -> Result<Value, Error> {
        for change in &self.mine {
            if let Some((before, _)) = look(change, part)? {
                return Ok(before);
            }
        }
        Ok(Value::Null)
    }

    fn order(&mut self) -> Result<(), Error> {
        let mut mine = Vec::new();
        for change in self.mine.iter().filter(|c| c.part == ScenePart::TrackOrder) {
            mine.push(orders(change)?);
        }
        let (Some((before, _)), Some((_, after))) = (mine.first(), mine.last()) else { return Ok(()) };
        let now = self.now.order();
        let order = if self.order_is_protected()? {
            if !same_order(before, after) && !same_order(before, &now) {
                self.keep(ScenePart::TrackOrder);
            }
            merge(&now, before)
        } else {
            merge(before, &now)
        };
        self.then.tracks.sort_by_key(|t| order.iter().position(|id| *id == t.id).unwrap_or(order.len()));
        Ok(())
    }

    /// The steps after the turn that moved tracks, as the order before and after.
    fn moves(&self) -> Result<Vec<(Orders, bool)>, Error> {
        let mut moves = Vec::new();
        for later in self.later.iter().filter(|l| l.change.part == ScenePart::TrackOrder) {
            let (before, after) = orders(later.change)?;
            if !same_order(&before, &after) {
                moves.push(((before, after), later.wanted));
            }
        }
        Ok(moves)
    }

    fn order_is_protected(&self) -> Result<bool, Error> {
        let moves = self.moves()?;
        let (Some(((first, _), _)), Some(((_, last), wanted))) = (moves.first(), moves.last()) else {
            return Ok(false);
        };
        // Once tracks are gone, those that are left can stand as they did before anybody moved one, and a single track
        // always does. So what counts as well is how all of them stood after the last move.
        Ok(*wanted || !same_order(first, last) || !same_order(first, &self.now.order()))
    }

    /// Whether someone moved this track up or down after the turn.
    fn was_moved(&self, id: TrackId) -> Result<bool, Error> {
        let without = |order: &[TrackId]| order.iter().copied().filter(|o| *o != id).collect::<Vec<_>>();
        Ok(self.order_is_protected()?
            && self.moves()?.iter().any(|((before, after), wanted)| {
                *wanted && before.contains(&id) && same_order(&without(before), &without(after))
            }))
    }
}

/// What a change says about a piece: its value before and after. Adding or removing a track says something
/// about everything in it.
fn look(change: &PartChange, part: &ScenePart) -> Result<Option<(Value, Value)>, Error> {
    if change.part == *part {
        return Ok(Some((change.before.clone(), change.after.clone())));
    }
    let ScenePart::Track { track_id } = change.part else { return Ok(None) };
    if part.track_id() != Some(track_id) {
        return Ok(None);
    }
    let inside = |track: &Value| read_track(track)?.map_or(Ok(Value::Null), |track| get(&track, part));
    Ok(Some((inside(&change.before)?, inside(&change.after)?)))
}

fn read_track(value: &Value) -> Result<Option<Track>, Error> {
    serde_json::from_value(value.clone()).map_err(Error::internal)
}

/// The order of all tracks before and after a change.
type Orders = (Vec<TrackId>, Vec<TrackId>);

fn orders(change: &PartChange) -> Result<Orders, Error> {
    let read = |value: &Value| serde_json::from_value(value.clone()).map_err(Error::internal);
    Ok((read(&change.before)?, read(&change.after)?))
}

/// Whether the tracks that are in both stand in the same order.
fn same_order(a: &[TrackId], b: &[TrackId]) -> bool {
    a.iter().filter(|id| b.contains(id)).eq(b.iter().filter(|id| a.contains(id)))
}

/// `base`, with the ones only in `other` put below the same track as there.
fn merge(base: &[TrackId], other: &[TrackId]) -> Vec<TrackId> {
    let mut order = base.to_vec();
    for (i, id) in other.iter().enumerate() {
        if !order.contains(id) {
            let above = other[..i].iter().rev().find_map(|above| order.iter().position(|o| o == above));
            order.insert(above.map_or(0, |place| place + 1), *id);
        }
    }
    order
}
