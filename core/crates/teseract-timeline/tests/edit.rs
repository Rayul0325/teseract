//! Each tool that changes a scene: what it does and what it refuses.
#![allow(clippy::unwrap_used, clippy::panic)]

mod common;

use common::*;
use serde_json::{Value, json};
use teseract_core::*;
use teseract_timeline::*;

/// Runs one edit as the person.
fn edit<T>(scene: &mut Scene, run: impl FnOnce(&mut SceneEditor) -> T) -> T {
    let mut activity = Activity::new(at(0));
    let (stamp, _) =
        begin_edit(&mut scene.turn, &mut activity, &Actor::Human, TurnId::random(), IDLE, at(1)).unwrap();
    run(&mut SceneEditor::new(scene, stamp, 500))
}

/// Runs an edit that must be refused, and checks that nothing changed. Answers the texts.
#[track_caller]
fn refused<T: std::fmt::Debug>(
    scene: &mut Scene,
    code: ErrorCode,
    run: impl FnOnce(&mut SceneEditor) -> Result<T, Error>,
) -> String {
    edit(scene, |_| ());
    let before = scene.clone();
    let error = edit(scene, run).unwrap_err();
    assert_eq!(error.code(), code, "{error}");
    assert_eq!(*scene, before);
    let body = error.body(Language::En);
    let korean = error.body(Language::Ko);
    assert!(!korean.message.is_empty() && !korean.hint.is_empty());
    format!("{} {}", body.message, body.hint)
}

fn add(scene: &mut Scene, kind: TrackKind, settings: Value) -> TrackId {
    let id = TrackId::random();
    edit(scene, |e| e.track_add(NewTrack { id, kind, settings, name: None, color: None })).unwrap();
    id
}

fn number_at(track_id: TrackId, t: f64, value: f64) -> KeyframeEdit {
    KeyframeEdit {
        track_id,
        keyframe_id: None,
        t,
        value: KeyframeValue::Number(value),
        interpolation: None,
        tangent_in: None,
        tangent_out: None,
        ease: Ease::default(),
    }
}

fn set(scene: &mut Scene, edit_: KeyframeEdit) -> KeyframeId {
    edit(scene, |e| e.keyframe_set(edit_, KeyframeId::random())).unwrap()
}

/// `(t, value)` of the first track.
fn list(scene: &Scene) -> Vec<(f64, f64)> {
    scene.tracks[0].keyframes.iter().map(|k| (k.t, number(&k.value))).collect()
}

#[test]
fn names_and_range() {
    let mut s = scene(vec![]);
    edit(&mut s, |e| e.rename("  Jump ")).unwrap();
    assert_eq!(s.name, "Jump");
    refused(&mut s, ErrorCode::InvalidArgument, |e| e.rename(" "));

    let range = |start_tick, in_point, out_point| RangeEdit { start_tick, in_point, out_point };
    edit(&mut s, |e| e.set_range(range(Some(40), Some(Some(1.0)), Some(Some(3.0))))).unwrap();
    assert_eq!((s.start_tick, s.in_point, s.out_point), (40, Some(1.0), Some(3.0)));
    edit(&mut s, |e| e.set_range(range(None, None, Some(None)))).unwrap();
    assert_eq!((s.start_tick, s.in_point, s.out_point), (40, Some(1.0), None));
    for bad in [
        range(None, None, Some(Some(1.0))),
        range(None, None, Some(Some(0.5))),
        range(None, Some(None), Some(Some(0.0))),
        range(None, Some(Some(-1.0)), None),
        range(Some(1), Some(Some(f64::NAN)), None),
        range(None, None, Some(Some(1e300))),
    ] {
        refused(&mut s, ErrorCode::InvalidArgument, |e| e.set_range(bad));
    }
}

#[test]
fn export_settings() {
    let mut s = scene(vec![]);
    let patch =
        json!({"width": 1280, "fps": 30, "bitrate_mbps": 12.5, "format": "png_sequence", "audio": false});
    edit(&mut s, |e| e.set_export_settings(&patch)).unwrap();
    let want = ExportSettings {
        width: 1280,
        fps: 30.0,
        bitrate_mbps: Some(12.5),
        format: ExportFormat::PngSequence,
        audio: false,
        ..ExportSettings::default()
    };
    assert_eq!(s.export_settings, want);
    edit(&mut s, |e| e.set_export_settings(&json!({"bitrate_mbps": null}))).unwrap();
    assert_eq!(s.export_settings.bitrate_mbps, None);
    for (bad, word) in [
        (json!({"widht": 100}), "called widht"),
        (json!({"width": 101}), "even number"),
        (json!({"height": "big"}), "even number"),
        (json!({"fps": 0}), "above 0"),
        (json!({"format": "gif"}), "mp4_h264"),
        (json!({"audio": 1}), "true (on)"),
        (json!([1]), "width"),
    ] {
        let text = refused(&mut s, ErrorCode::InvalidArgument, |e| e.set_export_settings(&bad));
        assert!(text.contains(word), "{text}");
    }
    // Every field can be changed.
    let all = serde_json::to_value(ExportSettings::default()).unwrap();
    assert_eq!(patch_export_settings(&want, &all), Ok(ExportSettings::default()));
}

#[test]
fn tracks() {
    let mut s = scene(vec![]);
    let fov = add(&mut s, TrackKind::Fov, Value::Null);
    let shake = add(&mut s, TrackKind::CameraShake, json!({"seed": 3}));
    // New ones go on top, where they win.
    assert_eq!(s.tracks.iter().map(|t| t.id).collect::<Vec<_>>(), [shake, fov]);
    assert_eq!((s.tracks[1].name.as_str(), s.tracks[1].enabled), ("fov", true));

    let change = TrackEdit {
        name: Some("Zoom".into()),
        color: Some("#ff0000".parse().unwrap()),
        order: Some(0),
        enabled: Some(false),
        settings: None,
    };
    edit(&mut s, |e| e.track_update(fov, change)).unwrap();
    let track = &s.tracks[0];
    assert_eq!((track.id, track.name.as_str(), track.enabled), (fov, "Zoom", false));
    assert_eq!(track.color.as_str(), "#ff0000");
    edit(&mut s, |e| e.track_update(fov, TrackEdit { order: Some(99), ..TrackEdit::default() })).unwrap();
    assert_eq!(s.tracks[1].id, fov);

    edit(&mut s, |e| e.track_remove(shake)).unwrap();
    assert_eq!(s.tracks.len(), 1);
    refused(&mut s, ErrorCode::NotFound, |e| e.track_remove(shake));
    refused(&mut s, ErrorCode::NotFound, |e| e.track_update(shake, TrackEdit::default()));
    let nameless = TrackEdit { name: Some(String::new()), ..TrackEdit::default() };
    refused(&mut s, ErrorCode::InvalidArgument, |e| e.track_update(fov, nameless));
    let new = NewTrack {
        id: TrackId::random(),
        kind: TrackKind::TrackEntity,
        settings: Value::Null,
        name: None,
        color: None,
    };
    let text = refused(&mut s, ErrorCode::InvalidArgument, |e| e.track_add(new));
    assert!(text.contains("target_uuid"), "{text}");
}

#[test]
fn track_settings_are_changed_one_by_one() {
    let mut s = scene(vec![]);
    let id = add(&mut s, TrackKind::Orbit, json!({"center": [1, 2, 3], "start_angle": 90}));
    let update = |settings| TrackEdit { settings: Some(settings), ..TrackEdit::default() };
    edit(&mut s, |e| e.track_update(id, update(json!({"center": [4, 5, 6]})))).unwrap();
    assert_eq!(s.tracks[0].settings.to_json(), json!({"center": [4.0, 5.0, 6.0], "start_angle": 90.0}));
    // An entity takes the place of the center, and the other way round.
    edit(&mut s, |e| e.track_update(id, update(json!({"target_uuid": ALWAYS})))).unwrap();
    assert_eq!(s.tracks[0].settings.to_json(), json!({"target_uuid": ALWAYS, "start_angle": 90.0}));
    edit(&mut s, |e| e.track_update(id, update(json!({"center": [0, 0, 0], "start_angle": null})))).unwrap();
    assert_eq!(s.tracks[0].settings.to_json(), json!({"center": [0.0, 0.0, 0.0], "start_angle": 0.0}));
    for bad in [
        json!({"center": [0, 0, 0], "target_uuid": ALWAYS}),
        json!({"center": null}),
        json!({"seed": 1}),
        json!({"start_angle": 1e300}),
        json!(5),
    ] {
        refused(&mut s, ErrorCode::InvalidArgument, |e| e.track_update(id, update(bad)));
    }
}

#[test]
fn one_keyframe_per_moment() {
    let mut s = scene(vec![]);
    let fov = add(&mut s, TrackKind::Fov, Value::Null);
    let late = set(&mut s, number_at(fov, 2.0, 50.0));
    set(&mut s, number_at(fov, 0.3, 60.0));
    assert_eq!(list(&s), [(0.3, 60.0), (2.0, 50.0)]);
    // The same moment, also when it was added up.
    let id = s.tracks[0].keyframes[0].id;
    assert_eq!(set(&mut s, KeyframeEdit { t: 0.1 + 0.2, ..number_at(fov, 0.0, 65.0) }), id);
    assert_eq!(list(&s), [(0.1 + 0.2, 65.0), (2.0, 50.0)]);
    // Moving onto another one replaces it.
    let moved = KeyframeEdit { keyframe_id: Some(late), ..number_at(fov, 0.3, 40.0) };
    assert_eq!(set(&mut s, moved), late);
    assert_eq!(list(&s), [(0.3, 40.0)]);

    edit(&mut s, |e| e.keyframe_remove(late)).unwrap();
    assert_eq!(list(&s), []);
    refused(&mut s, ErrorCode::NotFound, |e| e.keyframe_remove(late));
}

#[test]
fn what_is_left_out_of_a_keyframe() {
    let mut s = scene(vec![]);
    let fov = add(&mut s, TrackKind::Fov, Value::Null);
    let full = KeyframeEdit {
        interpolation: Some(Interpolation::Hermite),
        tangent_out: Some(KeyframeValue::Number(-3.0)),
        ..number_at(fov, 1.0, 50.0)
    };
    let id = set(&mut s, full);
    // Moving by id keeps the curve.
    set(&mut s, KeyframeEdit { keyframe_id: Some(id), ..number_at(fov, 2.0, 55.0) });
    let k = &s.tracks[0].keyframes[0];
    assert_eq!((k.id, k.t, k.interpolation), (id, 2.0, Interpolation::Hermite));
    assert_eq!(k.tangent_out, Some(KeyframeValue::Number(-3.0)));
    // Writing over it by time starts afresh, under the same id.
    assert_eq!(set(&mut s, number_at(fov, 2.0, 60.0)), id);
    let k = &s.tracks[0].keyframes[0];
    assert_eq!((k.interpolation, k.tangent_out), (Interpolation::Smooth, None));
}

#[test]
fn many_keyframes_move_together() {
    let mut s = scene(vec![]);
    let fov = add(&mut s, TrackKind::Fov, Value::Null);
    let roll = add(&mut s, TrackKind::Roll, Value::Null);
    let steps = s.history.len();
    let bulk = |s: &mut Scene, edits| edit(s, |e| e.keyframes_set_bulk(edits, KeyframeId::random));
    let ids =
        bulk(&mut s, vec![number_at(fov, 1.0, 10.0), number_at(fov, 2.0, 20.0), number_at(roll, 1.0, 5.0)])
            .unwrap();
    assert_eq!(s.history.len(), steps + 1);
    let track = |s: &Scene, id| {
        let track = s.tracks.iter().find(|t| t.id == id).unwrap();
        track.keyframes.iter().map(|k| (k.id, k.t, number(&k.value))).collect::<Vec<_>>()
    };
    assert_eq!(track(&s, fov), [(ids[0], 1.0, 10.0), (ids[1], 2.0, 20.0)]);
    assert_eq!(track(&s, roll), [(ids[2], 1.0, 5.0)]);

    // All one second later: the first one lands where the second one was.
    let to = |id, t, v| KeyframeEdit { keyframe_id: Some(id), ..number_at(fov, t, v) };
    bulk(&mut s, vec![to(ids[0], 2.0, 10.0), to(ids[1], 3.0, 20.0)]).unwrap();
    assert_eq!(track(&s, fov), [(ids[0], 2.0, 10.0), (ids[1], 3.0, 20.0)]);
    // Swapping places.
    bulk(&mut s, vec![to(ids[0], 3.0, 10.0), to(ids[1], 2.0, 20.0)]).unwrap();
    assert_eq!(track(&s, fov), [(ids[1], 2.0, 20.0), (ids[0], 3.0, 10.0)]);
    // Twice the same moment: the later one stays.
    bulk(&mut s, vec![number_at(fov, 9.0, 1.0), number_at(fov, 9.0, 2.0)]).unwrap();
    assert_eq!(track(&s, fov)[2..].iter().map(|k| (k.1, k.2)).collect::<Vec<_>>(), [(9.0, 2.0)]);

    // Somebody drags one and has not let go: it is where they hold it, and the scene is as it was.
    let before = s.clone();
    let dragged = with_keyframes(&s, vec![to(ids[0], 4.0, 11.0)], KeyframeId::random).unwrap();
    assert_eq!(
        track(&dragged, fov)[1..].iter().map(|k| (k.1, k.2)).collect::<Vec<_>>(),
        [(4.0, 11.0), (9.0, 2.0)]
    );
    assert_eq!((dragged.history.len(), &s), (before.history.len(), &before));

    // One bad one spoils all.
    let twice = vec![to(ids[0], 5.0, 1.0), to(ids[0], 6.0, 1.0)];
    refused(&mut s, ErrorCode::InvalidArgument, |e| e.keyframes_set_bulk(twice, KeyframeId::random));
    let other_track = vec![number_at(fov, 5.0, 1.0), to(ids[2], 6.0, 1.0)];
    refused(&mut s, ErrorCode::NotFound, |e| e.keyframes_set_bulk(other_track, KeyframeId::random));
    let steps = s.history.len();
    assert_eq!(bulk(&mut s, vec![]).unwrap(), []);
    assert_eq!(s.history.len(), steps);
}

#[test]
fn a_timelapse_is_built_step_by_step() {
    let mut s = scene(vec![]);
    let lapse = add(&mut s, TrackKind::Timelapse, Value::Null);
    let first = set(&mut s, number_at(lapse, 1.0, 100.0));
    assert_eq!(look(&s, 1.0).world_tick, 20.0);
    let text = refused(&mut s, ErrorCode::InvalidArgument, |e| {
        e.keyframe_set(number_at(lapse, 3.0, 50.0), KeyframeId::random())
    });
    assert!(text.contains("backwards"), "{text}");
    let second = set(&mut s, number_at(lapse, 3.0, 100.0));
    assert_eq!(look(&s, 2.0).world_tick, 100.0);
    let text = refused(&mut s, ErrorCode::InvalidArgument, |e| {
        e.keyframe_set(number_at(lapse, 5.0, 200.0), KeyframeId::random())
    });
    assert!(text.contains("more than two") && text.contains("keyframe_id"), "{text}");

    // Both at once may pass through states that are not allowed on their own.
    let to = |id, t, v| KeyframeEdit { keyframe_id: Some(id), ..number_at(lapse, t, v) };
    refused(&mut s, ErrorCode::InvalidArgument, |e| {
        e.keyframe_set(to(first, 1.0, 300.0), KeyframeId::random())
    });
    let both = vec![to(first, 1.0, 300.0), to(second, 3.0, 400.0)];
    edit(&mut s, |e| e.keyframes_set_bulk(both, KeyframeId::random)).unwrap();
    assert_eq!(list(&s), [(1.0, 300.0), (3.0, 400.0)]);
    // Moving the first behind the second would turn it around.
    refused(&mut s, ErrorCode::InvalidArgument, |e| {
        e.keyframe_set(to(first, 4.0, 300.0), KeyframeId::random())
    });
    refused(&mut s, ErrorCode::InvalidArgument, |e| {
        e.keyframe_set(to(first, 1.0, -1.0), KeyframeId::random())
    });
    edit(&mut s, |e| e.keyframe_remove(first)).unwrap();
    assert_eq!(list(&s), [(3.0, 400.0)]);
}

#[test]
fn values_that_do_not_fit() {
    let mut s = scene(vec![]);
    let speed = add(&mut s, TrackKind::Speed, Value::Null);
    let camera = add(&mut s, TrackKind::Camera, Value::Null);
    let mut bad = |edit_: KeyframeEdit, word: &str| {
        let text =
            refused(&mut s, ErrorCode::InvalidArgument, |e| e.keyframe_set(edit_, KeyframeId::random()));
        assert!(text.contains(word), "{text}");
    };
    bad(number_at(speed, 1.0, -0.5), "below 0");
    bad(number_at(speed, 1.0, f64::NAN), "too large");
    bad(number_at(speed, 1.0, 1e12), "too large");
    bad(number_at(speed, -1.0, 1.0), "0 or later");
    bad(number_at(speed, f64::INFINITY, 1.0), "0 or later");
    bad(number_at(camera, 1.0, 1.0), "\"yaw\"");
    let slope = Some(at_offset([0.0; 3]));
    bad(KeyframeEdit { tangent_in: slope, ..number_at(speed, 1.0, 1.0) }, "tangent_in");
    // A slope of speed may be negative.
    let slope = Some(KeyframeValue::Number(-2.0));
    set(&mut s, KeyframeEdit { tangent_out: slope, ..number_at(speed, 1.0, 1.0) });
    let nowhere = number_at(TrackId::random(), 1.0, 1.0);
    refused(&mut s, ErrorCode::NotFound, |e| e.keyframe_set(nowhere, KeyframeId::random()));
}

#[test]
fn a_keyframe_reads_from_the_arguments_of_the_tool() {
    let track_id = TrackId::random();
    let args = json!({"track_id": track_id, "t": 1, "value": 2, "interpolation": "hold"});
    let edit: KeyframeEdit = serde_json::from_value(args).unwrap();
    let want = KeyframeEdit { interpolation: Some(Interpolation::Hold), ..number_at(track_id, 1.0, 2.0) };
    assert_eq!(edit, want);
}

/// What the final review found: the value of the track itself, not what the finished camera makes of it.
#[test]
fn one_more_keyframe_has_the_value_of_its_track() {
    let key = |t: f64, value: KeyframeValue, interpolation| Keyframe {
        id: KeyframeId::random(),
        t,
        value,
        interpolation,
        tangent_in: None,
        tangent_out: None,
        ease: Ease::default(),
    };
    let number = |a: f64, b: f64, way| {
        vec![key(0.0, KeyframeValue::Number(a), way), key(10.0, KeyframeValue::Number(b), way)]
    };
    let shake =
        |t| key(t, KeyframeValue::CameraShake { intensity: 5.0, frequency: 2.0 }, Interpolation::Linear);
    let mut scene = scene(vec![
        track(TrackSettings::TimeOfDay, number(12_000.0, 48_000.0, Interpolation::Linear)),
        track(TrackSettings::Roll, number(0.0, 20.0, Interpolation::Linear)),
        track(TrackSettings::CameraShake { seed: 7 }, vec![shake(0.0), shake(10.0)]),
        track(TrackSettings::Speed, number(1.0, 0.5, Interpolation::Linear)),
        track(TrackSettings::Timelapse, number(0.0, 900.0, Interpolation::Linear)),
        track(TrackSettings::Fov, vec![]),
    ]);
    let ids: Vec<TrackId> = scene.tracks.iter().map(|t| t.id).collect();
    for (track, value) in [(0, 30_000.0), (1, 10.0), (3, 0.75)] {
        let new = KeyframeId::random();
        let mut editor = by_hand(&mut scene);
        assert_eq!(editor.keyframe_add(ids[track], 5.0, new).unwrap(), new);
        // The one that is there already.
        assert_eq!(editor.keyframe_add(ids[track], 5.0, KeyframeId::random()).unwrap(), new);
        let made = &scene.tracks[track].keyframes[1];
        assert_eq!((made.value, made.interpolation), (KeyframeValue::Number(value), Interpolation::Linear));
    }
    let mut editor = by_hand(&mut scene);
    let mut code =
        |track: usize| editor.keyframe_add(ids[track], 5.0, KeyframeId::random()).unwrap_err().code();
    assert_eq!(code(4), ErrorCode::InvalidArgument, "a timelapse has two");
    assert_eq!(code(5), ErrorCode::InvalidArgument, "nothing to stay as it was");
}

/// Two keyframes of an orbit from second 3 to 6 at 30 degrees a second, and one more at second 1.
#[test]
fn an_orbit_that_begins_earlier_is_where_it_was() {
    let circle = |t| Keyframe {
        id: KeyframeId::random(),
        t,
        value: KeyframeValue::Orbit { radius: 5.0, height: 2.0, degrees_per_second: 30.0 },
        interpolation: Interpolation::Smooth,
        tangent_in: None,
        tangent_out: None,
        ease: Ease::default(),
    };
    let settings = TrackSettings::Orbit { around: OrbitCenter::Point([0.0, 64.0, 0.0]), start_angle: 10.0 };
    let mut scene = scene(vec![track(settings, vec![circle(3.0), circle(6.0)])]);
    let id = scene.tracks[0].id;
    let see = |scene: &Scene| [3.0, 4.0, 5.5, 6.0].map(|t| look(scene, t));
    let before = see(&scene);
    for t in [1.0, 0.25, 8.0] {
        by_hand(&mut scene).keyframe_add(id, t, KeyframeId::random()).unwrap();
        for (now, before) in see(&scene).iter().zip(&before) {
            close3(now.pos, before.pos);
            close(now.yaw, before.yaw);
        }
    }
    let TrackSettings::Orbit { start_angle, .. } = scene.tracks[0].settings else { panic!() };
    close(start_angle, 10.0 - 2.75 * 30.0);
    // One step for each, with the angle in it.
    by_hand(&mut scene).undo().unwrap();
    by_hand(&mut scene).undo().unwrap();
    by_hand(&mut scene).undo().unwrap();
    assert_eq!((&scene.tracks[0].settings, scene.tracks[0].keyframes.len()), (&settings, 2));

    // One keyframe alone moves nothing yet, so there is nothing to make up for.
    let mut scene = self::scene(vec![track(settings, vec![circle(3.0)])]);
    let id = scene.tracks[0].id;
    by_hand(&mut scene).keyframe_add(id, 1.0, KeyframeId::random()).unwrap();
    assert_eq!(scene.tracks[0].settings, settings);
}

#[test]
fn things_are_shown_and_hidden() {
    let mut s = scene(vec![]);
    let set = |s: &mut Scene, visible: Value| {
        let visible = read_visible(&visible)?;
        edit(s, |e| e.set_visible(visible))
    };
    set(&mut s, json!({"players": false, ALWAYS.to_string(): true})).unwrap();
    set(&mut s, json!({"block:minecraft:kelp": false, "players": null})).unwrap();
    let want = [(Thing::Block("minecraft:kelp".into()), false), (Thing::One(ALWAYS), true)];
    assert_eq!(s.visible, want.into());
    let before = s.clone();
    for (bad, word) in [
        (json!({"cows": false, "blocks": false}), "cows"),
        (json!({"blocks": false, "particles": "no"}), "particles"),
        (json!({"entity:minecraft:player": false}), "entity:minecraft:player"),
        (json!(["blocks"]), "visible"),
    ] {
        let error = set(&mut s, bad).unwrap_err();
        assert_eq!(error.code(), ErrorCode::InvalidArgument);
        assert!(error.message(Language::En).contains(word), "{error}");
        assert_eq!(s, before);
    }
    let many = |count: usize| (0..count).map(|i| (Thing::Block(format!("a:b{i}")), Some(false))).collect();
    edit(&mut s, |e| e.set_visible(many(498))).unwrap();
    let text = refused(&mut s, ErrorCode::InvalidArgument, |e| e.set_visible(many(499)));
    assert!(text.contains("500"), "{text}");
}

#[test]
fn keyframes_are_stretched_from_a_moment() {
    let mut s = scene(vec![]);
    let fov = add(&mut s, TrackKind::Fov, Value::Null);
    let roll = add(&mut s, TrackKind::Roll, Value::Null);
    let slope = |n| Some(KeyframeValue::Number(n));
    let bent = KeyframeEdit {
        interpolation: Some(Interpolation::Hermite),
        tangent_in: slope(-3.0),
        tangent_out: slope(8.0),
        ..number_at(fov, 2.0, 60.0)
    };
    let ids =
        [set(&mut s, number_at(fov, 1.0, 50.0)), set(&mut s, bent), set(&mut s, number_at(roll, 3.0, 5.0))];
    let after = set(&mut s, number_at(fov, 9.0, 20.0));
    let before = s.clone();
    let stretch = |s: &mut Scene, ids: &[KeyframeId], pivot, factor| {
        edit(s, |e| e.keyframes_stretch(ids, pivot, factor))
    };
    stretch(&mut s, &ids, 1.0, 2.0).unwrap();
    assert_eq!(s.history.len(), before.history.len() + 1);
    let times = |s: &Scene, i: usize| s.tracks[i].keyframes.iter().map(|k| k.t).collect::<Vec<_>>();
    // Track 0 is roll, which came last.
    assert_eq!((times(&s, 1), times(&s, 0)), (vec![1.0, 3.0, 9.0], vec![5.0]));
    let key = &s.tracks[1].keyframes[1];
    assert_eq!((key.tangent_in, key.tangent_out), (slope(-1.5), slope(4.0)));
    // Back again, by stretching and by one undo.
    let stretched = s.clone();
    stretch(&mut s, &ids, 1.0, 0.5).unwrap();
    assert_eq!(s.tracks, before.tracks);
    let mut s = stretched;
    edit(&mut s, |e| e.undo().map(|_| ())).unwrap();
    assert_eq!(s.tracks, before.tracks);

    // The curve is the same one, only slower.
    let both = [ids[0], ids[1], after];
    stretch(&mut s, &both, 0.0, 4.0).unwrap();
    for t in [0.5, 1.3, 2.0, 2.7, 5.5, 8.9] {
        close(look(&s, 4.0 * t).fov, look(&before, t).fov);
    }
    let mut s = before.clone();
    // 3 - 2 × 1.5 is second 0, and past another keyframe is fine as well.
    stretch(&mut s, &[ids[0]], 3.0, 1.5).unwrap();
    assert_eq!(times(&s, 1), [0.0, 2.0, 9.0]);
    stretch(&mut s, &[ids[0]], 3.0, 0.1).unwrap();
    assert_eq!(times(&s, 1).len(), 3);
    assert_eq!(s.tracks[1].keyframes[1].id, ids[0]);

    let mut s = before.clone();
    let code = ErrorCode::InvalidArgument;
    let text = refused(&mut s, code, |e| e.keyframes_stretch(&ids, 3.0, 2.0));
    assert!(text.contains("before second 0"), "{text}");
    // From 2 to 9 is the place of the one that is not named.
    let text = refused(&mut s, code, |e| e.keyframes_stretch(&ids[..2], 1.0, 8.0));
    assert!(text.contains("meet at second 9"), "{text}");
    // Two that are both named and end up together.
    let near = set(&mut s, number_at(fov, 2.00001, 1.0));
    refused(&mut s, code, |e| e.keyframes_stretch(&[ids[1], near], 1.0, 0.05));
    for factor in [0.0, -1.0, 0.001, 101.0, f64::NAN] {
        refused(&mut s, code, |e| e.keyframes_stretch(&ids, 1.0, factor));
    }
    refused(&mut s, code, |e| e.keyframes_stretch(&ids, -1.0, 2.0));
    let gone = [ids[0], KeyframeId::random()];
    refused(&mut s, ErrorCode::NotFound, |e| e.keyframes_stretch(&gone, 1.0, 2.0));

    // A timelapse still cannot run backwards.
    let mut s =
        scene(vec![numbers(TrackSettings::Timelapse, Interpolation::Linear, &[(1.0, 0.0), (2.0, 50.0)])]);
    let late = s.tracks[0].keyframes[0].id;
    let text = refused(&mut s, code, |e| e.keyframes_stretch(&[late], 0.0, 3.0));
    assert!(text.contains("backwards"), "{text}");
}

#[test]
fn many_tracks_get_keyframes_in_one_step() {
    let mut s = scene(vec![]);
    let camera = add(&mut s, TrackKind::Camera, Value::Null);
    let before = s.clone();
    let place = |track_id, t| KeyframeEdit {
        value: KeyframeValue::Camera { pos: [1.0, 2.0, 3.0], yaw: 4.0, pitch: 5.0 },
        ..number_at(track_id, t, 0.0)
    };
    let new = |id, kind| Some(NewTrack { id, kind, settings: Value::Null, name: None, color: None });
    let (roll, fov) = (TrackId::random(), TrackId::random());
    let put = |tilt: KeyframeEdit| {
        vec![
            TrackPut { new: None, keyframes: vec![place(camera, 1.0)], stays: Stays::default() },
            TrackPut {
                new: new(roll, TrackKind::Roll),
                keyframes: vec![tilt, number_at(roll, 2.0, 9.0)],
                stays: Stays::default(),
            },
            TrackPut {
                new: new(fov, TrackKind::Fov),
                keyframes: vec![number_at(fov, 1.0, 30.0)],
                stays: Stays::default(),
            },
        ]
    };
    let ids = edit(&mut s, |e| e.tracks_put(put(number_at(roll, 1.0, 7.0)), KeyframeId::random)).unwrap();
    assert_eq!(ids.iter().map(Vec::len).collect::<Vec<_>>(), [1, 2, 1]);
    assert_eq!(s.tracks.iter().map(|t| t.id).collect::<Vec<_>>(), [roll, fov, camera]);
    assert_eq!(s.tracks[0].keyframes.iter().map(|k| k.id).collect::<Vec<_>>(), ids[1]);
    assert_eq!((look(&s, 1.0).pos, look(&s, 1.0).roll, look(&s, 1.0).fov), ([1.0, 2.0, 3.0], 7.0, 30.0));
    assert_eq!(s.history.len(), before.history.len() + 1);
    assert_eq!(s.history.last().unwrap().action, "track_add");
    edit(&mut s, |e| e.undo().map(|_| ())).unwrap();
    assert_eq!(s.tracks, before.tracks);
    edit(&mut s, |e| e.redo().map(|_| ())).unwrap();
    assert_eq!(s.tracks.len(), 3);

    // On tracks that are all there it is a change of keyframes.
    let there = vec![
        TrackPut { new: None, keyframes: vec![place(camera, 5.0)], stays: Stays::default() },
        TrackPut { new: None, keyframes: vec![number_at(roll, 5.0, 1.0)], stays: Stays::default() },
    ];
    edit(&mut s, |e| e.tracks_put(there, KeyframeId::random)).unwrap();
    assert_eq!(s.history.last().unwrap().action, "keyframes_set_bulk");

    // Something wrong in the middle leaves nothing behind, not even the track before it.
    let mut s = before;
    let far = number_at(roll, -1.0, 7.0);
    refused(&mut s, ErrorCode::InvalidArgument, |e| e.tracks_put(put(far), KeyframeId::random));
    let nowhere = number_at(TrackId::random(), 1.0, 7.0);
    refused(&mut s, ErrorCode::NotFound, |e| e.tracks_put(put(nowhere), KeyframeId::random));
}

/// Somebody leans one view of a scene. All others stay as they were, whatever the track does around it.
#[test]
fn what_is_around_a_new_keyframe_can_stay() {
    let mut s = scene(vec![]);
    let roll = add(&mut s, TrackKind::Roll, Value::Null);
    for (t, value) in [(1.0, 0.0), (4.0, 12.0), (8.0, 0.0), (20.0, 7.0), (24.0, 7.0)] {
        set(&mut s, number_at(roll, t, value));
    }
    let start = s;
    let moments = |from: f64, to: f64| (0..=200).map(move |i| from + (to - from) * f64::from(i) / 200.0);
    // In a bend, where it stands, before the first one, after the last one, and on one that is there.
    for (until, t, from) in [
        (Some(2.0), 3.0, Some(3.5)),
        (Some(5.0), 9.0, Some(11.0)),
        (None, 0.5, Some(0.8)),
        (Some(26.0), 27.0, Some(29.0)),
        (Some(25.0), 27.0, None),
        (Some(4.0), 8.0, Some(12.0)),
        (Some(20.0), 21.0, Some(24.0)),
        (Some(2.0), 7.0, Some(9.0)),
        (Some(21.0), 30.0, None),
    ] {
        for holds in [false, true] {
            let mut s = start.clone();
            let put =
                |keyframes| vec![TrackPut { new: None, keyframes, stays: Stays { until, holds, from } }];
            let ids = edit(&mut s, |e| e.tracks_put(put(vec![number_at(roll, t, 40.0)]), KeyframeId::random));
            assert_eq!(ids.unwrap()[0].len(), 1);
            close(look(&s, t).roll, 40.0);
            for t in moments(0.0, until.unwrap_or(0.0)).chain(moments(from.unwrap_or(40.0), 40.0)) {
                if until.is_some_and(|until| t <= until) || from.is_some_and(|from| t >= from) {
                    close(look(&s, t).roll, look(&start, t).roll);
                }
            }
            // Then it jumps. Until one frame before that all goes on as it was, also what moves there.
            if let Some(until) = until.filter(|_| holds) {
                let last = t - 1.0 / start.export_settings.fps;
                for t in moments(until, last) {
                    close(look(&s, t).roll, look(&start, t).roll);
                }
                close(look(&s, t - 1e-3).roll, look(&start, last).roll);
            }
            assert_eq!(s.history.len(), start.history.len() + 1);
            edit(&mut s, |e| e.undo().map(|_| ())).unwrap();
            assert_eq!(s.tracks, start.tracks);
        }
    }
    // Where nothing moves the hold needs no keyframe of its own.
    let mut s = start.clone();
    let stays = Stays { until: Some(24.0), holds: true, from: None };
    let put = vec![TrackPut { new: None, keyframes: vec![number_at(roll, 30.0, 40.0)], stays }];
    edit(&mut s, |e| e.tracks_put(put, KeyframeId::random)).unwrap();
    assert_eq!(s.tracks[0].keyframes.len(), start.tracks[0].keyframes.len() + 1);
    let mut s = start;
    let bad = Stays { until: Some(-1.0), ..Stays::default() };
    let put = vec![TrackPut { new: None, keyframes: vec![number_at(roll, 3.0, 1.0)], stays: bad }];
    refused(&mut s, ErrorCode::InvalidArgument, |e| e.tracks_put(put, KeyframeId::random));
}

#[test]
fn looks_say_what_does_not_fit() {
    let mut s = scene(vec![]);
    let mut bad = |kind, value, words: [&str; 2]| {
        let track = add(&mut s, kind, Value::Null);
        let edit_ = KeyframeEdit { value, ..number_at(track, 0.0, 0.0) };
        let text =
            refused(&mut s, ErrorCode::InvalidArgument, |e| e.keyframe_set(edit_, KeyframeId::random()));
        assert!(words.iter().all(|word| text.contains(word)), "{text}");
    };
    let color = |red| KeyframeValue::Color { red, green: 0.0, blue: 0.0 };
    bad(TrackKind::Fog, KeyframeValue::Fog { start: 9.0, end: 3.0 }, ["fog", "larger than start"]);
    bad(TrackKind::Fog, color(1.0), ["fog", "\"end\""]);
    bad(TrackKind::SkyColor, color(300.0), ["color", "255"]);
    bad(TrackKind::FogColor, KeyframeValue::Number(1.0), ["fog_color", "\"red\""]);
    bad(TrackKind::Weather, KeyframeValue::Weather { rain: 2.0, thunder: 0.0 }, ["rain", "0 (none) to 1"]);
    bad(TrackKind::NightVision, KeyframeValue::Number(-1.0), ["dark", "to 1"]);
}

/// The near way round holds for both angles of a camera that looks aside, and a color is not rounded.
#[test]
fn one_more_keyframe_keeps_an_aim_and_a_color() {
    let aim = |(yaw, roll)| KeyframeValue::TrackEntity { offset: [0.0, 1.0, 3.0], yaw, pitch: 5.0, roll };
    let color = |red| KeyframeValue::Color { red, green: 100.0 - red, blue: 0.3 };
    let settings = TrackSettings::TrackEntity {
        target_uuid: ALWAYS,
        anchor: Anchor::Head,
        follow_rotation: true,
        follow_pitch: false,
    };
    let list = [(0.0, (170.0, 350.0)), (4.0, (-170.0, 10.0)), (6.0, (-100.0, 40.0))];
    let mut scene = scene(vec![
        track(settings, keys(Interpolation::Smooth, &list, aim)),
        track(
            TrackSettings::SkyColor,
            keys(Interpolation::Smooth, &[(0.0, 9.9), (4.0, 60.0), (6.0, 77.7)], color),
        ),
    ]);
    let before = scene.clone();
    for track in [0, 1] {
        let id = scene.tracks[track].id;
        by_hand(&mut scene).keyframe_add(id, 1.7, KeyframeId::random()).unwrap();
    }
    for t in 0..60 {
        let t = f64::from(t) / 10.0;
        let (now, then) = (look(&scene, t), look(&before, t));
        close(now.yaw, then.yaw);
        close(now.roll, then.roll);
        let (now, then) = (now.look.sky_color.unwrap(), then.look.sky_color.unwrap());
        close(now.red, then.red);
        close(now.green, then.green);
    }
}

#[test]
fn ready_made_shapes() {
    use EaseShape::*;
    let place = |n: f64| ([n * n, 64.0, 3.0 * n], 40.0 * n, 0.0);
    let list: Vec<_> = (0..4).map(|n| (f64::from(n) * 2.0, place(f64::from(n)))).collect();
    let flown = camera(Interpolation::Smooth, &list);
    let zoom = numbers(TrackSettings::Fov, Interpolation::Smooth, &[(0.0, 70.0), (4.0, 30.0), (6.0, 50.0)]);
    let ids = |track: &Track| track.keyframes.iter().map(|k| k.id).collect::<Vec<_>>();
    let (all, fov) = (ids(&flown), ids(&zoom));
    let (camera_id, fov_id) = (flown.id, zoom.id);
    let mut s = scene(vec![flown, zoom]);
    let old = s.tracks.clone();

    // Four keyframes are one move: only its two ends are gentle, and the path has no keyframe that changed otherwise.
    let paces = |s: &Scene| {
        s.tracks[0].keyframes.iter().map(|k| (k.ease.pace_in, k.ease.pace_out)).collect::<Vec<_>>()
    };
    assert_eq!(by_hand(&mut s).keyframes_ease(&all, Gentle).unwrap(), all);
    assert_eq!(paces(&s), [(None, Some(0.0)), (None, None), (None, None), (Some(0.0), None)]);
    by_hand(&mut s).keyframes_ease(&all, GentleStart).unwrap();
    assert_eq!(paces(&s), [(None, Some(0.0)), (None, None), (None, None), (Some(1.0), None)]);
    by_hand(&mut s).keyframes_ease(&all, Even).unwrap();
    assert_eq!(
        paces(&s),
        [(None, Some(1.0)), (Some(1.0), Some(1.0)), (Some(1.0), Some(1.0)), (Some(1.0), None)]
    );
    by_hand(&mut s).keyframes_ease(&all, Auto).unwrap();
    assert_eq!(s.tracks, old);

    // A single one means itself: how the camera arrives, how it leaves, or both.
    for (at, to, wanted) in [
        (1, GentleStop, [(None, None), (Some(0.0), None), (None, None), (None, None)]),
        (1, GentleStart, [(None, None), (None, Some(0.0)), (None, None), (None, None)]),
        (1, Gentle, [(None, None), (Some(0.0), Some(0.0)), (None, None), (None, None)]),
        (1, Even, [(None, None), (None, Some(1.0)), (Some(1.0), None), (None, None)]),
        (3, Even, [(None, None), (None, None), (None, Some(1.0)), (Some(1.0), None)]),
        // At the ends of a track there is only one side.
        (0, Gentle, [(None, Some(0.0)), (None, None), (None, None), (None, None)]),
        (3, Gentle, [(None, None), (None, None), (None, None), (Some(0.0), None)]),
    ] {
        assert_eq!(by_hand(&mut s).keyframes_ease(&all[at..=at], to).unwrap(), &all[at..=at]);
        assert_eq!(paces(&s), wanted, "{to} at {at}");
        let ends = (all[at.saturating_sub(1)], all[(at + 1).min(3)]);
        let shown = match (at, to) {
            (0, Gentle) => GentleStart,
            (3, Gentle) => GentleStop,
            _ => to,
        };
        assert_eq!(track_graph(&s, camera_id, ends, &all[at..=at], vec![], 4).unwrap().1, Some(shown));
        by_hand(&mut s).undo().unwrap();
        assert_eq!(s.tracks, old);
    }
    // What a single keyframe got it can lose again, on both sides.
    for to in [GentleStop, GentleStart, Gentle, Even, Sudden] {
        for at in 0..4 {
            let mut editor = by_hand(&mut s);
            if editor.keyframes_ease(&all[at..=at], to).is_ok() {
                editor.keyframes_ease(&all[at..=at], Auto).unwrap();
            }
            assert_eq!(s.tracks, old, "{to} at {at}");
        }
    }
    // But a wait or a straight line that leads to it stays.
    for way in [Interpolation::Hold, Interpolation::Linear] {
        let mut other = s.clone();
        other.tracks.iter_mut().for_each(|track| track.keyframes[0].interpolation = way);
        let before = other.tracks.clone();
        let _ = by_hand(&mut other).keyframes_ease(&[all[1], fov[1]], Auto).unwrap();
        assert_eq!(other.tracks, before);
    }
    // Nothing stops at the first one, and nothing starts at the last one.
    for (at, to) in [(0, GentleStop), (3, GentleStart)] {
        let error = by_hand(&mut s).keyframes_ease(&all[at..=at], to).unwrap_err();
        assert_eq!(error.code(), ErrorCode::InvalidArgument);
    }
    // Without a path a stop is a flat curve, and the other end of the stretch is as it was.
    by_hand(&mut s).keyframes_ease(&fov[1..2], GentleStop).unwrap();
    let k = &s.tracks[1].keyframes;
    assert_eq!((k[0].interpolation, k[0].tangent_out), (Interpolation::Hermite, None));
    assert_eq!((k[1].tangent_in, k[1].tangent_out), (Some(KeyframeValue::Number(0.0)), None));
    assert_eq!(k[1].interpolation, Interpolation::Smooth);
    by_hand(&mut s).undo().unwrap();

    // Without a path the curve itself changes. Both tracks at once are one step.
    let steps = s.history.iter().filter(|h| !h.undone).count();
    by_hand(&mut s).keyframes_ease(&[fov[0], fov[1], all[0]], GentleStart).unwrap();
    assert_eq!(s.history.iter().filter(|h| !h.undone).count(), steps + 1);
    let k = &s.tracks[1].keyframes;
    assert_eq!(
        (k[0].interpolation, k[0].tangent_out),
        (Interpolation::Hermite, Some(KeyframeValue::Number(0.0)))
    );
    // The track goes on after it, so the move flows on.
    assert_eq!((k[1].tangent_in, k[1].interpolation), (None, Interpolation::Smooth));
    by_hand(&mut s).keyframes_ease(&fov[1..], GentleStart).unwrap();
    assert_eq!(s.tracks[1].keyframes[2].tangent_in, Some(KeyframeValue::Number(10.0)));
    by_hand(&mut s).keyframes_ease(&fov, Sudden).unwrap();
    assert_eq!(look(&s, 3.9).fov, 70.0);
    by_hand(&mut s).keyframes_ease(&fov, Even).unwrap();
    assert_eq!(look(&s, 1.0).fov, 60.0);
    assert!(s.tracks[1].keyframes.iter().all(|k| k.tangent_in.is_none() && k.tangent_out.is_none()));

    // The graph knows which shape a move has.
    for to in EaseShape::ALL {
        for (id, all) in [(camera_id, &all), (fov_id, &fov)] {
            by_hand(&mut s).keyframes_ease(all, *to).unwrap();
            let ends = (all[0], all[all.len() - 1]);
            assert_eq!(track_graph(&s, id, ends, all, vec![], 4).unwrap().1, Some(*to), "{to}");
        }
    }
    // To hold is one thing, whether it was chosen as the way to the next keyframe or as the shape.
    let mut held = s.clone();
    held.tracks.iter_mut().for_each(|track| track.keyframes[1].interpolation = Interpolation::Hold);
    for (id, all) in [(camera_id, &all), (fov_id, &fov)] {
        let ends = (all[1], all[2]);
        assert_eq!(track_graph(&held, id, ends, &all[1..=1], vec![], 4).unwrap().1, Some(Sudden));
    }
    let error = by_hand(&mut s).keyframes_ease(&[KeyframeId::random()], Even).unwrap_err();
    assert_eq!(error.code(), ErrorCode::NotFound);
}

#[test]
fn handles_and_speeds_are_checked_and_kept() {
    let flown = camera(Interpolation::Smooth, &[(0.0, ([0.0; 3], 0.0, 0.0)), (2.0, ([9.0; 3], 0.0, 0.0))]);
    let zoom = numbers(TrackSettings::Fov, Interpolation::Hermite, &[(0.0, 70.0), (4.0, 30.0)]);
    let (camera_id, fov_id, first) = (flown.id, zoom.id, flown.keyframes[0].clone());
    let mut s = scene(vec![flown, zoom]);
    let edit = |track_id, value, ease| KeyframeEdit {
        track_id,
        keyframe_id: None,
        t: 0.0,
        value,
        interpolation: None,
        tangent_in: None,
        tangent_out: None,
        ease,
    };
    let fov = KeyframeValue::Number(70.0);
    for ease in [
        Ease { reach_out: Some(0.0), ..Ease::default() },
        Ease { reach_in: Some(1.5), ..Ease::default() },
        Ease { reach_in: Some(f64::NAN), ..Ease::default() },
        Ease { pace_out: Some(1.0), ..Ease::default() },
    ] {
        let error = by_hand(&mut s).keyframe_set(edit(fov_id, fov, ease), KeyframeId::random()).unwrap_err();
        assert_eq!(error.code(), ErrorCode::InvalidArgument, "{ease:?}");
    }
    for pace in [-0.1, 1001.0] {
        let ease = Ease { pace_in: Some(pace), ..Ease::default() };
        assert!(by_hand(&mut s).keyframe_set(edit(camera_id, first.value, ease), first.id).is_err());
    }
    // What is left out stays with `keyframe_id`.
    let ease = Ease { pace_out: Some(0.5), reach_out: Some(0.6), ..Ease::default() };
    let with_id = |ease| KeyframeEdit { keyframe_id: Some(first.id), ..edit(camera_id, first.value, ease) };
    by_hand(&mut s).keyframe_set(with_id(ease), first.id).unwrap();
    by_hand(&mut s)
        .keyframe_set(with_id(Ease { reach_out: Some(0.9), ..Ease::default() }), first.id)
        .unwrap();
    assert_eq!(s.tracks[0].keyframes[0].ease, Ease { reach_out: Some(0.9), ..ease });
    by_hand(&mut s).undo().unwrap();
    by_hand(&mut s).undo().unwrap();
    assert_eq!(s.tracks[0].keyframes[0], first);
}

#[test]
fn one_speed_for_a_whole_move() {
    // 3, 4 and 5 blocks in a row, each in 2 seconds. In 6 seconds that is 2 blocks per second.
    let at = |x| ([x, 64.0, 0.0], 0.0, 0.0);
    let list = [(1.0, at(0.0)), (3.0, at(3.0)), (5.0, at(7.0)), (7.0, at(12.0)), (9.0, at(12.5))];
    let flown = camera(Interpolation::Linear, &list);
    let ids: Vec<_> = flown.keyframes.iter().map(|k| k.id).collect();
    let mut s = scene(vec![flown]);
    let old = s.tracks.clone();
    let moved = by_hand(&mut s).keyframes_one_speed(&ids[..4]).unwrap();
    assert_eq!(moved, [(ids[0], 1.0), (ids[1], 2.5), (ids[2], 4.5), (ids[3], 7.0)]);
    for (t, x) in [(1.0, 0.0), (2.0, 2.0), (3.0, 4.0), (4.5, 7.0), (6.0, 10.0), (7.0, 12.0)] {
        close(look(&s, t).pos[0], x);
    }
    by_hand(&mut s).undo().unwrap();
    assert_eq!(s.tracks, old);

    // Two in the same place have no speed between them, and one alone has no way. Nothing changes.
    let mut stands = scene(vec![camera(
        Interpolation::Linear,
        &[(0.0, at(0.0)), (1.0, at(5.0)), (2.0, at(5.0)), (3.0, at(9.0))],
    )]);
    let before = stands.clone();
    let all: Vec<_> = stands.tracks[0].keyframes.iter().map(|k| k.id).collect();
    for ids in [&all[..], &all[1..3], &all[..1]] {
        let error = by_hand(&mut stands).keyframes_one_speed(ids).unwrap_err();
        assert_eq!(error.code(), ErrorCode::InvalidArgument);
        assert_eq!(stands.tracks, before.tracks);
    }
    let zoom = numbers(TrackSettings::Fov, Interpolation::Linear, &[(0.0, 70.0), (4.0, 30.0)]);
    let ids: Vec<_> = zoom.keyframes.iter().map(|k| k.id).collect();
    assert!(by_hand(&mut scene(vec![zoom])).keyframes_one_speed(&ids).is_err());
}

/// The editor bends a path in the picture like this: another slope on both sides, and the pace that the keyframe had until
/// then, on the side where the camera arrives.
#[test]
fn a_bend_that_keeps_its_pace_does_not_rush() {
    let at = |x, z, yaw| ([x, 64.0, z], yaw, 10.0);
    let list = [(0.0, at(0.0, 0.0, 0.0)), (3.0, at(9.0, 3.0, 10.0)), (6.0, at(18.0, 2.0, 20.0))];
    let more = [(9.0, at(27.0, 6.0, 30.0)), (12.0, at(36.0, 8.0, 40.0)), (15.0, at(45.0, 8.0, 45.0))];
    let flown = camera(Interpolation::Smooth, &[list, more].concat());
    let graph = |track: &Track| {
        let (from, to) = (track.keyframes[0].id, track.keyframes[5].id);
        track_graph(&scene(vec![track.clone()]), track.id, (from, to), &[], vec![], 64).unwrap().0.stretches
    };
    let speeds = |one: &GraphStretch| one.points.iter().map(|p| p.speed.unwrap()).collect::<Vec<_>>();
    let was = graph(&flown);
    let slope = |up: f64| {
        let old = &was[2].leaves.as_ref().unwrap().slopes;
        Some(KeyframeValue::Camera { pos: [old[0], old[1] + up, old[2] - up], yaw: old[3], pitch: old[4] })
    };
    for up in [1.0, 8.0, 16.0] {
        let mut bent = flown.clone();
        (bent.keyframes[1].interpolation, bent.keyframes[2].interpolation) =
            (Interpolation::Hermite, Interpolation::Hermite);
        (bent.keyframes[2].tangent_in, bent.keyframes[2].tangent_out) = (slope(up), slope(up));
        let rushes = graph(&bent);
        let pace = was[1].arrives.as_ref().unwrap().pace.unwrap();
        bent.keyframes[2].ease.pace_in = Some(pace);
        let now = graph(&bent);
        // The keyframe keeps its part of the average, and there is no jump.
        let (arrives, leaves) = (*speeds(&now[1]).last().unwrap(), speeds(&now[2])[0]);
        assert!((arrives / now[1].average.unwrap() - pace).abs() < 1e-6, "{up}: {arrives}");
        assert!((arrives - leaves).abs() < 1e-6, "{up}: {arrives} and {leaves}");
        assert!(arrives <= speeds(&rushes[2])[0] + 1e-6, "{up}: slower than without");
        // The far ends are as fast as they were, and so is all of what lies beyond them.
        for i in [0, 3, 4] {
            for (a, b) in speeds(&was[i]).iter().zip(speeds(&now[i])) {
                assert!((a - b).abs() < 1e-9, "{up}: stretch {i} went {a} and goes {b}");
            }
        }
        assert!((speeds(&now[1])[0] - speeds(&was[1])[0]).abs() < 1e-6);
        assert!((speeds(&now[2]).last().unwrap() - speeds(&was[2]).last().unwrap()).abs() < 1e-6);
    }
}

/// The editor shows two speeds: the graph has the one of the track, and the way in the picture the one between two looks at
/// the camera, half from the look before and half to the one after. Nobody should see two different numbers.
#[test]
fn the_graph_and_the_way_in_the_picture_have_one_speed() {
    let at = |x, y, z, yaw| ([x, y, z], yaw, 10.0);
    let list =
        [(0.0, at(0.0, 64.0, 0.0, 0.0)), (3.0, at(9.0, 65.0, 3.0, 40.0)), (6.0, at(18.0, 66.0, 2.0, 80.0))];
    let more = [(9.0, at(27.0, 66.0, 6.0, 60.0)), (12.0, at(36.0, 65.0, 8.0, 100.0))];
    let mut bent = camera(Interpolation::Smooth, &[&list[..], &more].concat());
    (bent.keyframes[1].interpolation, bent.keyframes[2].interpolation) =
        (Interpolation::Hermite, Interpolation::Hermite);
    let slope = Some(KeyframeValue::Camera { pos: [3.0, 5.0, -5.0], yaw: 5.0, pitch: 0.0 });
    (bent.keyframes[2].tangent_in, bent.keyframes[2].tangent_out) = (slope, slope);
    let mut paced = bent.clone();
    (paced.keyframes[1].ease.pace_out, paced.keyframes[2].ease.pace_in) = (Some(0.3), Some(1.0));
    paced.keyframes[2].ease.reach_in = Some(0.6);
    for track in [bent, paced] {
        let (id, from, to) = (track.id, track.keyframes[0].id, track.keyframes[4].id);
        let scene = scene(vec![track]);
        let stretches = track_graph(&scene, id, (from, to), &[], vec![], 48).unwrap().0.stretches;
        let step = 1.0 / 60.0;
        for one in &stretches {
            assert_eq!(one.unit, Some(GraphUnit::Blocks));
            for point in one.points.iter().filter(|point| point.t >= step && point.t <= 12.0 - step) {
                let place = |t| look(&scene, t).pos;
                let far = |a: Vec3, b: Vec3| (0..3).map(|i| (a[i] - b[i]).powi(2)).sum::<f64>().sqrt();
                let (was, is, will) = (place(point.t - step), place(point.t), place(point.t + step));
                let (seen, says) = ((far(was, is) + far(is, will)) / (2.0 * step), point.speed.unwrap());
                let least = 0.03 * one.average.unwrap();
                assert!(
                    (seen - says).abs() < least,
                    "at {}: {seen} in the picture, {says} in the graph",
                    point.t
                );
            }
        }
    }
}
