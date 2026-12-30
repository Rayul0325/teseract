//! Which track wins, what happens at the edges, and the way back from recording ticks to the video.
#![allow(clippy::unwrap_used, clippy::panic)]

mod common;

use common::*;
use teseract_core::Interpolation::{Hold, Linear};
use teseract_core::TrackSettings::{Fov, Roll, Speed, Timelapse};
use teseract_core::*;
use teseract_timeline::*;

fn still(x: f64) -> Track {
    camera(Hold, &[(0.0, ([x, 0.0, 0.0], x, 0.0))])
}

fn times(scene: &Scene, tick: u64) -> Vec<f64> {
    SceneCamera::new(scene, WORLD, FOV).times_of_tick(tick)
}

#[test]
fn without_tracks_it_is_the_eyes_of_the_recorder() {
    let state = look(&scene(vec![]), 0.525);
    assert_eq!(state.world_tick, 10.5);
    // Yaw goes from 350 over 10 to 30 and so on: 190 at tick 10, 210 at tick 11.
    assert_eq!((state.pos, state.yaw, state.pitch), ([-10.5, 65.0, 5.25], 200.0, -5.0));
    // 350 at tick 0, 10 at tick 1: the near way.
    assert_eq!(look(&scene(vec![]), 0.025).yaw, 360.0);
    assert_eq!((state.roll, state.fov), (0.0, 70.0));
    assert_eq!(state.warnings, []);
}

#[test]
fn says_whose_eyes_it_is() {
    let recorder = Some(ALWAYS);
    let eyes = |tracks: Vec<Track>, t| look(&scene(tracks), t).eyes;
    // Without a camera of its own, also between two ticks, after the end, and when it shakes or leans.
    for t in [0.0, 0.525, 1000.0] {
        assert_eq!(eyes(vec![], t), recorder, "{t}");
    }
    assert_eq!(eyes(vec![shaking(), numbers(Roll, Linear, &[(0.0, 30.0)])], 2.0), recorder);
    assert_eq!(eyes(vec![still(1.0)], 1.0), None);
    assert_eq!(eyes(vec![orbit(OrbitCenter::Entity(TWICE), 0.0, 9.0)], 1.0), None);

    let on = |anchor, offset| {
        let mut track = follow(TWICE, false, offset, 1.0, 10.0);
        track.settings = TrackSettings::TrackEntity {
            target_uuid: TWICE,
            anchor,
            follow_rotation: false,
            follow_pitch: true,
        };
        track
    };
    assert_eq!(eyes(vec![on(Anchor::Head, [0.0; 3])], 1.0), Some(TWICE));
    assert_eq!(eyes(vec![on(Anchor::Head, [0.1, 0.1, -0.1])], 1.0), Some(TWICE), "still inside of the head");
    assert_eq!(eyes(vec![on(Anchor::Head, [0.0, 0.0, 0.3])], 1.0), None);
    assert_eq!(eyes(vec![on(Anchor::Body, [0.0; 3])], 1.0), None);
    // Before the track begins, and while its target is away.
    assert_eq!(eyes(vec![on(Anchor::Head, [0.0; 3])], 0.9), recorder);
    assert_eq!(eyes(vec![on(Anchor::Head, [0.0; 3])], 2.0), None);
    // The upper one counts. One whose target is nowhere does nothing.
    assert_eq!(
        eyes(vec![orbit(OrbitCenter::Point([0.0; 3]), 0.0, 9.0), on(Anchor::Head, [0.0; 3])], 1.0),
        None
    );
    let mut nobody = on(Anchor::Head, [0.0; 3]);
    nobody.settings = TrackSettings::TrackEntity {
        target_uuid: NOBODY,
        anchor: Anchor::Head,
        follow_rotation: true,
        follow_pitch: true,
    };
    assert_eq!(eyes(vec![nobody], 1.0), recorder);
}

/// A keyframe that turns the camera makes it no longer what these eyes see, but it is still in their head.
#[test]
fn looks_aside_out_of_a_head() {
    let on = |follow_rotation, follow_pitch, [yaw, pitch, roll]: [f64; 3]| {
        let settings = TrackSettings::TrackEntity {
            target_uuid: TWICE,
            anchor: Anchor::Head,
            follow_rotation,
            follow_pitch,
        };
        let value = |aim: [f64; 3]| KeyframeValue::TrackEntity {
            offset: [0.0; 3],
            yaw: aim[0],
            pitch: aim[1],
            roll: aim[2],
        };
        let list = [(1.0, [yaw, pitch, roll]), (10.0, [yaw, pitch, roll])];
        let state = look(&scene(vec![track(settings, keys(Linear, &list, value))]), 1.0);
        (state.eyes, state.aside)
    };
    for follow_rotation in [true, false] {
        assert_eq!(on(follow_rotation, true, [0.0; 3]), (Some(TWICE), false));
        assert_eq!(on(follow_rotation, true, [0.0, 0.0, 20.0]), (Some(TWICE), false), "only tilted");
        assert_eq!(on(follow_rotation, true, [180.0, 0.0, 0.0]), (Some(TWICE), true));
        assert_eq!(on(follow_rotation, true, [0.0, -5.0, 0.0]), (Some(TWICE), true));
    }
    // It does not nod along.
    assert_eq!(on(true, false, [0.0; 3]), (Some(TWICE), true));
    assert_eq!(on(false, false, [0.0; 3]), (Some(TWICE), false), "this says nothing without follow_rotation");
}

#[test]
fn the_upper_track_wins() {
    let mut scene = scene(vec![still(1.0), still(2.0)]);
    assert_eq!(look(&scene, 1.0).pos[0], 1.0);
    scene.tracks[0].enabled = false;
    assert_eq!(look(&scene, 1.0).pos[0], 2.0);
    scene.tracks[0].enabled = true;
    // A track without keyframes says nothing.
    scene.tracks[0].keyframes.clear();
    assert_eq!(look(&scene, 1.0).pos[0], 2.0);
    scene.tracks[1].keyframes.clear();
    assert_eq!(look(&scene, 1.0).pos[0], -20.0);
}

#[test]
fn follow_and_orbit_replace_the_camera_even_below_it() {
    let circle = orbit(OrbitCenter::Point([100.0, 0.0, 0.0]), 1.0, 3.0);
    let walk = follow(ALWAYS, true, [0.0, 50.0, 0.0], 2.0, 4.0);
    let mut scene = scene(vec![still(1.0), circle, walk]);
    let y_and_x = |scene: &Scene, t| (look(scene, t).pos[1], look(scene, t).pos[0].round());
    assert_eq!(y_and_x(&scene, 0.999), (0.0, 1.0));
    // Both ends of the range belong to it.
    assert_eq!(y_and_x(&scene, 1.0), (0.0, 100.0));
    assert_eq!(y_and_x(&scene, 3.0), (0.0, 100.0));
    assert_eq!(y_and_x(&scene, 3.001), (114.0, 6.0));
    assert_eq!(y_and_x(&scene, 4.001), (0.0, 1.0));
    scene.tracks.swap(1, 2);
    assert_eq!(y_and_x(&scene, 2.0), (114.0, 4.0));
    assert_eq!(y_and_x(&scene, 1.9), (0.0, 90.0));
}

#[test]
fn a_range_track_needs_two_keyframes() {
    for mut track in [
        follow(ALWAYS, true, [0.0; 3], 1.0, 3.0),
        orbit(OrbitCenter::Point([0.0; 3]), 1.0, 3.0),
        numbers(Timelapse, Linear, &[(1.0, 500.0), (3.0, 600.0)]),
        shaking(),
    ] {
        let plain = look(&scene(vec![still(1.0)]), 1.0);
        assert_ne!(look(&scene(vec![still(1.0), track.clone()]), 1.0), plain);
        track.keyframes.pop();
        assert_eq!(look(&scene(vec![still(1.0), track.clone()]), 1.0), plain);
        track.keyframes.pop();
        assert_eq!(look(&scene(vec![still(1.0), track]), 1.0), plain);
    }
}

fn shaking() -> Track {
    let value = |()| KeyframeValue::CameraShake { intensity: 2.0, frequency: 1.0 };
    let list = [(0.0, ()), (3.0, ())];
    track(TrackSettings::CameraShake { seed: 7 }, keys(Linear, &list, value))
}

#[test]
fn shaking_is_calm_without_frequency_and_differs_by_seed() {
    let mut track = shaking();
    let state = |track: &Track| look(&scene(vec![still(0.0), track.clone()]), 1.3);
    let first = state(&track);
    assert_eq!(first, state(&track));
    track.settings = TrackSettings::CameraShake { seed: 8 };
    assert_ne!(first, state(&track));
    track.keyframes.iter_mut().for_each(|k| {
        k.value = KeyframeValue::CameraShake { intensity: 2.0, frequency: 0.0 };
    });
    assert_eq!((state(&track).yaw, state(&track).pitch, state(&track).roll), (0.0, 0.0, 0.0));
}

#[test]
fn shaking_goes_back_and_forth_once_per_swing() {
    let value = |()| KeyframeValue::CameraShake { intensity: 3.0, frequency: 2.0 };
    let settings = TrackSettings::CameraShake { seed: 1 };
    let scene = scene(vec![still(0.0), track(settings, keys(Linear, &[(0.0, ()), (10.0, ())], value))]);
    let yaws: Vec<f64> = (0..=10_000).map(|i| look(&scene, f64::from(i) / 1000.0).yaw).collect();
    let crossings = yaws.windows(2).filter(|p| p[0] * p[1] < 0.0).count();
    // 20 swings in 10 seconds, two crossings each.
    assert!((39..=41).contains(&crossings), "{crossings}");
    assert!(yaws.iter().all(|y| y.abs() <= 3.0));
    assert!(yaws.iter().any(|y| y.abs() > 2.0));
    // Smooth: no jumps.
    assert!(yaws.windows(2).all(|p| (p[0] - p[1]).abs() < 0.05));
}

#[test]
fn the_world_stops_at_the_end_of_the_recording() {
    let mut scene = scene(vec![]);
    let short = World { ticks: 30 };
    let state = |scene: &Scene, t| camera_at(scene, t, short, FOV);
    assert_eq!(state(&scene, 1.4).world_tick, 28.0);
    assert_eq!(state(&scene, 1.5).world_tick, 30.0);
    // Tick 30 has no data. The last one that does is 29.
    assert_eq!(state(&scene, 1.5).pos, [-29.0, 65.0, 14.5]);
    assert_eq!(state(&scene, 99.0), state(&scene, 1.5));
    scene.start_tick = 5000;
    assert_eq!(state(&scene, 0.0).world_tick, 30.0);
    // A cut can go back from the end.
    scene.tracks.push(numbers(Timelapse, Linear, &[(1.0, 10.0), (2.0, 100.0)]));
    assert_eq!(state(&scene, 0.9).world_tick, 30.0);
    assert_eq!(state(&scene, 1.0).world_tick, 10.0);
    assert_eq!(state(&scene, 3.0).world_tick, 30.0);
    // Nothing recorded at all.
    let state = camera_at(&scene, 1.0, World { ticks: 0 }, FOV);
    assert_eq!((state.pos, state.world_tick), ([0.0; 3], 0.0));
}

#[test]
fn odd_moments_do_no_harm() {
    let scene = scene(vec![numbers(Speed, Linear, &[(0.0, 1.0), (2.0, 0.0)]), shaking()]);
    assert_eq!(look(&scene, -5.0), look(&scene, 0.0));
    assert_eq!(look(&scene, f64::NAN), look(&scene, 0.0));
    assert_eq!(look(&scene, f64::INFINITY).world_tick, 20.0);
}

#[test]
fn targets_that_are_not_there() {
    let kind = |t: f64, uuid| {
        let track = follow(uuid, false, [0.0; 3], 0.0, 50.0);
        let state = look(&scene(vec![track]), t);
        (state.pos[0], state.warnings.first().map(|w| w.kind))
    };
    use CameraWarningKind::*;
    // GUEST is there from tick 40 to 119, at x = tick / 10.
    assert_eq!(kind(1.0, GUEST), (4.0, Some(TargetNotYet)));
    assert_eq!(kind(2.0, GUEST), (4.0, None));
    assert_eq!(kind(5.95, GUEST), (11.9, None));
    assert_eq!(kind(5.975, GUEST), (11.9, None));
    assert_eq!(kind(6.0, GUEST), (11.9, Some(TargetGone)));
    // TWICE is away from tick 30 to 79. It waits where it was last.
    assert_eq!(kind(0.0, TWICE), (1.0, Some(TargetNotYet)));
    assert_eq!(kind(3.0, TWICE), (2.9, Some(TargetGone)));
    assert_eq!(kind(4.0, TWICE), (8.0, None));
    // At the very end it is still there, although tick 1000 has no data.
    assert_eq!(kind(50.0, TWICE), (99.9, None));
}

#[test]
fn a_target_that_is_never_there_turns_the_track_off() {
    let nobody = follow(NOBODY, true, [0.0; 3], 0.0, 4.0);
    let circle = orbit(OrbitCenter::Point([100.0, 0.0, 0.0]), 2.0, 4.0);
    let scene = scene(vec![still(1.0), nobody.clone(), circle]);
    let warning = CameraWarning { track_id: nobody.id, kind: CameraWarningKind::TargetMissing };
    let state = look(&scene, 1.0);
    assert_eq!((state.pos[0], state.warnings), (1.0, vec![warning]));
    let state = look(&scene, 2.0);
    assert_eq!((state.pos[0], state.warnings), (100.0, vec![warning]));
    assert_eq!(look(&scene, 5.0).warnings, []);
}

#[test]
fn stretches_without_the_target() {
    use CameraWarningKind::*;
    let list = |scene: &Scene| -> Vec<_> {
        let found = SceneCamera::new(scene, WORLD, FOV).missing_targets();
        found.iter().map(|m| (m.kind, m.from, m.to)).collect()
    };
    let twice = follow(TWICE, true, [0.0; 3], 0.25, 10.0);
    let mut scene = scene(vec![twice]);
    assert_eq!(list(&scene), [(TargetNotYet, 0.25, 0.5), (TargetGone, 1.5, 4.0)]);
    // At half speed from tick 20 it takes twice as long, and it never waits.
    scene.start_tick = 20;
    scene.tracks.push(numbers(Speed, Hold, &[(0.0, 0.5)]));
    assert_eq!(list(&scene), [(TargetGone, 1.0, 6.0)]);
    // A cut to where it is missing, and back.
    scene.tracks.push(numbers(Timelapse, Linear, &[(7.0, 5.0), (8.0, 15.0)]));
    assert_eq!(list(&scene), [(TargetGone, 1.0, 6.0), (TargetNotYet, 7.0, 7.5), (TargetGone, 9.5, 10.0)]);
    scene.tracks.push(orbit(OrbitCenter::Entity(NOBODY), 1.0, 2.0));
    assert_eq!(list(&scene).last(), Some(&(TargetMissing, 1.0, 2.0)));
    scene.tracks.iter_mut().for_each(|t| t.enabled = false);
    assert_eq!(list(&scene), []);
}

#[test]
fn several_timelapses() {
    let a = numbers(Timelapse, Linear, &[(2.0, 100.0), (6.0, 140.0)]);
    let b = numbers(Timelapse, Linear, &[(4.0, 500.0), (8.0, 580.0)]);
    let tick = |scene: &Scene, t| look(scene, t).world_tick;
    // a on top: b is seen only after a.
    let mut scene = scene(vec![a, b]);
    for (t, want) in [(1.0, 20.0), (4.0, 120.0), (6.0, 140.0), (6.5, 550.0), (8.0, 580.0), (9.0, 600.0)] {
        assert_eq!(tick(&scene, t), want, "{t}");
    }
    // b on top: it cuts a off.
    scene.tracks.swap(0, 1);
    for (t, want) in [(3.0, 110.0), (4.0, 500.0), (6.0, 540.0), (9.0, 600.0)] {
        assert_eq!(tick(&scene, t), want, "{t}");
    }
    // A short one inside a longer one, on top of it.
    scene.tracks[0] = numbers(Timelapse, Linear, &[(3.0, 500.0), (4.0, 580.0)]);
    for (t, want) in [(3.5, 540.0), (5.0, 130.0), (7.0, 160.0)] {
        assert_eq!(tick(&scene, t), want, "{t}");
    }
    // Both end together: the upper one was on screen.
    scene.tracks[0] = numbers(Timelapse, Linear, &[(3.0, 500.0), (6.0, 560.0)]);
    assert_eq!(tick(&scene, 7.0), 580.0);
    scene.tracks.swap(0, 1);
    assert_eq!(tick(&scene, 7.0), 160.0);
}

#[test]
fn speed_goes_on_after_a_timelapse() {
    let scene = scene(vec![
        numbers(Speed, Linear, &[(0.0, 0.0), (10.0, 10.0)]),
        numbers(Timelapse, Linear, &[(2.0, 100.0), (4.0, 100.0)]),
    ]);
    // Speed is t. Before: 20 × t² / 2. After: 100 + 20 × (t² - 4²) / 2.
    close(look(&scene, 1.0).world_tick, 10.0);
    close(look(&scene, 3.0).world_tick, 100.0);
    close(look(&scene, 6.0).world_tick, 300.0);
}

#[test]
fn where_a_tick_appears() {
    assert_eq!(times(&scene(vec![]), 7), [0.35]);
    assert_eq!(times(&scene(vec![]), 0), [0.0]);
    assert_eq!(times(&scene(vec![]), 1000), [50.0]);
    assert!(times(&scene(vec![]), 1001).is_empty());

    // The world stops at tick 20, from second 1 to 3.
    let mut scene = scene(vec![numbers(Speed, Hold, &[(0.0, 1.0), (1.0, 0.0), (3.0, 2.0)])]);
    assert_eq!(times(&scene, 20), [1.0]);
    assert_eq!(times(&scene, 60), [4.0]);
    scene.start_tick = 10;
    assert!(times(&scene, 5).is_empty());
    // It stops for good.
    scene.tracks[0] = numbers(Speed, Hold, &[(0.0, 1.0), (1.0, 0.0)]);
    assert_eq!(times(&scene, 30), [1.0]);
    assert!(times(&scene, 31).is_empty());
}

#[test]
fn a_tick_can_appear_more_than_once() {
    // 0 to 40, back to 10 up to 90, then on from 90.
    let mut scene = scene(vec![numbers(Timelapse, Linear, &[(2.0, 10.0), (4.0, 90.0)])]);
    assert_eq!(times(&scene, 5), [0.25]);
    assert_eq!(times(&scene, 10), [0.5, 2.0]);
    assert_eq!(times(&scene, 30), [1.5, 2.5]);
    // The cut comes at the moment tick 40 would appear, so only the timelapse shows it.
    assert_eq!(times(&scene, 40), [2.75]);
    // The end of the timelapse and the start of what follows are the same moment.
    assert_eq!(times(&scene, 90), [4.0]);
    assert_eq!(times(&scene, 100), [4.5]);
    // Going on with the same tick is not a second time.
    scene.tracks[0] = numbers(Timelapse, Linear, &[(2.0, 40.0), (4.0, 40.0)]);
    assert_eq!(times(&scene, 40), [2.0]);
    scene.tracks.push(numbers(Speed, Hold, &[(0.0, 1.0), (1.0, 0.0)]));
    scene.tracks[0] = numbers(Timelapse, Linear, &[(2.0, 20.0), (4.0, 60.0)]);
    assert_eq!(times(&scene, 20), [1.0]);
    assert_eq!(times(&scene, 60), [4.0]);
    // Skipped by a cut forward.
    scene.tracks[0] = numbers(Timelapse, Linear, &[(2.0, 100.0), (4.0, 200.0)]);
    assert!(times(&scene, 50).is_empty());
}

#[test]
fn what_the_video_covers() {
    let hint = |scene: &Scene| match Frames::new(scene, 60.0) {
        Err(error) => {
            assert_eq!(error.code(), ErrorCode::InvalidArgument);
            error.hint(Language::En)
        }
        Ok(frames) => panic!("{frames:?}"),
    };
    let mut scene = scene(vec![]);
    let both = hint(&scene);
    assert!(both.contains("in_point") && both.contains("out_point") && both.contains("keyframes"), "{both}");
    scene.in_point = Some(2.0);
    assert!(hint(&scene).contains("out_point (end) later than 2"));
    (scene.in_point, scene.out_point) = (None, Some(3.0));
    assert!(hint(&scene).contains("in_point (start) earlier than 3"));

    // One keyframe has no length. Tracks that are off do not count, however far their keyframes go.
    scene.out_point = None;
    scene.tracks = vec![numbers(Fov, Linear, &[(4.0, 70.0)])];
    hint(&scene);
    scene.tracks.push(numbers(Roll, Linear, &[(1.0, 0.0), (9.0, 0.0)]));
    scene.tracks[1].enabled = false;
    hint(&scene);
    scene.tracks[1].enabled = true;
    let frames = Frames::new(&scene, 60.0).unwrap();
    assert_eq!((frames.start, frames.end, frames.count), (1.0, 9.0, 480));
    scene.in_point = Some(8.0);
    assert_eq!(Frames::new(&scene, 29.97).unwrap().count, 30);
    assert!(frames.contains(1.0) && frames.contains(8.999) && !frames.contains(9.0) && !frames.contains(0.9));
    // Shorter than a frame, turned around, and frame rates that make no sense.
    scene.in_point = Some(8.999);
    assert!(hint(&scene).contains("further apart"));
    scene.in_point = Some(10.0);
    hint(&scene);
    for fps in [0.0, -1.0, f64::NAN, f64::INFINITY] {
        assert!(Frames::new(&scene, fps).is_err());
    }
}

#[test]
fn one_source_can_be_shared() {
    let shared: std::sync::Arc<dyn SummarySource> = std::sync::Arc::new(WORLD);
    let scene = scene(vec![follow(ALWAYS, true, [0.0; 3], 0.0, 4.0)]);
    let camera = SceneCamera::new(&scene, shared.clone(), FOV);
    assert_eq!(camera.at(1.0), camera_at(&scene, 1.0, WORLD, FOV));
}
