//! The history: undo, redo, its limit, and taking back a whole AI turn.
#![allow(clippy::unwrap_used, clippy::panic)]

mod common;

use common::*;
use proptest::prelude::*;
use serde_json::{Value, json};
use teseract_core::*;
use teseract_timeline::*;

/// A scene with its turn, and a clock and ids that count up.
#[derive(Debug, Clone)]
struct Desk {
    scene: Scene,
    activity: Activity,
    now: u64,
    limit: u32,
}

impl Desk {
    fn new() -> Self {
        Self { scene: scene(vec![]), activity: Activity::new(at(0)), now: 0, limit: 500 }
    }

    fn id(&mut self) -> Uuid {
        self.now += 1;
        Uuid::from_u128(1000 + u128::from(self.now))
    }

    /// Gives the scene to someone, in a new turn.
    fn turn(&mut self, who: &Actor) -> TurnId {
        let id = TurnId(self.id());
        let old = holder(&self.scene);
        release_turn(&mut self.scene.turn, &old, at(self.now));
        take_turn(&mut self.scene.turn, &mut self.activity, who, Presence::Calls, id, IDLE, at(self.now))
            .unwrap();
        id
    }

    fn run<T>(&mut self, run: impl FnOnce(&mut SceneEditor) -> Result<T, Error>) -> Result<T, Error> {
        let who = holder(&self.scene);
        let id = TurnId(self.id());
        let (stamp, _) =
            begin_edit(&mut self.scene.turn, &mut self.activity, &who, id, IDLE, at(self.now)).unwrap();
        run(&mut SceneEditor::new(&mut self.scene, stamp, self.limit))
    }

    fn add(&mut self, kind: TrackKind) -> TrackId {
        let id = TrackId(self.id());
        let settings = match kind {
            TrackKind::Orbit => json!({"center": [0, 0, 0]}),
            _ => Value::Null,
        };
        self.run(|e| e.track_add(NewTrack { id, kind, settings, name: None, color: None })).unwrap();
        id
    }

    fn set(&mut self, track_id: TrackId, t: f64, value: f64) -> KeyframeId {
        self.put(track_id, None, t, value)
    }

    fn put(&mut self, track_id: TrackId, keyframe_id: Option<KeyframeId>, t: f64, value: f64) -> KeyframeId {
        let new = KeyframeId(self.id());
        let edit = KeyframeEdit {
            track_id,
            keyframe_id,
            t,
            value: KeyframeValue::Number(value),
            interpolation: None,
            tangent_in: None,
            tangent_out: None,
            ease: Ease::default(),
        };
        self.run(|e| e.keyframe_set(edit, new)).unwrap()
    }

    fn rename(&mut self, id: TrackId, name: &str) {
        let edit = TrackEdit { name: Some(name.into()), ..TrackEdit::default() };
        self.run(|e| e.track_update(id, edit)).unwrap();
    }

    fn place(&mut self, id: TrackId, order: usize) {
        self.run(|e| e.track_update(id, TrackEdit { order: Some(order), ..TrackEdit::default() })).unwrap();
    }

    fn undo(&mut self) {
        self.run(|e| e.undo().map(|_| ())).unwrap();
    }

    fn redo(&mut self) {
        self.run(|e| e.redo().map(|_| ())).unwrap();
    }

    /// Every scene that pressing undo or redo again and again leads to.
    fn reachable(&self) -> Vec<Scene> {
        let mut found = vec![content(&self.scene)];
        for back in [true, false] {
            let mut desk = self.clone();
            while desk.run(|e| if back { e.undo().map(|_| ()) } else { e.redo().map(|_| ()) }).is_ok() {
                found.push(content(&desk.scene));
            }
        }
        found
    }

    fn cancel(&mut self, turn: Option<TurnId>) -> CancelledTurn {
        self.run(|e| e.undo_ai_turn(turn)).unwrap()
    }

    /// `(t, value)` of a track.
    fn list(&self, id: TrackId) -> Vec<(f64, f64)> {
        let track = self.scene.tracks.iter().find(|t| t.id == id).unwrap();
        track.keyframes.iter().map(|k| (k.t, number(&k.value))).collect()
    }

    fn order(&self) -> Vec<TrackId> {
        self.scene.tracks.iter().map(|t| t.id).collect()
    }
}

/// Who has the scene. Free scenes are for the person.
fn holder(scene: &Scene) -> Actor {
    match &scene.turn.holder {
        TurnHolder::Ai(name) => Actor::Ai(name.clone()),
        _ => Actor::Human,
    }
}

/// The scene without its turn and history.
fn content(scene: &Scene) -> Scene {
    Scene { turn: Turn::free(at(0)), history: vec![], ..scene.clone() }
}

fn saved_and_loaded(scene: &Scene) -> Scene {
    serde_json::from_str(&serde_json::to_string(scene).unwrap()).unwrap()
}

#[test]
fn a_step_says_who_when_which_turn_and_what() {
    let mut desk = Desk::new();
    let turn_id = desk.turn(&ai("claude-code"));
    desk.run(|e| e.rename("New")).unwrap();
    let entry = &desk.scene.history[0];
    assert_eq!((entry.by.to_string().as_str(), entry.turn_id), ("ai:claude-code", turn_id));
    assert_eq!((entry.at, entry.action.as_str(), entry.undone), (at(desk.now), "scene_rename", false));
    assert_eq!(
        entry.change,
        json!({"changes": [{"part": "name", "before": "Scene", "after": "New"}], "number": 1})
    );
    // Nothing different: no step.
    desk.run(|e| e.rename("New")).unwrap();
    assert_eq!(desk.scene.history.len(), 1);
}

#[test]
fn undo_and_redo_one_by_one() {
    let mut desk = Desk::new();
    let error = desk.run(|e| e.undo().map(|_| ())).unwrap_err();
    assert_eq!(error.code(), ErrorCode::InvalidArgument);
    desk.run(|e| e.rename("A")).unwrap();
    desk.turn(&ai("a"));
    desk.run(|e| e.rename("B")).unwrap();
    // Whoever made it.
    desk.turn(&Actor::Human);
    desk.run(|e| e.undo().map(|done| assert_eq!(done.by, ai("a")))).unwrap();
    assert_eq!(desk.scene.name, "A");
    assert_eq!(desk.scene.history.iter().map(|e| e.undone).collect::<Vec<_>>(), [false, true]);
    desk.undo();
    assert_eq!(desk.scene.name, "Scene");
    desk.run(|e| e.redo().map(|done| assert!(!done.undone))).unwrap();
    assert_eq!(desk.scene.name, "A");
    // A new change drops what could be redone.
    desk.run(|e| e.rename("C")).unwrap();
    assert_eq!(desk.scene.history.len(), 2);
    assert!(desk.run(|e| e.redo().map(|_| ())).is_err());
    desk.undo();
    assert_eq!(desk.scene.name, "A");
}

#[test]
fn the_oldest_steps_go_first() {
    let mut desk = Desk::new();
    desk.limit = 3;
    for name in ["1", "2", "3", "4", "5"] {
        desk.run(|e| e.rename(name)).unwrap();
    }
    assert_eq!(desk.scene.history.len(), 3);
    (0..3).for_each(|_| desk.undo());
    assert_eq!(desk.scene.name, "2");
    assert!(desk.run(|e| e.undo().map(|_| ())).is_err());
    // A smaller limit takes effect with the next change.
    (0..3).for_each(|_| desk.run(|e| e.redo().map(|_| ())).unwrap());
    desk.limit = 1;
    desk.run(|e| e.rename("6")).unwrap();
    assert_eq!(desk.scene.history.len(), 1);
}

#[test]
fn an_ai_turn_is_taken_back_whole() {
    let mut desk = Desk::new();
    let fov = desk.add(TrackKind::Fov);
    let old = desk.set(fov, 1.0, 50.0);
    desk.set(fov, 2.0, 60.0);
    let before = content(&desk.scene);
    let turn_id = desk.turn(&ai("a"));
    desk.put(fov, Some(old), 2.0, 10.0);
    desk.set(fov, 1.0, 20.0);
    let roll = desk.add(TrackKind::Roll);
    desk.set(roll, 0.0, 5.0);
    desk.place(roll, 1);
    desk.run(|e| e.set_export_settings(&json!({"fps": 24}))).unwrap();
    desk.run(|e| e.track_remove(fov)).unwrap();
    let after = content(&desk.scene);

    desk.turn(&Actor::Human);
    let answer = desk.cancel(None);
    assert_eq!(answer, CancelledTurn { turn_id, changed: true, kept: vec![], partial: false });
    assert_eq!(content(&desk.scene), before);
    // It is one step, done by the person, and can be undone and redone.
    let last = desk.scene.history.last().unwrap();
    assert_eq!((last.action.as_str(), &last.by), ("undo_ai_turn", &Actor::Human));
    desk.undo();
    assert_eq!(content(&desk.scene), after);
    desk.run(|e| e.redo().map(|_| ())).unwrap();
    assert_eq!(content(&desk.scene), before);
    // Again: nothing is left to do, and no empty step appears.
    let steps = desk.scene.history.len();
    let answer = desk.cancel(None);
    assert_eq!(answer, CancelledTurn { turn_id, changed: false, kept: vec![], partial: false });
    assert_eq!(desk.scene.history.len(), steps);
}

#[test]
fn later_changes_are_kept() {
    let mut desk = Desk::new();
    let fov = desk.add(TrackKind::Fov);
    let (a, b) = (desk.set(fov, 1.0, 1.0), desk.set(fov, 2.0, 2.0));
    let turn_id = desk.turn(&ai("a"));
    desk.put(fov, Some(a), 1.0, 10.0);
    desk.put(fov, Some(b), 2.0, 20.0);
    desk.rename(fov, "AI");
    desk.run(|e| e.set_export_settings(&json!({"fps": 24, "width": 640}))).unwrap();
    desk.turn(&Actor::Human);
    desk.put(fov, Some(b), 3.0, 21.0);
    desk.run(|e| e.set_export_settings(&json!({"width": 800}))).unwrap();
    // Changed and undone again: not a later change.
    desk.put(fov, Some(a), 1.0, 11.0);
    desk.undo();

    let answer = desk.cancel(Some(turn_id));
    let kept = [
        ScenePart::Keyframe { track_id: fov, keyframe_id: b },
        ScenePart::ExportSetting { name: "width".into() },
    ];
    assert_eq!(answer.kept, kept);
    assert_eq!(desk.list(fov), [(1.0, 1.0), (3.0, 21.0)]);
    assert_eq!(desk.scene.tracks[0].name, "fov");
    assert_eq!((desk.scene.export_settings.fps, desk.scene.export_settings.width), (60.0, 800));
}

#[test]
fn a_value_the_person_chose_stays_even_if_it_is_the_one_of_the_ai() {
    let mut desk = Desk::new();
    let fov = desk.add(TrackKind::Fov);
    let key = desk.set(fov, 1.0, 1.0);
    desk.turn(&ai("a"));
    desk.put(fov, Some(key), 1.0, 5.0);
    desk.turn(&Actor::Human);
    desk.put(fov, Some(key), 1.0, 7.0);
    desk.put(fov, Some(key), 1.0, 5.0);
    let answer = desk.cancel(None);
    assert_eq!(answer.kept, [ScenePart::Keyframe { track_id: fov, keyframe_id: key }]);
    assert_eq!(desk.list(fov), [(1.0, 5.0)]);
}

#[test]
fn another_ai_counts_as_later_too_unless_it_was_taken_back() {
    let mut desk = Desk::new();
    let fov = desk.add(TrackKind::Fov);
    let key = desk.set(fov, 1.0, 1.0);
    let first = desk.turn(&ai("a"));
    desk.put(fov, Some(key), 1.0, 2.0);
    let second = desk.turn(&ai("b"));
    desk.put(fov, Some(key), 1.0, 3.0);
    desk.turn(&Actor::Human);

    let answer = desk.cancel(Some(first));
    assert_eq!((answer.changed, answer.kept.len()), (false, 1));
    assert_eq!(desk.cancel(None).turn_id, second);
    assert_eq!(desk.list(fov), [(1.0, 2.0)]);
    // Now nothing of b is left, so a's change can go as well.
    let answer = desk.cancel(Some(first));
    assert_eq!((answer.changed, answer.kept.len()), (true, 0));
    assert_eq!(desk.list(fov), [(1.0, 1.0)]);
}

#[test]
fn a_new_track_someone_worked_on_stays() {
    let build = || {
        let mut desk = Desk::new();
        desk.turn(&ai("a"));
        let fov = desk.add(TrackKind::Fov);
        let key = desk.set(fov, 1.0, 1.0);
        desk.set(fov, 2.0, 2.0);
        desk.turn(&Actor::Human);
        (desk, fov, key)
    };
    let track = |track_id| ScenePart::Track { track_id };

    // One keyframe: it stays, with its track. The others go.
    let (mut desk, fov, key) = build();
    desk.put(fov, Some(key), 1.5, 9.0);
    let answer = desk.cancel(None);
    assert_eq!(answer.kept, [track(fov), ScenePart::Keyframe { track_id: fov, keyframe_id: key }]);
    assert_eq!(desk.list(fov), [(1.5, 9.0)]);

    // A keyframe they only removed is no reason to keep the track.
    let (mut desk, _, key) = build();
    desk.run(|e| e.keyframe_remove(key)).unwrap();
    assert_eq!(desk.cancel(None).kept, []);
    assert_eq!(desk.order(), []);

    // The track itself: all of it stays.
    let (mut desk, fov, _) = build();
    desk.rename(fov, "Mine");
    let answer = desk.cancel(None);
    assert_eq!((answer.kept, answer.changed), (vec![track(fov)], false));
    assert_eq!(desk.list(fov).len(), 2);

    // Moving it up or down counts too.
    let (mut desk, fov, _) = build();
    desk.add(TrackKind::Roll);
    desk.place(fov, 0);
    assert_eq!(desk.cancel(None).kept, [track(fov)]);

    // Another track beside it does not matter.
    let (mut desk, _, _) = build();
    let roll = desk.add(TrackKind::Roll);
    assert_eq!(desk.cancel(None).kept, []);
    assert_eq!(desk.order(), [roll]);

    // Removed by the person: it stays removed, and there is nothing to tell.
    let (mut desk, fov, _) = build();
    desk.run(|e| e.track_remove(fov)).unwrap();
    let answer = desk.cancel(None);
    assert_eq!((answer.kept, answer.changed), (vec![], false));
}

#[test]
fn a_track_the_person_removed_stays_removed() {
    let mut desk = Desk::new();
    let fov = desk.add(TrackKind::Fov);
    desk.turn(&ai("a"));
    desk.set(fov, 1.0, 1.0);
    desk.turn(&Actor::Human);
    desk.run(|e| e.track_remove(fov)).unwrap();
    let answer = desk.cancel(None);
    assert_eq!((answer.kept, answer.changed), (vec![ScenePart::Track { track_id: fov }], false));
}

#[test]
fn a_moment_that_is_taken_now_stays_as_it_is() {
    let mut desk = Desk::new();
    let fov = desk.add(TrackKind::Fov);
    let old = desk.set(fov, 1.0, 1.0);
    desk.turn(&ai("a"));
    desk.put(fov, Some(old), 5.0, 1.0);
    desk.turn(&Actor::Human);
    let mine = desk.set(fov, 1.0, 7.0);
    let answer = desk.cancel(None);
    assert_eq!(answer.kept, [ScenePart::Keyframe { track_id: fov, keyframe_id: mine }]);
    assert_eq!(desk.list(fov), [(1.0, 7.0)]);
}

#[test]
fn a_timelapse_is_kept_or_taken_back_as_a_pair() {
    let mut desk = Desk::new();
    let lapse = desk.add(TrackKind::Timelapse);
    let a = desk.set(lapse, 1.0, 100.0);
    let b = desk.set(lapse, 2.0, 200.0);
    desk.turn(&ai("a"));
    desk.put(lapse, Some(b), 2.0, 900.0);
    desk.turn(&Actor::Human);
    // With b back at 200 this would run backwards.
    desk.put(lapse, Some(a), 1.0, 800.0);
    let answer = desk.cancel(None);
    assert_eq!(answer.kept, [ScenePart::Timelapse { track_id: lapse }]);
    assert_eq!(desk.list(lapse), [(1.0, 800.0), (2.0, 900.0)]);
}

#[test]
fn removed_tracks_come_back_to_their_place() {
    let mut desk = Desk::new();
    let kinds = [TrackKind::Fov, TrackKind::Roll, TrackKind::Speed];
    let [c, b, a] = kinds.map(|kind| desk.add(kind));
    assert_eq!(desk.order(), [a, b, c]);
    desk.turn(&ai("a"));
    desk.run(|e| e.track_remove(b)).unwrap();
    desk.turn(&Actor::Human);
    desk.place(c, 0);
    let new = desk.add(TrackKind::Fov);
    assert_eq!(desk.order(), [new, c, a]);
    assert_eq!(desk.cancel(None).kept, []);
    assert_eq!(desk.order(), [new, c, a, b]);

    // The AI moved something and so did the person: the later order stays.
    desk.turn(&ai("a"));
    desk.place(a, 0);
    desk.turn(&Actor::Human);
    desk.place(b, 0);
    let answer = desk.cancel(None);
    assert_eq!((answer.kept, answer.changed), (vec![ScenePart::TrackOrder], false));
    assert_eq!(desk.order(), [b, a, new, c]);
}

#[test]
fn a_turn_that_is_partly_forgotten() {
    let mut desk = Desk::new();
    desk.limit = 4;
    let turn_id = desk.turn(&ai("a"));
    for name in ["1", "2", "3", "4", "5"] {
        desk.run(|e| e.rename(name)).unwrap();
    }
    desk.scene = saved_and_loaded(&desk.scene);
    desk.turn(&Actor::Human);
    desk.run(|e| e.set_range(RangeEdit { start_tick: Some(5), ..RangeEdit::default() })).unwrap();
    let answer = desk.cancel(None);
    assert_eq!((answer.partial, answer.changed), (true, true));
    // Steps 1 and 2 are gone.
    assert_eq!(desk.scene.name, "2");

    // Forgotten altogether, unknown, or not by an AI.
    (0..5).for_each(|i| desk.run(|e| e.rename(&format!("mine {i}"))).unwrap());
    let human = desk.scene.history[0].turn_id;
    for id in [turn_id, human, TurnId::random()] {
        let error = desk.run(|e| e.undo_ai_turn(Some(id))).unwrap_err();
        assert_eq!(error.code(), ErrorCode::NotFound);
    }
    assert_eq!(desk.run(|e| e.undo_ai_turn(None)).unwrap_err().code(), ErrorCode::InvalidArgument);
}

#[test]
fn a_forgotten_step_is_remembered_through_undo() {
    let mut desk = Desk::new();
    desk.limit = 1;
    desk.turn(&ai("a"));
    desk.run(|e| e.rename("1")).unwrap();
    desk.run(|e| e.rename("2")).unwrap();
    desk.undo();
    desk.run(|e| e.rename("3")).unwrap();
    assert!(desk.cancel(None).partial);
}

/// The person set fov from 70 to 40.
fn seventy_then_forty() -> (Desk, TrackId) {
    let mut desk = Desk::new();
    let fov = desk.add(TrackKind::Fov);
    let key = desk.set(fov, 0.0, 70.0);
    desk.put(fov, Some(key), 0.0, 40.0);
    (desk, fov)
}

#[test]
fn what_an_ai_undid_belongs_to_its_turn() {
    for (edits, reload) in [(true, false), (true, true), (false, false), (false, true)] {
        let (mut desk, fov) = seventy_then_forty();
        let before = content(&desk.scene);
        let turn_id = desk.turn(&ai("a"));
        desk.undo();
        if edits {
            desk.add(TrackKind::Roll);
        }
        if reload {
            desk.scene = saved_and_loaded(&desk.scene);
        }
        let by_ai = content(&desk.scene);
        desk.turn(&Actor::Human);
        let answer = desk.cancel(None);
        assert_eq!(answer, CancelledTurn { turn_id, changed: true, kept: vec![], partial: false });
        assert_eq!(content(&desk.scene), before);
        assert_eq!(desk.list(fov), [(0.0, 40.0)]);
        // One step like any other.
        desk.undo();
        assert_eq!(content(&desk.scene), by_ai);
        desk.redo();
        assert_eq!(content(&desk.scene), before);
        assert!(!desk.cancel(None).changed);
    }
}

#[test]
fn undo_goes_back_through_what_an_ai_undid() {
    let (mut desk, fov) = seventy_then_forty();
    desk.turn(&ai("a"));
    desk.undo();
    let roll = desk.add(TrackKind::Roll);
    desk.turn(&Actor::Human);
    // Newest first: the roll, the undo of the AI, then the person's own step.
    desk.undo();
    assert_eq!((desk.order(), desk.list(fov)), (vec![fov], vec![(0.0, 70.0)]));
    desk.undo();
    assert_eq!(desk.list(fov), [(0.0, 40.0)]);
    desk.undo();
    assert_eq!(desk.list(fov), [(0.0, 70.0)]);
    (0..3).for_each(|_| desk.redo());
    assert_eq!((desk.order(), desk.list(fov)), (vec![roll, fov], vec![(0.0, 70.0)]));
    let steps: Vec<_> = desk.scene.history.iter().map(|e| (e.action.clone(), e.by.to_string())).collect();
    assert_eq!(steps[3..], [("undo".into(), "ai:a".into()), ("track_add".into(), "ai:a".into())]);
}

#[test]
fn an_ai_does_not_drop_what_a_person_can_redo() {
    let (mut desk, fov) = seventy_then_forty();
    desk.undo();
    desk.turn(&ai("a"));
    desk.add(TrackKind::Roll);
    desk.turn(&Actor::Human);
    desk.undo();
    desk.undo();
    assert_eq!(desk.list(fov), [(0.0, 40.0)]);
}

#[test]
fn what_a_person_undid_and_replaced_is_gone_as_always() {
    let (mut desk, fov) = seventy_then_forty();
    let steps = desk.scene.history.len();
    desk.undo();
    desk.turn(&Actor::Human);
    desk.set(fov, 0.0, 50.0);
    assert_eq!(desk.scene.history.len(), steps);
    desk.undo();
    assert_eq!(desk.list(fov), [(0.0, 70.0)]);
}

#[test]
fn a_person_keeps_what_an_ai_undid_even_after_a_change() {
    // The person goes on without pressing the button first. The undo of the AI can still be taken back.
    let (mut desk, fov) = seventy_then_forty();
    desk.turn(&ai("a"));
    desk.undo();
    desk.turn(&Actor::Human);
    let roll = desk.add(TrackKind::Roll);
    assert_eq!(desk.cancel(None).kept, []);
    assert_eq!((desk.order(), desk.list(fov)), (vec![roll, fov], vec![(0.0, 40.0)]));

    // Unless the person set that value anew.
    let (mut desk, fov) = seventy_then_forty();
    desk.turn(&ai("a"));
    desk.undo();
    desk.turn(&Actor::Human);
    let key = desk.set(fov, 0.0, 55.0);
    let answer = desk.cancel(None);
    assert_eq!(answer.kept, [ScenePart::Keyframe { track_id: fov, keyframe_id: key }]);
    assert_eq!(desk.list(fov), [(0.0, 55.0)]);
}

#[test]
fn what_an_ai_did_again_belongs_to_its_turn() {
    let (mut desk, fov) = seventy_then_forty();
    desk.undo();
    let turn_id = desk.turn(&ai("a"));
    desk.redo();
    assert_eq!(desk.list(fov), [(0.0, 40.0)]);
    desk.turn(&Actor::Human);
    let answer = desk.cancel(None);
    assert_eq!((answer.turn_id, answer.changed, answer.kept), (turn_id, true, vec![]));
    assert_eq!(desk.list(fov), [(0.0, 70.0)]);
}

#[test]
fn a_track_that_went_and_came_back_different_is_put_right() {
    let mut desk = Desk::new();
    let fov = desk.add(TrackKind::Fov);
    desk.turn(&ai("a"));
    desk.set(fov, 0.0, 1.0);
    desk.run(|e| e.track_remove(fov)).unwrap();
    desk.cancel(None);
    assert_eq!(desk.list(fov), []);
    // Two undos bring back the track as it was with the keyframe.
    let turn_id = desk.turn(&ai("a"));
    desk.undo();
    desk.undo();
    assert_eq!(desk.list(fov), [(0.0, 1.0)]);
    let answer = desk.cancel(Some(turn_id));
    assert_eq!((answer.changed, answer.kept), (true, vec![]));
    assert_eq!(desk.list(fov), []);
}

#[test]
fn an_undo_that_was_a_step_is_not_forgotten_when_that_step_goes() {
    // The AI undoes a step, takes its own turn back, and undoes all of it again.
    let (mut desk, fov) = seventy_then_forty();
    let turn_id = desk.turn(&ai("a"));
    desk.undo();
    desk.cancel(None);
    (0..3).for_each(|_| desk.undo());
    assert_eq!(desk.list(fov), [(0.0, 70.0)]);
    desk.turn(&Actor::Human);
    desk.run(|e| e.rename("mine")).unwrap();
    assert!(desk.cancel(Some(turn_id)).changed);
    assert_eq!((desk.scene.name.as_str(), desk.list(fov)), ("mine", vec![(0.0, 40.0)]));
}

#[test]
fn a_person_who_redoes_what_an_ai_undid_has_nothing_left_to_cancel() {
    let (mut desk, fov) = seventy_then_forty();
    let turn_id = desk.turn(&ai("a"));
    desk.undo();
    desk.turn(&Actor::Human);
    desk.redo();
    let answer = desk.cancel(Some(turn_id));
    assert_eq!((answer.changed, answer.kept), (false, vec![]));
    assert_eq!(desk.list(fov), [(0.0, 40.0)]);
}

#[test]
fn undoing_a_part_of_an_ai_turn_does_not_protect_the_rest() {
    // Also when another AI has worked since, so that the undo became a step of its own.
    for other_ai in [false, true] {
        let mut desk = Desk::new();
        let fov = desk.add(TrackKind::Fov);
        let key = desk.set(fov, 0.0, 1.0);
        let turn_id = desk.turn(&ai("a"));
        desk.put(fov, Some(key), 0.0, 2.0);
        desk.put(fov, Some(key), 0.0, 3.0);
        desk.turn(&Actor::Human);
        desk.undo();
        if other_ai {
            desk.turn(&ai("b"));
            desk.add(TrackKind::Roll);
            desk.turn(&Actor::Human);
        }
        assert_eq!(desk.cancel(Some(turn_id)).kept, []);
        assert_eq!(desk.list(fov), [(0.0, 1.0)]);
    }
}

/// Only the order of what is left can be compared, and with one track left there is none. A track that somebody moved
/// stays all the same, also when the turn is taken back a second time.
#[test]
fn taking_back_a_turn_twice_changes_nothing_more() {
    let mut desk = Desk::new();
    let first = desk.turn(&ai("a"));
    // A new track comes on top.
    let [one, two, moved] = [TrackKind::Fov; 3].map(|kind| desk.add(kind));
    desk.turn(&ai("a"));
    desk.place(moved, 2);
    // Takes back the move, and then the taking back.
    desk.turn(&ai("a"));
    assert!(desk.cancel(None).changed);
    assert!(desk.cancel(None).changed);
    assert_eq!(desk.order(), [two, one, moved]);

    desk.turn(&Actor::Human);
    assert!(desk.cancel(Some(first)).changed);
    assert_eq!(desk.order(), [moved]);
    let again = desk.cancel(Some(first));
    assert_eq!((again.changed, desk.order()), (false, vec![moved]));
}

/// The same with somebody's own work: they move a track of the AI and put a keyframe on it, another AI moves it away, and
/// that is taken back. Their keyframe was never lost, but the track with the keyframes of the AI was.
#[test]
fn what_somebody_moved_stays_when_a_turn_is_taken_back_twice() {
    let mut desk = Desk::new();
    let first = desk.turn(&ai("a"));
    // A new track comes on top.
    let [one, two, moved] = [TrackKind::Fov; 3].map(|kind| desk.add(kind));
    desk.set(moved, 1.0, 70.0);
    desk.turn(&Actor::Human);
    desk.place(moved, 2);
    let without = desk.clone();
    desk.set(moved, 2.0, 50.0);
    for mut desk in [desk, without] {
        let second = desk.turn(&ai("b"));
        desk.place(moved, 0);
        desk.turn(&Actor::Human);
        desk.cancel(Some(second));
        assert_eq!(desk.order(), [two, one, moved]);
        // Nothing is left to take back that the editor would offer: whoever comes here has named the turn.
        assert_eq!(ai_turn(&desk.scene), None);
        // Also the first time, if the others are gone already.
        let mut alone = desk.clone();
        alone.run(|e| e.track_remove(one)).unwrap();
        alone.run(|e| e.track_remove(two)).unwrap();
        for mut desk in [desk, alone] {
            desk.cancel(Some(first));
            assert_eq!(desk.order(), [moved]);
            let once = desk.scene.tracks.clone();
            let again = desk.cancel(Some(first));
            assert_eq!((again.changed, &desk.scene.tracks), (false, &once));
        }
    }
}

#[test]
fn an_undo_that_fell_out_of_the_history_is_reported() {
    let (mut desk, fov) = seventy_then_forty();
    let turn_id = desk.turn(&ai("a"));
    desk.undo();
    desk.limit = 2;
    desk.run(|e| e.rename("1")).unwrap();
    desk.run(|e| e.rename("2")).unwrap();
    let answer = desk.cancel(Some(turn_id));
    assert!(answer.partial);
    assert_eq!((desk.scene.name.as_str(), desk.list(fov)), ("Scene", vec![(0.0, 70.0)]));
    // Only steps of others fell out: nothing of the turn is missing.
    let (mut desk, _) = seventy_then_forty();
    let turn_id = desk.turn(&ai("a"));
    desk.limit = 2;
    desk.undo();
    desk.run(|e| e.rename("1")).unwrap();
    assert!(!desk.cancel(Some(turn_id)).partial);
}

#[test]
fn a_history_that_cannot_be_read_changes_nothing() {
    let mut desk = Desk::new();
    desk.run(|e| e.rename("A")).unwrap();
    desk.scene.history[0].change = json!({"changes": [{"part": "nonsense", "before": 1, "after": 2}]});
    let before = desk.scene.clone();
    let error = desk.run(|e| e.undo().map(|_| ())).unwrap_err();
    assert_eq!(error.code(), ErrorCode::Internal);
    assert_eq!(content(&desk.scene), content(&before));
    assert_eq!(desk.scene.history, before.history);
    // It does not stand in the way of new edits either.
    desk.run(|e| e.rename("B")).unwrap();
    desk.undo();
    assert_eq!(desk.scene.name, "A");
}

/// Numbers that pick what to do, to which track and keyframe, when and with which value.
type Action = (u8, usize, usize, f64, f64);

fn actions(count: std::ops::Range<usize>) -> impl Strategy<Value = Vec<Action>> {
    let moment = prop_oneof![(0_u32..12).prop_map(|n| f64::from(n) / 2.0), 0.0..6.0];
    proptest::collection::vec((0_u8..22, 0_usize..9, 0_usize..9, moment, 0.0..200.0), count)
}

/// Does one random edit. Edits that are refused are fine and must change nothing.
fn act(desk: &mut Desk, (what, track, key, t, value): Action) {
    let before = desk.scene.clone();
    let tracks = &desk.scene.tracks;
    let id = tracks.get(track % tracks.len().max(1)).map(|t| t.id);
    let keyframes = id.and_then(|id| tracks.iter().find(|t| t.id == id)).map(|t| t.keyframes.clone());
    let keyframe = keyframes.and_then(|k| k.get(key % k.len().max(1)).map(|k| k.id));
    let kind = id.and_then(|id| tracks.iter().find(|t| t.id == id)).map(Track::kind);
    let shape = |n: f64| match kind {
        Some(TrackKind::Orbit) => KeyframeValue::Orbit { radius: n, height: t, degrees_per_second: -n },
        _ => KeyframeValue::Number(n),
    };
    let set = |track_id, keyframe_id, t, n: f64| KeyframeEdit {
        track_id,
        keyframe_id,
        t,
        value: shape(n),
        interpolation: Interpolation::ALL.get(key).copied(),
        tangent_in: (key > 6).then_some(shape(-n)),
        tangent_out: None,
        ease: Ease::default(),
    };
    let (new_track, mut new_key) = (TrackId(desk.id()), KeyframeId(desk.id()));
    let update = |edit| move |e: &mut SceneEditor| e.track_update(id.unwrap(), edit);
    let result = match (what, id) {
        (0 | 1, _) | (_, None) => {
            let kinds = [TrackKind::Fov, TrackKind::Speed, TrackKind::Timelapse, TrackKind::Orbit];
            let kind = kinds[key % 4];
            let settings =
                if kind == TrackKind::Orbit { json!({"center": [t, value, 0.1]}) } else { json!({}) };
            let new = NewTrack { id: new_track, kind, settings, name: None, color: None };
            desk.run(|e| e.track_add(new))
        }
        (2, Some(id)) => desk.run(|e| e.track_remove(id)),
        (3, _) => desk.run(update(TrackEdit { order: Some(key), ..TrackEdit::default() })),
        (4, _) => desk.run(update(TrackEdit {
            name: Some(format!("{key}")),
            enabled: Some(value > 100.0),
            ..TrackEdit::default()
        })),
        (5, _) => desk.run(update(TrackEdit {
            settings: Some(json!({"start_angle": value})),
            color: Some(format!("#00000{key}").parse().unwrap()),
            ..TrackEdit::default()
        })),
        (6, _) => desk.run(|e| e.rename(&format!("scene {key}"))),
        (7, _) => desk.run(|e| {
            e.set_range(RangeEdit {
                start_tick: Some(key as u64),
                in_point: (key > 2).then_some((key > 4).then_some(t)),
                out_point: (key > 3).then_some((key > 5).then_some(value)),
            })
        }),
        (8, _) => desk.run(|e| e.set_export_settings(&json!({"fps": value + 1.0, "show_hud": key > 4}))),
        (20, _) => {
            let things = [Thing::Players, Thing::Blocks, Thing::One(ALWAYS)];
            let shown = [None, Some(false), Some(true)];
            desk.run(|e| e.set_visible(vec![(things[key % 3].clone(), shown[track % 3])]))
        }
        (21, _) if keyframe.is_some() => {
            let factor = if value > 100.0 { 2.0 } else { 0.5 };
            desk.run(|e| e.keyframes_stretch(&[keyframe.unwrap()], t, factor))
        }
        (9, _) if keyframe.is_some() => desk.run(|e| e.keyframe_remove(keyframe.unwrap())),
        (10..=12, Some(id)) => {
            let edits = vec![set(id, keyframe, t, value), set(id, None, t + 1.0, value + 1.0)];
            let next = || {
                new_key = KeyframeId(Uuid::from_u128(new_key.0.as_u128() + (1 << 64)));
                new_key
            };
            desk.run(|e| e.keyframes_set_bulk(edits, next).map(|_| ()))
        }
        (13..=15, Some(id)) => desk.run(|e| e.keyframe_set(set(id, keyframe, t, value), new_key).map(|_| ())),
        (_, Some(id)) => desk.run(|e| e.keyframe_set(set(id, None, t, value), new_key).map(|_| ())),
    };
    if let Err(error) = result {
        assert_eq!(error.code(), ErrorCode::InvalidArgument, "{error}");
        assert_eq!(content(&desk.scene), content(&before));
        assert_eq!(desk.scene.history, before.history);
    }
    check(&desk.scene);
}

/// A turn of the person (0) or an AI, and what they do in it. The first number below picks undo, redo, taking
/// back an AI turn, or an edit.
type Shift = (usize, Vec<(u8, Action)>);

fn shifts(count: std::ops::Range<usize>) -> impl Strategy<Value = Vec<Shift>> {
    let action = actions(1..2).prop_map(|list| list[0]);
    let list = proptest::collection::vec((0_u8..10, action), 1..7);
    proptest::collection::vec((0_usize..3, list), count)
}

/// Does one of them. Having nothing to undo is fine.
fn act_or_undo(desk: &mut Desk, (what, action): (u8, Action)) {
    let _ = match what {
        0..=2 => desk.run(|e| e.undo().map(|_| ())),
        3 | 4 => desk.run(|e| e.redo().map(|_| ())),
        5 => desk.run(|e| e.undo_ai_turn(None).map(|_| ())),
        _ => {
            act(desk, action);
            Ok(())
        }
    };
    check(&desk.scene);
}

/// What must be true of every scene.
fn check(scene: &Scene) {
    for track in &scene.tracks {
        let keys = &track.keyframes;
        assert!(keys.windows(2).all(|k| k[1].t - k[0].t >= SAME_MOMENT), "{keys:?}");
        if track.kind() == TrackKind::Timelapse {
            assert!(keys.len() <= 2);
            assert!(keys.windows(2).all(|k| number(&k[0].value) <= number(&k[1].value)), "{keys:?}");
        }
    }
    if let Some(end) = scene.out_point {
        assert!(scene.in_point.unwrap_or(0.0) < end);
    }
    let undone = scene.history.iter().position(|e| e.undone).unwrap_or(scene.history.len());
    assert!(scene.history[undone..].iter().all(|e| e.undone));
}

proptest! {
    #![proptest_config(cases(1500))]

    /// Undoing everything gives back every scene on the way, exactly, and redoing gives the end again. Also
    /// when the scene is saved and loaded at some point.
    #[test]
    fn undo_and_redo_are_exact(start in actions(0..8), list in actions(1..25), reload in 0_usize..25) {
        let mut desk = Desk::new();
        start.into_iter().for_each(|action| act(&mut desk, action));
        desk.scene.history.clear();
        let mut states = vec![content(&desk.scene)];
        for (i, action) in list.into_iter().enumerate() {
            act(&mut desk, action);
            if desk.scene.history.len() == states.len() {
                states.push(content(&desk.scene));
            }
            prop_assert_eq!(desk.scene.history.len() + 1, states.len());
            prop_assert_eq!(&content(&desk.scene), &states[states.len() - 1]);
            if i == reload {
                let loaded = saved_and_loaded(&desk.scene);
                prop_assert_eq!(&loaded, &desk.scene);
                desk.scene = loaded;
            }
        }
        for state in states.iter().rev().skip(1) {
            desk.undo();
            prop_assert_eq!(&content(&desk.scene), state);
        }
        for state in &states[1..] {
            desk.run(|e| e.redo().map(|_| ())).unwrap();
            prop_assert_eq!(&content(&desk.scene), state);
        }
    }

    /// With nothing after it, taking back an AI turn gives exactly the scene before the turn. Whatever comes
    /// after it, the scene stays sound, and undo brings back what was there.
    #[test]
    fn ai_turns_are_taken_back(
        start in actions(0..12),
        by_ai in actions(1..12),
        later in actions(0..12),
        undone in 0_usize..4,
    ) {
        let mut desk = Desk::new();
        start.into_iter().for_each(|action| act(&mut desk, action));
        let before = content(&desk.scene);
        let steps = desk.scene.history.len();
        let turn_id = desk.turn(&ai("a"));
        by_ai.into_iter().for_each(|action| act(&mut desk, action));
        prop_assume!(desk.scene.history.len() > steps);
        let mut direct = desk.clone();
        let answer = direct.cancel(None);
        prop_assert_eq!(content(&direct.scene), before.clone());
        prop_assert_eq!((answer.turn_id, answer.kept, answer.partial), (turn_id, vec![], false));

        desk.turn(&Actor::Human);
        let after_ai = desk.scene.history.len();
        later.into_iter().for_each(|action| act(&mut desk, action));
        for _ in 0..undone.min(desk.scene.history.len() - after_ai) {
            desk.undo();
        }
        let with_later = content(&desk.scene);
        let nothing_later = desk.scene.history.iter().rfind(|e| !e.undone).unwrap().turn_id == turn_id;
        let answer = desk.cancel(Some(turn_id));
        check(&desk.scene);
        if nothing_later {
            prop_assert_eq!(content(&desk.scene), before);
        }
        prop_assert_eq!(answer.changed, content(&desk.scene) != with_later);
        // A second time finds nothing more.
        let once = content(&desk.scene);
        let again = desk.cancel(Some(turn_id));
        prop_assert_eq!(content(&desk.scene), once, "{:?} {:?}", answer, again);
        if answer.changed {
            desk.undo();
            prop_assert_eq!(content(&desk.scene), with_later);
        }
    }

    /// Edits, undo, redo and taking back AI turns by a person and two AIs in any mix. Right after an AI turn,
    /// taking it back gives exactly the scene from before it, in one step. And whatever an AI does, every scene
    /// that undo or redo led to before its turn can still be reached.
    #[test]
    fn everything_an_ai_does_can_be_taken_back(list in shifts(1..7), reload in 0_usize..7) {
        let mut desk = Desk::new();
        desk.limit = 100_000;
        let first = content(&desk.scene);
        let mut ai_turns = Vec::new();
        let (mut last_ai_turn, mut before_ai) = (None, first.clone());
        for (i, (who, what)) in list.into_iter().enumerate() {
            let before = content(&desk.scene);
            let reachable = desk.reachable();
            let who = [Actor::Human, ai("a"), ai("b")][who].clone();
            let turn_id = desk.turn(&who);
            what.into_iter().for_each(|what| act_or_undo(&mut desk, what));
            if i == reload {
                desk.scene = saved_and_loaded(&desk.scene);
            }
            last_ai_turn = None;
            if who == Actor::Human {
                continue;
            }
            ai_turns.push(turn_id);
            (last_ai_turn, before_ai) = (Some(turn_id), before.clone());
            let after = content(&desk.scene);
            let now = desk.reachable();
            prop_assert!(reachable.iter().all(|scene| now.contains(scene)));

            for turn in [Some(turn_id), None] {
                let mut direct = desk.clone();
                direct.turn(&Actor::Human);
                match direct.run(|e| e.undo_ai_turn(turn)) {
                    Ok(answer) if turn.is_some() || after != before => {
                        prop_assert_eq!(content(&direct.scene), before.clone());
                        prop_assert_eq!(&answer.kept, &[]);
                        prop_assert_eq!((answer.turn_id, answer.partial), (turn_id, false));
                        prop_assert_eq!(answer.changed, after != before);
                        if answer.changed {
                            direct.undo();
                            prop_assert_eq!(content(&direct.scene), after.clone());
                        }
                    }
                    // Nothing it did is left.
                    _ => prop_assert_eq!(&after, &before),
                }
            }
        }

        // What the person changes after it stays, and nothing else does.
        if let Some(turn_id) = last_ai_turn {
            desk.turn(&Actor::Human);
            desk.run(|e| e.rename("mine")).unwrap();
            let mut direct = desk.clone();
            if direct.run(|e| e.undo_ai_turn(Some(turn_id))).is_ok() {
                prop_assert_eq!(content(&direct.scene), Scene { name: "mine".into(), ..before_ai.clone() });
            }
        }

        // Later on: any turn can be taken back, once, and that can be undone.
        for turn_id in ai_turns {
            let before = content(&desk.scene);
            let Ok(answer) = desk.run(|e| e.undo_ai_turn(Some(turn_id))) else { continue };
            check(&desk.scene);
            prop_assert_eq!(answer.changed, content(&desk.scene) != before);
            let mut again = desk.clone();
            let second = again.run(|e| e.undo_ai_turn(Some(turn_id)));
            prop_assert!(!second.is_ok_and(|answer| answer.changed));
            if answer.changed {
                again.undo();
                prop_assert_eq!(content(&again.scene), before);
            }
        }

        // The steps still fit together from one end to the other.
        let last = content(&desk.scene);
        let steps = desk.scene.history.iter().filter(|e| !e.undone).count();
        (0..steps).for_each(|_| desk.undo());
        prop_assert_eq!(content(&desk.scene), first);
        (0..steps).for_each(|_| desk.redo());
        prop_assert_eq!(content(&desk.scene), last);
    }

    /// With a history so short that steps fall out all the time: either the scene from before the AI turn comes
    /// back exactly, or the answer says that something was missing.
    #[test]
    fn a_short_history_is_honest(list in shifts(1..7), limit in 1_u32..8) {
        let mut desk = Desk::new();
        desk.limit = limit;
        for (who, what) in list {
            let before = content(&desk.scene);
            let who = [Actor::Human, ai("a"), ai("b")][who].clone();
            let turn_id = desk.turn(&who);
            what.into_iter().for_each(|what| act_or_undo(&mut desk, what));
            prop_assert!(desk.scene.history.len() <= limit as usize);
            if who == Actor::Human {
                continue;
            }
            let after = content(&desk.scene);
            let mut direct = desk.clone();
            match direct.run(|e| e.undo_ai_turn(Some(turn_id))) {
                Ok(answer) if answer.partial => {}
                Ok(_) => prop_assert_eq!(content(&direct.scene), before),
                Err(_) => prop_assert_eq!(after, before),
            }
        }
    }
}

/// The history says in words what a step did, so it has to tell adding, moving and changing apart.
#[test]
fn a_step_says_what_it_touched() {
    let mut desk = Desk::new();
    desk.turn(&Actor::Human);
    let track = desk.add(TrackKind::Fov);
    let key = desk.set(track, 1.0, 70.0);
    desk.put(track, Some(key), 1.0, 50.0);
    desk.put(track, Some(key), 2.0, 40.0);
    desk.run(|e| e.keyframe_remove(key)).unwrap();
    desk.run(|e| e.track_remove(track)).unwrap();
    let mut said = desk.scene.history.iter().map(|step| serde_json::to_value(touched(step)).unwrap());
    let keyframe =
        |how: &str| json!([{ "part": "keyframe", "track_id": track, "keyframe_id": key, "how": how }]);
    let has = |step: Value, how: &str| {
        let parts = step.as_array().unwrap().clone();
        assert!(
            parts.contains(&json!({ "part": "track", "track_id": track, "how": how, "name": "fov" })),
            "{parts:?}"
        );
    };
    has(said.next().unwrap(), "added");
    for how in ["added", "changed", "moved", "removed"] {
        assert_eq!(said.next().unwrap(), keyframe(how));
    }
    has(said.next().unwrap(), "removed");
}

#[test]
fn many_keyframes_go_in_one_step() {
    let mut desk = Desk::new();
    let track = desk.add(TrackKind::Fov);
    let keys: Vec<_> = (0..5).map(|i| desk.set(track, f64::from(i), 50.0)).collect();
    let steps = desk.scene.history.len();
    let gone = KeyframeId(desk.id());
    desk.run(|e| e.keyframes_remove(&[keys[1], gone, keys[3]])).unwrap();
    assert_eq!(desk.scene.tracks[0].keyframes.len(), 3);
    assert_eq!(desk.scene.history.len(), steps + 1);
    desk.run(|e| e.undo().map(drop)).unwrap();
    assert_eq!(desk.scene.tracks[0].keyframes.len(), 5);
    // Nothing of it is there any more.
    let error = desk.run(|e| e.keyframes_remove(&[gone])).unwrap_err();
    assert_eq!(error.code(), ErrorCode::NotFound);
}

#[test]
fn a_track_comes_with_its_keyframes_in_one_step() {
    let mut desk = Desk::new();
    let track_id = TrackId(desk.id());
    let new = NewTrack { id: track_id, kind: TrackKind::Fov, settings: Value::Null, name: None, color: None };
    let key = |t: f64| KeyframeEdit {
        track_id,
        keyframe_id: None,
        t,
        value: KeyframeValue::Number(60.0),
        interpolation: None,
        tangent_in: None,
        tangent_out: None,
        ease: Ease::default(),
    };
    let mut ids = (1..).map(|i| KeyframeId(Uuid::from_u128(i)));
    let put = vec![TrackPut { new: Some(new), keyframes: vec![key(2.0), key(1.0)], stays: Stays::default() }];
    let made = desk.run(|e| e.tracks_put(put, || ids.next().unwrap())).unwrap();
    assert_eq!(made[0].len(), 2);
    assert_eq!(desk.scene.tracks[0].keyframes.len(), 2);
    assert_eq!(desk.scene.history.len(), 1);
    desk.run(|e| e.undo().map(drop)).unwrap();
    assert!(desk.scene.tracks.is_empty());
}

#[test]
fn an_ai_turn_can_be_taken_back_as_long_as_that_changes_something() {
    let mut desk = Desk::new();
    let track = desk.add(TrackKind::Fov);
    let mine = desk.set(track, 0.0, 50.0);
    assert_eq!(ai_turn(&desk.scene), None);
    assert!(made_by_ai(&desk.scene).is_empty());
    let turn = desk.turn(&ai("one"));
    let theirs = desk.set(track, 1.0, 60.0);
    desk.put(track, Some(mine), 0.0, 55.0);
    assert_eq!(ai_turn(&desk.scene), Some(turn));
    assert_eq!(made_by_ai(&desk.scene), [mine, theirs]);
    // However much a person does afterwards, it is not forgotten.
    desk.turn(&Actor::Human);
    desk.put(track, Some(mine), 0.0, 70.0);
    for i in 0..120 {
        desk.rename(track, &format!("name {i}"));
    }
    assert_eq!(ai_turn(&desk.scene), Some(turn));
    assert_eq!(made_by_ai(&desk.scene), [theirs]);
    desk.run(|e| e.undo_ai_turn(Some(turn)).map(drop)).unwrap();
    assert_eq!(ai_turn(&desk.scene), None);
    assert!(made_by_ai(&desk.scene).is_empty());
    // Until that is undone.
    desk.run(|e| e.undo().map(drop)).unwrap();
    assert_eq!(ai_turn(&desk.scene), Some(turn));
    assert_eq!(made_by_ai(&desk.scene), [theirs]);
}

/// Words of the tools say nothing to somebody at the editor.
#[test]
fn people_hear_no_names_of_tools() {
    let mut desk = Desk::new();
    let lapse = desk.add(TrackKind::Timelapse);
    let speed = desk.add(TrackKind::Speed);
    desk.set(lapse, 0.0, 100.0);
    let key = |track_id, t: f64, value: f64| KeyframeEdit {
        track_id,
        keyframe_id: None,
        t,
        value: KeyframeValue::Number(value),
        interpolation: None,
        tangent_in: None,
        tangent_out: None,
        ease: Ease::default(),
    };
    let id = KeyframeId(desk.id());
    let mut errors = vec![
        desk.run(|e| e.keyframe_set(key(lapse, 1.0, 50.0), id).map(drop)).unwrap_err(),
        desk.run(|e| e.keyframe_set(key(lapse, 1.0, -1.0), id).map(drop)).unwrap_err(),
        desk.run(|e| e.keyframe_set(key(speed, 1.0, -1.0), id).map(drop)).unwrap_err(),
        desk.run(|e| e.undo_ai_turn(None).map(drop)).unwrap_err(),
        desk.run(|e| {
            e.set_range(RangeEdit {
                in_point: Some(Some(5.0)),
                out_point: Some(Some(1.0)),
                ..RangeEdit::default()
            })
        })
        .unwrap_err(),
    ];
    desk.set(lapse, 1.0, 200.0);
    errors.push(desk.run(|e| e.keyframe_set(key(lapse, 2.0, 300.0), id).map(drop)).unwrap_err());
    for error in errors {
        for lang in [Language::Ko, Language::En] {
            let ErrorBody { message, hint, .. } = error.plain_body(lang);
            let text = format!("{message} {hint}");
            assert!(!text.contains('_'), "{text}");
            for word in
                ["bulk", " undo", "undo를", "timelapse를", "timelapse 트랙", "timelapse가", "speed는", "틱"]
            {
                assert!(!text.contains(word), "{word} in: {text}");
            }
        }
    }
}

/// The editor asks this after every change: `cargo test --release -p teseract-timeline --test undo -- --ignored --nocapture`
#[test]
#[ignore = "measures"]
fn a_full_history_is_looked_through_quickly() {
    let mut desk = Desk::new();
    let track_id = desk.add(TrackKind::Fov);
    desk.turn(&ai("one"));
    for round in 0..500 {
        let key = |i: u32| KeyframeEdit {
            track_id,
            keyframe_id: None,
            t: f64::from(i),
            value: KeyframeValue::Number(f64::from(round + i)),
            interpolation: None,
            tangent_in: None,
            tangent_out: None,
            ease: Ease::default(),
        };
        let mut next = u128::from(round) * 1000;
        let id = || {
            next += 1;
            KeyframeId(Uuid::from_u128(next))
        };
        desk.run(|e| e.keyframes_set_bulk((0..40).map(key).collect(), id)).unwrap();
    }
    let since = std::time::Instant::now();
    let found = (ai_turn(&desk.scene).is_some(), made_by_ai(&desk.scene).len());
    println!("500 steps of 40 keyframes: {:?}, {found:?}", since.elapsed());
}

/// A person puts one more keyframe between those of an AI. Their curves are written down for it, but nobody chose
/// that, so they are still the AI's and go with its turn.
#[test]
fn neighbours_that_only_keep_their_curve_stay_with_the_ai() {
    let mut desk = Desk::new();
    let track = desk.add(TrackKind::Fov);
    let first = desk.set(track, 0.0, 50.0);
    let turn = desk.turn(&ai("one"));
    let theirs = [desk.set(track, 2.0, 80.0), desk.set(track, 4.0, 40.0), desk.set(track, 6.0, 90.0)];
    desk.put(track, Some(first), 0.0, 55.0);
    desk.turn(&Actor::Human);
    let new = KeyframeId(desk.id());
    desk.run(|e| e.keyframe_add(track, 3.0, new)).unwrap();
    let bent = |desk: &Desk| {
        desk.scene.tracks[0].keyframes.iter().filter(|k| k.interpolation == Interpolation::Hermite).count()
    };
    assert!(bent(&desk) >= 3, "{:?}", desk.scene.tracks[0].keyframes);
    assert_eq!(made_by_ai(&desk.scene), [first, theirs[0], theirs[1], theirs[2]]);
    assert_eq!(ai_turn(&desk.scene), Some(turn));

    // Also after undo and redo of it.
    let mut again = desk.clone();
    again.run(|e| e.undo().map(drop)).unwrap();
    again.run(|e| e.redo().map(drop)).unwrap();
    for mut desk in [desk.clone(), again] {
        let done = desk.run(|e| e.undo_ai_turn(Some(turn))).unwrap();
        assert!(done.changed && done.kept.is_empty(), "{:?}", done.kept);
        let left: Vec<_> = desk.scene.tracks[0].keyframes.iter().map(|k| (k.id, k.value)).collect();
        assert_eq!(left[0], (first, KeyframeValue::Number(50.0)));
        assert_eq!((left.len(), left[1].0), (2, new));
    }

    // What the person really changes stays, as always.
    desk.put(track, Some(theirs[1]), 4.0, 45.0);
    assert_eq!(made_by_ai(&desk.scene), [first, theirs[0], theirs[2]]);
    let done = desk.run(|e| e.undo_ai_turn(Some(turn))).unwrap();
    assert_eq!(done.kept, [ScenePart::Keyframe { track_id: track, keyframe_id: theirs[1] }]);
    assert_eq!(desk.scene.tracks[0].keyframes.len(), 3);
}

/// The same when a person puts a view with a lean between them.
#[test]
fn neighbours_of_what_a_person_puts_on_many_tracks_stay_with_the_ai() {
    let mut desk = Desk::new();
    let turn = desk.turn(&ai("one"));
    let track = desk.add(TrackKind::Roll);
    let theirs: Vec<_> =
        [(0.0, 5.0), (2.0, 8.0), (4.0, 0.0), (6.0, 9.0)].map(|(t, value)| desk.set(track, t, value)).into();
    desk.turn(&Actor::Human);
    let edit = KeyframeEdit {
        track_id: track,
        keyframe_id: None,
        t: 3.0,
        value: KeyframeValue::Number(30.0),
        interpolation: None,
        tangent_in: None,
        tangent_out: None,
        ease: Ease::default(),
    };
    let stays = Stays { until: Some(2.0), holds: true, from: Some(4.0) };
    let mut ids = (100..).map(|i| KeyframeId(Uuid::from_u128(i)));
    let put = vec![TrackPut { new: None, keyframes: vec![edit], stays }];
    desk.run(|e| e.tracks_put(put, || ids.next().unwrap())).unwrap();
    assert_eq!(made_by_ai(&desk.scene), theirs);
    let done = desk.run(|e| e.undo_ai_turn(Some(turn))).unwrap();
    assert!(done.changed);
    let left = &desk.scene.tracks[0].keyframes;
    assert!(left.iter().all(|k| !theirs.contains(&k.id)), "{left:?}");
    assert!(left.iter().any(|k| k.value == KeyframeValue::Number(30.0)));
}

/// An orbit of an AI that a person lets begin earlier. Only what the AI did goes.
#[test]
fn an_orbit_of_an_ai_that_begins_earlier_goes_with_its_turn() {
    let mut desk = Desk::new();
    let turn = desk.turn(&ai("one"));
    let track = desk.add(TrackKind::Orbit);
    for t in [3.0, 6.0] {
        let edit = KeyframeEdit {
            track_id: track,
            keyframe_id: None,
            t,
            value: KeyframeValue::Orbit { radius: 5.0, height: 2.0, degrees_per_second: 30.0 },
            interpolation: None,
            tangent_in: None,
            tangent_out: None,
            ease: Ease::default(),
        };
        let new = KeyframeId(desk.id());
        desk.run(|e| e.keyframe_set(edit, new)).unwrap();
    }
    desk.turn(&Actor::Human);
    let new = KeyframeId(desk.id());
    desk.run(|e| e.keyframe_add(track, 1.0, new)).unwrap();
    let done = desk.run(|e| e.undo_ai_turn(Some(turn))).unwrap();
    // The track stays for the keyframe of the person, and only for that.
    assert_eq!(done.kept, [ScenePart::Track { track_id: track }]);
    let left: Vec<_> = desk.scene.tracks[0].keyframes.iter().map(|k| k.id).collect();
    assert_eq!(left, [new]);
}

/// Everything is hidden thing by thing, so taking back an AI leaves what the person chose after it.
#[test]
fn what_is_hidden_is_taken_back_thing_by_thing() {
    let entity = |name: &str| Thing::Entity(format!("minecraft:{name}"));
    let mut desk = Desk::new();
    desk.run(|e| e.set_visible(vec![(Thing::Particles, Some(false))])).unwrap();
    let turn_id = desk.turn(&ai("a"));
    let all = vec![
        (entity("zombie"), Some(false)),
        (entity("pig"), Some(false)),
        (Thing::Players, Some(false)),
        (Thing::Particles, None),
    ];
    desk.run(|e| e.set_visible(all)).unwrap();
    assert_eq!(desk.scene.history.last().unwrap().action, "scene_set_visible");
    assert!(!desk.scene.visible.contains_key(&Thing::Particles));
    desk.turn(&Actor::Human);
    desk.run(|e| e.set_visible(vec![(entity("cow"), Some(false)), (entity("pig"), Some(true))])).unwrap();
    let answer = desk.cancel(Some(turn_id));
    assert_eq!(answer.kept, [ScenePart::Visible { thing: entity("pig") }]);
    let left = [(entity("cow"), false), (entity("pig"), true), (Thing::Particles, false)];
    assert_eq!(desk.scene.visible, left.into());
    desk.undo();
    desk.undo();
    assert_eq!(desk.scene.visible.len(), 3);
    desk.undo();
    assert_eq!(desk.scene.visible, [(Thing::Particles, false)].into());
    desk.redo();
    assert_eq!(desk.scene.visible.len(), 3);
    assert_eq!(saved_and_loaded(&desk.scene), desk.scene);
    // Nothing new is no step.
    let steps = desk.scene.history.len();
    desk.run(|e| e.set_visible(vec![(Thing::Players, Some(false)), (Thing::Blocks, None)])).unwrap();
    assert_eq!(desk.scene.history.len(), steps);
}
