//! The examples of docs/camera-math.md, worked by hand. Change both together.
#![allow(clippy::unwrap_used)]

mod common;

use common::*;
use teseract_core::Interpolation::{Hermite, Hold, Linear, Smooth};
use teseract_core::*;
use teseract_timeline::*;

#[test]
fn camera_smooth() {
    let list = [
        (0.0, ([0.0, 64.0, 0.0], 350.0, 0.0)),
        (2.0, ([10.0, 64.0, 0.0], 10.0, 20.0)),
        (4.0, ([30.0, 64.0, 0.0], 30.0, 0.0)),
    ];
    let scene = scene(vec![camera(Smooth, &list)]);
    for (t, x, yaw, pitch) in [
        (0.0, 0.0, 350.0, 0.0),
        (1.0, 3.125, 357.5, 10.0),
        (2.0, 10.0, 370.0, 20.0),
        (3.0, 21.875, 382.5, 10.0),
        (4.0, 30.0, 390.0, 0.0),
        (9.0, 30.0, 390.0, 0.0),
    ] {
        let state = look(&scene, t);
        assert_eq!((state.pos, state.yaw, state.pitch), ([x, 64.0, 0.0], yaw, pitch), "{t}");
    }
}

#[test]
fn fov_linear_and_limits() {
    let scene_ = scene(vec![numbers(TrackSettings::Fov, Linear, &[(0.0, 70.0), (4.0, 30.0)])]);
    assert_eq!(look(&scene_, 1.0).fov, 60.0);

    let mut track = numbers(TrackSettings::Fov, Hermite, &[(0.0, 160.0), (2.0, 160.0)]);
    track.keyframes[0].tangent_out = Some(KeyframeValue::Number(80.0));
    track.keyframes[1].tangent_in = Some(KeyframeValue::Number(-80.0));
    // 160 + 2 × (1/8 × 80 + 1/8 × 80) = 200
    assert_eq!(look(&scene(vec![track]), 1.0).fov, 170.0);
    let low = numbers(TrackSettings::Fov, Hold, &[(0.0, -5.0)]);
    assert_eq!(look(&scene(vec![low]), 1.0).fov, 1.0);
}

#[test]
fn hermite_uses_the_given_slopes() {
    let mut track = numbers(TrackSettings::Roll, Hermite, &[(0.0, 0.0), (2.0, 20.0)]);
    track.keyframes[0].tangent_out = Some(KeyframeValue::Number(40.0));
    // 0.5 × 20 + 2 × 1/8 × 40 = 20. The other side is an end of the track, so its slope is 0.
    assert_eq!(look(&scene(vec![track.clone()]), 1.0).roll, 20.0);
    track.keyframes[1].tangent_in = Some(KeyframeValue::Number(-40.0));
    assert_eq!(look(&scene(vec![track.clone()]), 1.0).roll, 30.0);
    // The other ways do not look at the slopes.
    track.keyframes[0].interpolation = Smooth;
    assert_eq!(look(&scene(vec![track]), 1.0).roll, 10.0);
}

#[test]
fn roll_hold_and_near_way() {
    let hold = scene(vec![numbers(TrackSettings::Roll, Hold, &[(0.0, 0.0), (2.0, 15.0)])]);
    assert_eq!(look(&hold, 1.999).roll, 0.0);
    assert_eq!(look(&hold, 2.0).roll, 15.0);
    let near = scene(vec![numbers(TrackSettings::Roll, Linear, &[(0.0, 170.0), (2.0, -170.0)])]);
    assert_eq!(look(&near, 1.0).roll, 180.0);
}

#[test]
fn speed() {
    let list = [(0.0, 1.0), (2.0, 0.0), (4.0, 2.0)];
    let scene_ = scene(vec![numbers(TrackSettings::Speed, Linear, &list)]);
    for (t, tick) in [(0.0, 0.0), (1.0, 15.0), (2.0, 20.0), (3.0, 30.0), (4.0, 60.0), (5.0, 100.0)] {
        assert_eq!(look(&scene_, t).world_tick, tick, "{t}");
    }
}

#[test]
fn speed_that_would_dip_below_zero() {
    let mut track = numbers(TrackSettings::Speed, Hermite, &[(0.0, 1.0), (1.0, 1.0)]);
    track.keyframes[0].tangent_out = Some(KeyframeValue::Number(-8.0));
    track.keyframes[1].tangent_in = Some(KeyframeValue::Number(8.0));
    let scene = scene(vec![track]);
    // 1 - 8s + 8s² is below 0 between 1/2 - √2/4 and 1/2 + √2/4. What is above 0 adds up to (√2 - 1) / 3.
    let half = 20.0 * (2.0_f64.sqrt() - 1.0) / 6.0;
    close(look(&scene, 0.2).world_tick, half);
    close(look(&scene, 0.5).world_tick, half);
    close(look(&scene, 0.8).world_tick, half);
    close(look(&scene, 1.0).world_tick, 2.0 * half);
}

#[test]
fn time_of_day() {
    let list = [(0.0, 18_000.0), (2.0, 30_000.0)];
    let scene_ = scene(vec![numbers(TrackSettings::TimeOfDay, Linear, &list)]);
    assert_eq!(look(&scene_, 0.5).time_of_day, 21_000.0);
    assert_eq!(look(&scene_, 1.0).time_of_day, 0.0);
    assert_eq!(look(&scene_, 2.0).time_of_day, 6000.0);
    // Without a track: the recorded time, here 23990 at tick 0. Tick 10.5 lies between 0 and 1.
    assert_eq!(look(&scene(vec![]), 0.525).time_of_day, 0.5);
    assert_eq!(look(&scene(vec![]), 0.475).time_of_day, 23_999.5);
}

#[test]
fn timelapse() {
    let list = [(2.0, 100.0), (4.0, 180.0)];
    let scene_ = scene(vec![numbers(TrackSettings::Timelapse, Smooth, &list)]);
    for (t, tick) in [(1.0, 20.0), (1.5, 30.0), (2.0, 100.0), (3.0, 140.0), (4.0, 180.0), (5.0, 200.0)] {
        assert_eq!(look(&scene_, t).world_tick, tick, "{t}");
    }
}

#[test]
fn track_entity() {
    // At tick 30 the target stands at [3, 64, 1] and its head points to yaw 90, which is west.
    let mut track = follow(ALWAYS, true, [1.0, 2.0, -3.0], 0.0, 4.0);
    let state = look(&scene(vec![track.clone()]), 1.5);
    close3(state.pos, [6.0, 66.0, 0.0]);
    assert_eq!((state.yaw, state.pitch, state.world_tick), (90.0, 10.0, 30.0));
    for (anchor, y) in [(Anchor::Root, 66.0), (Anchor::Body, 67.0), (Anchor::Head, 67.75)] {
        track.settings = TrackSettings::TrackEntity {
            target_uuid: ALWAYS,
            anchor,
            follow_rotation: true,
            follow_pitch: true,
        };
        assert_eq!(look(&scene(vec![track.clone()]), 1.5).pos[1], y);
    }
    // Without rotation the offset is in world directions, and the camera looks where it would without it.
    let track = follow(ALWAYS, false, [1.0, 2.0, -3.0], 0.0, 4.0);
    let own = camera(Hold, &[(0.0, ([0.0; 3], 45.0, 5.0))]);
    let state = look(&scene(vec![own, track]), 1.5);
    assert_eq!((state.pos, state.yaw, state.pitch), ([4.0, 66.0, -2.0], 45.0, 5.0));
}

#[test]
fn orbit_around_a_place() {
    let value = |()| KeyframeValue::Orbit { radius: 10.0, height: 10.0, degrees_per_second: 90.0 };
    let settings = TrackSettings::Orbit { around: OrbitCenter::Point([0.0, 64.0, 0.0]), start_angle: 0.0 };
    let track = track(settings, keys(Linear, &[(1.0, ()), (5.0, ())], value));
    let scene = scene(vec![track]);
    for (t, pos, yaw) in [
        (1.0, [0.0, 74.0, 10.0], 180.0),
        (2.0, [-10.0, 74.0, 0.0], 270.0),
        (3.0, [0.0, 74.0, -10.0], 360.0),
        (4.0, [10.0, 74.0, 0.0], 450.0),
    ] {
        let state = look(&scene, t);
        assert_eq!((state.pos, state.yaw), (pos, yaw), "{t}");
        close(state.pitch, 45.0);
    }
}

#[test]
fn orbit_around_an_entity() {
    // At tick 20 the target stands at [2, 64, 1]. The middle of its body is at y = 65.
    let state = look(&scene(vec![orbit(OrbitCenter::Entity(ALWAYS), 0.0, 4.0)]), 1.0);
    assert_eq!((state.pos, state.yaw, state.pitch), ([-8.0, 65.0, 1.0], 270.0, 0.0));
}

#[test]
fn camera_shake() {
    let value = |()| KeyframeValue::CameraShake { intensity: 2.0, frequency: 1.0 };
    let track = track(TrackSettings::CameraShake { seed: 7 }, keys(Linear, &[(1.0, ()), (5.0, ())], value));
    let own = camera(Hold, &[(0.0, ([1.0, 2.0, 3.0], 30.0, 10.0))]);
    let scene = scene(vec![own, track]);
    // The turning points for seed 7, from a separate program (rounded).
    for (t, yaw, pitch, roll) in [
        (1.0, 0.0, 0.0, 0.0),
        (1.5, 0.824852168234, 0.049814000705, -0.707614755276),
        (1.75, 0.025082502887, -0.886782887180, -0.751647699471),
        (2.0, -0.774687162460, -0.416020271295, 0.288313376638),
    ] {
        let state = look(&scene, t);
        assert_eq!(state.pos, [1.0, 2.0, 3.0]);
        let near = |a: f64, b: f64| assert!((a - b).abs() < 1e-11, "{t}: {a} is not {b}");
        near(state.yaw, 30.0 + 2.0 * yaw);
        near(state.pitch, 10.0 + 2.0 * pitch);
        near(state.roll, 2.0 * roll);
    }
}

#[test]
fn frames() {
    let mut scene = scene(vec![numbers(TrackSettings::Fov, Linear, &[(1.0, 70.0), (3.0, 30.0)])]);
    let frames = Frames::new(&scene, 60.0).unwrap();
    assert_eq!((frames.start, frames.end, frames.count), (1.0, 3.0, 120));
    assert_eq!((frames.time(0), frames.time(30)), (1.0, 1.5));
    // 0.99 × 10 = 9.9 rounds to 10.
    (scene.in_point, scene.out_point) = (Some(2.0), Some(2.99));
    let frames = Frames::new(&scene, 10.0).unwrap();
    assert_eq!(frames.count, 10);
    assert_eq!(frames.times().last(), Some(2.9));
}

/// Keyframes of `track_entity` at one distance: moment, yaw, pitch and roll.
fn aiming(follow_rotation: bool, follow_pitch: bool, list: [(f64, [f64; 3]); 2]) -> Track {
    let settings = TrackSettings::TrackEntity {
        target_uuid: ALWAYS,
        anchor: Anchor::Head,
        follow_rotation,
        follow_pitch,
    };
    let value = |[yaw, pitch, roll]: [f64; 3]| {
        let offset = [0.0, 0.0, 3.0];
        KeyframeValue::TrackEntity { offset, yaw, pitch, roll }
    };
    track(settings, keys(Linear, &list, value))
}

#[test]
fn track_entity_that_looks_at_the_face() {
    // At tick 30 the target stands at [3, 64, 1] with its eyes at 65.75, looks to yaw 90 and 10 degrees down.
    // Halfway from 170 the near way to -170 is 180, and halfway from 0 to 10 and to 20 is 5 and 10.
    let list = [(0.0, [170.0, 0.0, 0.0]), (3.0, [-170.0, 10.0, 20.0])];
    let state = look(&scene(vec![aiming(true, false, list)]), 1.5);
    close3(state.pos, [0.0, 65.75, 1.0]);
    assert_eq!((state.yaw, state.pitch, state.roll), (270.0, 5.0, 10.0));
    let nodding = look(&scene(vec![aiming(true, true, list)]), 1.5);
    assert_eq!((nodding.pos, nodding.yaw, nodding.pitch, nodding.roll), (state.pos, 270.0, 15.0, 10.0));
    // Added to the direction of the camera track, and to the roll track.
    let own = camera(Hold, &[(0.0, ([0.0; 3], 45.0, 5.0))]);
    let roll = numbers(TrackSettings::Roll, Hold, &[(0.0, 3.0)]);
    for follow_pitch in [true, false] {
        let aside = aiming(false, follow_pitch, list);
        let state = look(&scene(vec![own.clone(), roll.clone(), aside]), 1.5);
        assert_eq!((state.pos, state.yaw, state.pitch, state.roll), ([3.0, 65.75, 4.0], 225.0, 10.0, 13.0));
    }
    // After its last keyframe nothing is left of it.
    let state = look(&scene(vec![own, roll, aiming(true, false, list)]), 3.5);
    assert_eq!((state.yaw, state.pitch, state.roll), (45.0, 5.0, 3.0));
}

/// Two keyframes with these slopes between them.
fn bent(mut track: Track, out: KeyframeValue, into: KeyframeValue) -> Track {
    track.keyframes[0].interpolation = Hermite;
    track.keyframes[0].tangent_out = Some(out);
    track.keyframes[1].tangent_in = Some(into);
    track
}

#[test]
fn fog() {
    let value = |(start, end): (f64, f64)| KeyframeValue::Fog { start, end };
    let slow = track(TrackSettings::Fog, keys(Linear, &[(0.0, (10.0, 60.0)), (4.0, (2.0, 20.0))], value));
    let scene_ = scene(vec![slow]);
    for (t, start, end) in [(0.0, 10.0, 60.0), (1.0, 8.0, 50.0), (4.0, 2.0, 20.0), (9.0, 2.0, 20.0)] {
        assert_eq!(look(&scene_, t).look.fog, Some(Fog { start, end }), "{t}");
    }
    // start: 1 + 2 × (-32) ÷ 8 = -7, end: 9 + 2 × (-64) ÷ 8 = -7.
    let same = track(TrackSettings::Fog, keys(Hermite, &[(0.0, (1.0, 9.0)), (2.0, (1.0, 9.0))], value));
    let low = bent(same, value((-16.0, -32.0)), value((16.0, 32.0)));
    assert_eq!(look(&scene(vec![low]), 1.0).look.fog, Some(Fog { start: 0.0, end: 0.1 }));
}

#[test]
fn colors() {
    let value = |[red, green, blue]: [f64; 3]| KeyframeValue::Color { red, green, blue };
    let sky = keys(Linear, &[(0.0, [0.0, 177.0, 64.0]), (2.0, [255.0, 177.0, 0.0])], value);
    let fog = keys(Smooth, &[(0.0, [100.0, 0.0, 0.0]), (2.0, [200.0, 80.0, 0.0])], value);
    let scene_ = scene(vec![track(TrackSettings::SkyColor, sky), track(TrackSettings::FogColor, fog)]);
    let state = look(&scene_, 0.5).look;
    assert_eq!(state.sky_color, Some(Rgb { red: 63.75, green: 177.0, blue: 48.0 }));
    // 3 × (1/4)² - 2 × (1/4)³ = 0.15625 of the way.
    assert_eq!(state.fog_color, Some(Rgb { red: 115.625, green: 12.5, blue: 0.0 }));
    // 250 + 2 × 40 ÷ 8 = 260 and 5 - 10 = -5.
    let same = track(
        TrackSettings::SkyColor,
        keys(Hermite, &[(0.0, [250.0, 5.0, 9.0]), (2.0, [250.0, 5.0, 9.0])], value),
    );
    let far = bent(same, value([20.0, -20.0, 0.0]), value([-20.0, 20.0, 0.0]));
    let state = look(&scene(vec![far]), 1.0).look;
    assert_eq!(state.sky_color, Some(Rgb { red: 255.0, green: 0.0, blue: 9.0 }));
}

#[test]
fn weather() {
    let value = |(rain, thunder): (f64, f64)| KeyframeValue::Weather { rain, thunder };
    let settings = TrackSettings::Weather { falls: Falls::Snow };
    let list = [(0.0, (0.0, 0.0)), (4.0, (1.0, 0.5))];
    let scene_ = scene(vec![track(settings, keys(Linear, &list, value))]);
    let state = look(&scene_, 3.0).look.weather;
    assert_eq!(state, Some(SkyWeather { rain: 0.75, thunder: 0.375, falls: Falls::Snow }));
    // 1 + 1 × 8 ÷ 8 = 2 and 0 - 1 = -1.
    let same = track(settings, keys(Hermite, &[(0.0, (1.0, 0.0)), (1.0, (1.0, 0.0))], value));
    let far = bent(same, value((4.0, -4.0)), value((-4.0, 4.0)));
    let state = look(&scene(vec![far]), 0.5).look.weather;
    assert_eq!(state, Some(SkyWeather { rain: 1.0, thunder: 0.0, falls: Falls::Snow }));
}

#[test]
fn night_vision() {
    let list = [(1.0, 0.0), (3.0, 1.0)];
    let mut scene_ = scene(vec![numbers(TrackSettings::NightVision, Linear, &list)]);
    for (t, bright) in [(0.0, 0.0), (1.5, 0.25), (3.0, 1.0), (9.0, 1.0)] {
        assert_eq!(look(&scene_, t).look, Look { night_vision: Some(bright), ..Look::default() }, "{t}");
    }
    // The upper one wins, unless it is off or empty.
    scene_.tracks.insert(0, numbers(TrackSettings::NightVision, Hold, &[(0.0, 0.5)]));
    scene_.tracks.insert(0, numbers(TrackSettings::NightVision, Hold, &[]));
    assert_eq!(look(&scene_, 3.0).look.night_vision, Some(0.5));
    scene_.tracks[1].enabled = false;
    assert_eq!(look(&scene_, 3.0).look.night_vision, Some(1.0));
    assert!(look(&scene(vec![]), 3.0).look.is_plain());
}

#[test]
fn looks_do_not_make_a_video_longer() {
    let fov = numbers(TrackSettings::Fov, Linear, &[(1.0, 70.0), (3.0, 30.0)]);
    let light = numbers(TrackSettings::NightVision, Linear, &[(0.0, 0.0), (60.0, 1.0)]);
    let frames = Frames::new(&scene(vec![light.clone(), fov]), 60.0).unwrap();
    assert_eq!((frames.start, frames.end), (1.0, 3.0));
    let error = Frames::new(&scene(vec![light.clone()]), 60.0).unwrap_err();
    assert_eq!(error.code(), ErrorCode::InvalidArgument);
    let chosen = Scene { in_point: Some(2.0), out_point: Some(4.0), ..scene(vec![light]) };
    assert_eq!(Frames::new(&chosen, 60.0).unwrap().count, 120);
}

fn eased(mut track: Track, eases: &[Ease]) -> Track {
    track.keyframes.iter_mut().zip(eases).for_each(|(k, ease)| k.ease = *ease);
    track
}

fn slopes(mut track: Track, out: f64, into: f64) -> Track {
    track.keyframes[0].tangent_out = Some(KeyframeValue::Number(out));
    track.keyframes[1].tangent_in = Some(KeyframeValue::Number(into));
    track
}

const NONE: Ease = Ease { reach_in: None, reach_out: None, pace_in: None, pace_out: None };
/// The handle on departure reaches two thirds of the way. Time is then 2p - 2p² + p³, and at p = 1/2 it is 5/8.
const LONG: Ease = Ease { reach_out: Some(2.0 / 3.0), ..NONE };

#[test]
fn a_handle_that_reaches_farther() {
    let roll =
        |out, into| slopes(numbers(TrackSettings::Roll, Hermite, &[(0.0, 0.0), (8.0, 80.0)]), out, into);
    close(look(&scene(vec![eased(roll(0.0, 0.0), &[LONG])]), 5.0).roll, 40.0);
    // The handle ends 16/3 seconds later and 15 × 16/3 = 80 degrees higher: 3/8 × 80 + 3/8 × 80 + 1/8 × 80.
    close(look(&scene(vec![eased(roll(15.0, 0.0), &[LONG])]), 5.0).roll, 70.0);
    // Both handles as long as the stretch: 3p - 6p² + 4p³, at p = 1/4 it is 7/16.
    let all = [Ease { reach_out: Some(1.0), ..NONE }, Ease { reach_in: Some(1.0), ..NONE }];
    close(look(&scene(vec![eased(roll(0.0, 0.0), &all)]), 3.5).roll, 12.5);
    // Longer ones would turn time back. 1.2 + 1.2 - 1.2 is 1.2 times too much, so both count as 1.
    let more = [Ease { reach_out: Some(1.2), ..NONE }, Ease { reach_in: Some(1.2), ..NONE }];
    close(look(&scene(vec![eased(roll(0.0, 0.0), &more)]), 3.5).roll, 12.5);
    // A third is what a handle has without a number.
    let third = [Ease { reach_out: Some(1.0 / 3.0), ..NONE }];
    let (a, b) = (scene(vec![eased(roll(9.0, -4.0), &third)]), scene(vec![roll(9.0, -4.0)]));
    (0..=80).map(|i| f64::from(i) / 10.0).for_each(|t| close(look(&a, t).roll, look(&b, t).roll));
}

#[test]
fn speed_with_a_long_handle() {
    let speed = slopes(numbers(TrackSettings::Speed, Hermite, &[(0.0, 0.0), (8.0, 1.0)]), 0.0, 0.0);
    let scene = scene(vec![eased(speed, &[LONG])]);
    // 8 × the integral of (3p² - 2p³) (2 - 4p + 3p²): 8 × 0.090625 up to p = 1/2, 8 × 0.4 in all.
    close(look(&scene, 5.0).world_tick, 14.5);
    close(look(&scene, 8.0).world_tick, 64.0);
    let camera = SceneCamera::new(&scene, WORLD, FOV);
    close(camera.times_of_tick(64)[0], 8.0);
}

#[test]
fn a_camera_with_a_speed_of_its_own() {
    let even = [Ease { pace_out: Some(1.0), ..NONE }, Ease { pace_in: Some(1.0), ..NONE }];
    let gentle = [Ease { pace_out: Some(0.0), ..LONG }, Ease { pace_in: Some(0.0), ..NONE }];
    let ride = |way| camera(way, &[(0.0, ([0.0; 3], 0.0, 0.0)), (8.0, ([16.0, 0.0, 0.0], 80.0, 0.0))]);
    // Smooth by itself: 16 × (3/16 - 2/64) after a quarter of the time. Even: a quarter of the way, and of the turn.
    assert_eq!(look(&scene(vec![ride(Smooth)]), 2.0).pos[0], 2.5);
    let state = look(&scene(vec![eased(ride(Smooth), &even)]), 2.0);
    close3(state.pos, [4.0, 0.0, 0.0]);
    close(state.yaw, 20.0);
    // A long gentle start: half of the way after 5/8 of the time.
    let state = look(&scene(vec![eased(ride(Linear), &gentle)]), 5.0);
    close3(state.pos, [8.0, 0.0, 0.0]);
    close(state.yaw, 40.0);

    // Over a hill that is the same on both sides. The top is in the middle of the way, whatever the speed.
    let slope = |up| Some(KeyframeValue::Camera { pos: [4.0, up, 0.0], yaw: 0.0, pitch: 0.0 });
    let mut hill = camera(Hermite, &[(0.0, ([0.0; 3], 0.0, 0.0)), (2.0, ([8.0, 0.0, 0.0], 0.0, 0.0))]);
    (hill.keyframes[0].tangent_out, hill.keyframes[1].tangent_in) = (slope(8.0), slope(-8.0));
    close3(look(&scene(vec![hill.clone()]), 1.0).pos, [4.0, 4.0, 0.0]);
    close3(look(&scene(vec![eased(hill.clone(), &even)]), 1.0).pos, [4.0, 4.0, 0.0]);
    close3(look(&scene(vec![eased(hill, &gentle)]), 1.25).pos, [4.0, 4.0, 0.0]);

    // A camera that stays in its place counts how far it turns.
    let pan = camera(Smooth, &[(0.0, ([1.0; 3], 0.0, 0.0)), (2.0, ([1.0; 3], 90.0, 0.0))]);
    close(look(&scene(vec![eased(pan, &even)]), 0.5).yaw, 22.5);
}

#[test]
fn a_graph_of_the_same() {
    let gentle = [Ease { pace_out: Some(0.0), ..LONG }, Ease { pace_in: Some(0.0), ..NONE }];
    let ride = camera(Linear, &[(0.0, ([0.0; 3], 0.0, 0.0)), (8.0, ([16.0, 0.0, 0.0], 0.0, 0.0))]);
    let ride = eased(ride, &gentle);
    let (id, ends) = (ride.id, (ride.keyframes[0].id, ride.keyframes[1].id));
    let picked = [ends.0, ends.1];
    let (graph, shape) = track_graph(&scene(vec![ride]), id, ends, &picked, vec![], 8).unwrap();
    let one = &graph.stretches[0];
    assert_eq!((graph.stretches.len(), one.points.len(), one.unit), (1, 9, Some(GraphUnit::Blocks)));
    close(one.average.unwrap(), 2.0);
    // In the middle of the way: 3/2 as much way as at an even speed, in 3/4 of the time.
    let middle = &one.points[5];
    close(middle.t, 5.0);
    close(middle.values[0], 8.0);
    close(middle.speed.unwrap(), 4.0);
    close(one.points[0].speed.unwrap(), 0.0);
    let (leaves, arrives) = (one.leaves.as_ref().unwrap(), one.arrives.as_ref().unwrap());
    assert_eq!((leaves.reach, leaves.pace), (2.0 / 3.0, Some(0.0)));
    assert_eq!((arrives.reach, arrives.pace), (1.0 / 3.0, Some(0.0)));
    close(leaves.slopes[0], 2.0);
    // Gentle on both sides, but with a longer handle than the ready-made shape has.
    assert_eq!(shape, None);
}

/// Straight on to x 8 in 4 seconds and to x 24 in 4 more: 2 and then 4 blocks per second.
fn two_stretches(middle: Ease) -> Track {
    let at = |x| ([x, 0.0, 0.0], 0.0, 0.0);
    eased(camera(Linear, &[(0.0, at(0.0)), (4.0, at(8.0)), (8.0, at(24.0))]), &[NONE, middle, NONE])
}

#[test]
fn a_side_that_nobody_chose_goes_on_as_fast_as_the_other() {
    let joint = |track: &Track| {
        let ids: Vec<_> = track.keyframes.iter().map(|k| k.id).collect();
        let ends = (ids[0], ids[2]);
        let (graph, _) = track_graph(&scene(vec![track.clone()]), track.id, ends, &[], vec![], 4).unwrap();
        [&graph.stretches[0].points[4], &graph.stretches[1].points[0]].map(|point| point.speed.unwrap())
    };
    // Nobody has chosen anything: the old way, with its jump from 2 to 4.
    assert_eq!(joint(&two_stretches(NONE)), [2.0, 4.0]);
    // It arrives at 3/2 of 2 blocks per second, so it leaves with 3, which is 3/4 of the average of the second stretch.
    let [arrives, leaves] = joint(&two_stretches(Ease { pace_in: Some(1.5), ..NONE }));
    close(arrives, 3.0);
    close(leaves, 3.0);
    // The same the other way round: half of 4.
    let [arrives, leaves] = joint(&two_stretches(Ease { pace_out: Some(0.5), ..NONE }));
    close(arrives, 2.0);
    close(leaves, 2.0);
    // Only the reach was chosen, on both sides: in the middle between 2 and 4.
    let [arrives, leaves] = joint(&two_stretches(Ease { reach_in: Some(0.5), reach_out: Some(0.2), ..NONE }));
    close(arrives, 3.0);
    close(leaves, 3.0);
    // Only on one side: the other stretch goes as it did, and this one joins in with its 4.
    let [arrives, leaves] = joint(&two_stretches(Ease { reach_in: Some(0.5), ..NONE }));
    close(arrives, 4.0);
    close(leaves, 4.0);
    // The first stretch takes 2 seconds more, so its average is 4/3 instead of 2, and both sides follow.
    let mut later = two_stretches(Ease { pace_in: Some(1.5), ..NONE });
    later.keyframes[1].t = 6.0;
    let [arrives, leaves] = joint(&later);
    close(arrives, 2.0);
    close(leaves, 2.0);
}

#[test]
fn a_camera_that_nearly_stands_while_it_turns() {
    // It drifts by 0.05 blocks, mostly at the beginning, and turns by 90 degrees, which counts as half a block.
    let ends = |x, yaw| ([x, 0.0, 0.0], yaw, 0.0);
    let mut track = camera(Hermite, &[(0.0, ends(0.0, 0.0)), (2.0, ends(0.05, 90.0))]);
    track.keyframes[0].tangent_out =
        Some(KeyframeValue::Camera { pos: [0.1, 0.0, 0.0], yaw: 0.0, pitch: 0.0 });
    let even = [Ease { pace_out: Some(1.0), ..NONE }, Ease { pace_in: Some(1.0), ..NONE }];
    let scene = scene(vec![eased(track, &even)]);
    // The turn is even but for what the drift takes away. By the drift alone it would be at 7 degrees after half of the
    // time, and turn the rest at the very end.
    let turned: Vec<f64> = (0..=20).map(|i| look(&scene, f64::from(i) / 10.0).yaw).collect();
    assert!((turned[10] - 45.0).abs() < 3.0, "{turned:?}");
    assert!(turned.windows(2).all(|pair| pair[1] - pair[0] < 5.5), "{turned:?}");
}
