//! Thousands of random scenes against rules that must always hold, and against a slow calculation.
#![allow(clippy::unwrap_used, clippy::panic)]

mod common;

use common::*;
use proptest::collection::vec;
use proptest::prelude::*;
use proptest::sample::select;
use teseract_core::*;
use teseract_timeline::*;

/// Moments with many small ties (quarters of a second) as well as any others.
fn moment() -> impl Strategy<Value = f64> {
    prop_oneof![(0_u32..60).prop_map(|n| f64::from(n) / 4.0), 0.0..15.0]
}

fn way() -> impl Strategy<Value = Interpolation> {
    select(Interpolation::ALL)
}

type Numbers = fn(&[f64]) -> KeyframeValue;

/// 0 to 5 keyframes in order, never two at the same moment. Values are drawn from `low..high`, with many at
/// `low` itself, and slopes from a wide range.
fn keyframes(
    low: f64,
    high: f64,
    count: impl Into<proptest::collection::SizeRange>,
    value: Numbers,
) -> impl Strategy<Value = Vec<Keyframe>> {
    let one = || vec(prop_oneof![1 => Just(low), 3 => low..high], 5).prop_map(move |n| value(&n));
    let slope = || proptest::option::of(vec(-30.0..30.0, 5).prop_map(move |n| value(&n)));
    // With both handles as long as the stretch the curve is upright for a moment, and there no digit is certain.
    let reach = || proptest::option::weighted(0.3, 0.05_f64..0.95);
    vec((moment(), one(), way(), slope(), slope(), reach(), reach()), count).prop_map(|list| {
        let mut keyframes: Vec<Keyframe> = list
            .into_iter()
            .map(|(t, value, interpolation, tangent_in, tangent_out, reach_in, reach_out)| Keyframe {
                id: KeyframeId::random(),
                t,
                value,
                interpolation,
                tangent_in,
                tangent_out,
                ease: Ease { reach_in, reach_out, ..Ease::default() },
            })
            .collect();
        keyframes.sort_by(|a, b| a.t.total_cmp(&b.t));
        keyframes.dedup_by(|a, b| a.t - b.t < 0.01);
        keyframes
    })
}

fn with(
    settings: impl Strategy<Value = TrackSettings> + 'static,
    keyframes: impl Strategy<Value = Vec<Keyframe>> + 'static,
) -> BoxedStrategy<Track> {
    let pace = || proptest::option::weighted(0.4, prop_oneof![Just(0.0), 0.0_f64..3.0]);
    (settings, keyframes, prop::bool::weighted(0.9), vec((pace(), pace()), 8))
        .prop_map(|(settings, mut keyframes, enabled, paces)| {
            if settings.kind().has_path() {
                for (k, (pace_in, pace_out)) in keyframes.iter_mut().zip(paces) {
                    k.ease = Ease { pace_in, pace_out, ..k.ease };
                }
            }
            Track { enabled, ..track(settings, keyframes) }
        })
        .boxed()
}

const NUMBER: Numbers = |n| KeyframeValue::Number(n[0]);

fn speed_track() -> BoxedStrategy<Track> {
    with(Just(TrackSettings::Speed), keyframes(0.0, 4.0, 0..6, NUMBER))
}

fn lapse_track() -> BoxedStrategy<Track> {
    let forward = keyframes(0.0, 400.0, 0..3, NUMBER).prop_map(|mut keyframes| {
        if let [KeyframeValue::Number(a), KeyframeValue::Number(b)] =
            keyframes.iter().map(|k| k.value).collect::<Vec<_>>()[..]
        {
            keyframes[0].value = KeyframeValue::Number(a.min(b));
            keyframes[1].value = KeyframeValue::Number(a.max(b));
        }
        keyframes
    });
    with(Just(TrackSettings::Timelapse), forward)
}

fn entity() -> impl Strategy<Value = Uuid> {
    select(vec![ALWAYS, GUEST, TWICE, NOBODY])
}

fn any_track() -> impl Strategy<Value = Track> {
    let place: Numbers = |n| KeyframeValue::Camera { pos: [n[0], n[1], n[2]], yaw: n[3], pitch: n[4] };
    let offset: Numbers =
        |n| KeyframeValue::TrackEntity { offset: [n[0], n[1], n[2]], yaw: n[3], pitch: n[4], roll: n[0] };
    let fog: Numbers = |n| KeyframeValue::Fog { start: n[0].min(n[1]), end: n[0].max(n[1]) + 1.0 };
    let color: Numbers = |n| KeyframeValue::Color { red: n[0], green: n[1], blue: n[2] };
    let weather: Numbers = |n| KeyframeValue::Weather { rain: n[0], thunder: n[1] };
    let circle: Numbers = |n| KeyframeValue::Orbit { radius: n[0], height: n[1], degrees_per_second: n[2] };
    let shaking: Numbers = |n| KeyframeValue::CameraShake { intensity: n[0], frequency: n[1] };
    let follow = (entity(), select(Anchor::ALL), any::<bool>(), any::<bool>());
    let follow = follow.prop_map(|(target_uuid, anchor, follow_rotation, follow_pitch)| {
        TrackSettings::TrackEntity { target_uuid, anchor, follow_rotation, follow_pitch }
    });
    let around =
        prop_oneof![entity().prop_map(OrbitCenter::Entity), Just(OrbitCenter::Point([1.0, 2.0, 3.0])),];
    let orbit = (around, -400.0..400.0)
        .prop_map(|(around, start_angle)| TrackSettings::Orbit { around, start_angle });
    prop_oneof![
        with(Just(TrackSettings::Camera), keyframes(-400.0, 400.0, 0..6, place)),
        with(Just(TrackSettings::Fov), keyframes(1.0, 170.0, 0..6, NUMBER)),
        with(Just(TrackSettings::Roll), keyframes(-400.0, 400.0, 0..6, NUMBER)),
        with(Just(TrackSettings::TimeOfDay), keyframes(0.0, 48_000.0, 0..6, NUMBER)),
        speed_track(),
        lapse_track(),
        lapse_track(),
        with(follow, keyframes(-5.0, 5.0, 0..6, offset)),
        with(orbit, keyframes(-90.0, 90.0, 0..6, circle)),
        with(
            any::<u32>().prop_map(|seed| TrackSettings::CameraShake { seed }),
            keyframes(0.0, 5.0, 0..6, shaking)
        ),
        with(Just(TrackSettings::Fog), keyframes(0.0, 300.0, 0..6, fog)),
        with(Just(TrackSettings::FogColor), keyframes(0.0, 255.0, 0..6, color)),
        with(Just(TrackSettings::SkyColor), keyframes(0.0, 255.0, 0..6, color)),
        with(
            select(Falls::ALL).prop_map(|falls| TrackSettings::Weather { falls }),
            keyframes(0.0, 1.0, 0..6, weather)
        ),
        with(Just(TrackSettings::NightVision), keyframes(0.0, 1.0, 0..6, NUMBER)),
    ]
}

fn any_scene() -> impl Strategy<Value = Scene> {
    (vec(any_track(), 0..9), prop_oneof![Just(0), 0_u64..300])
        .prop_map(|(tracks, start_tick)| Scene { start_tick, ..scene(tracks) })
}

/// Recordings of no, one, few and many ticks.
fn any_world() -> impl Strategy<Value = World> {
    prop_oneof![Just(0), Just(1), 2_u64..150, Just(1000)].prop_map(|ticks| World { ticks })
}

/// The interesting moments of a scene: all keyframes, and a little before and after them.
fn moments(scene: &Scene) -> Vec<f64> {
    let keyframes = scene.tracks.iter().flat_map(|t| &t.keyframes);
    keyframes.flat_map(|k| [k.t, k.t - 1e-6, k.t + 1e-6]).chain([0.0, 100.0]).collect()
}

proptest! {
    #![proptest_config(cases(4000))]

    /// Every answer is a usable camera, and asking in order, backwards or one at a time gives the same bits.
    #[test]
    fn answers_are_sound_and_do_not_depend_on_the_order(
        scene in any_scene(),
        world in any_world(),
        more in vec(moment(), 0..20),
    ) {
        let mut times = moments(&scene);
        times.extend(more);
        times.sort_by(f64::total_cmp);
        let camera = SceneCamera::new(&scene, world, FOV);
        let in_order: Vec<_> = times.iter().map(|t| camera.at(*t)).collect();
        for (t, state) in times.iter().zip(&in_order).rev() {
            prop_assert_eq!(bits(&camera.at(*t)), bits(state));
            prop_assert_eq!(bits(&camera_at(&scene, *t, world, FOV)), bits(state));

            let CameraState { pos, yaw, pitch, roll, fov, world_tick, time_of_day, .. } = state;
            prop_assert!(pos.iter().chain([yaw, pitch, roll]).all(|n| n.is_finite()), "{state:?}");
            prop_assert!((1.0..=170.0).contains(fov));
            prop_assert!((0.0..=world.ticks as f64).contains(world_tick));
            prop_assert!((0.0..24_000.0).contains(time_of_day));
            let Look { fog, fog_color, sky_color, weather, night_vision } = state.look;
            if let Some(fog) = fog {
                prop_assert!(0.0 <= fog.start && fog.start < fog.end && fog.end <= 4096.0, "{fog:?}");
            }
            for color in [fog_color, sky_color].into_iter().flatten() {
                let all = [color.red, color.green, color.blue];
                prop_assert!(all.iter().all(|n| (0.0..=255.0).contains(n)), "{color:?}");
            }
            let shares = weather.iter().flat_map(|w| [w.rain, w.thunder]).chain(night_vision);
            prop_assert!(shares.into_iter().all(|n| (0.0..=1.0).contains(&n)), "{state:?}");
        }
    }

    /// Between two cuts the world never runs backwards.
    #[test]
    fn the_world_runs_forward(scene in any_scene(), world in any_world()) {
        let camera = SceneCamera::new(&scene, world, FOV);
        let mut cuts: Vec<f64> = scene.tracks.iter()
            .filter(|t| t.kind() == TrackKind::Timelapse)
            .flat_map(|t| &t.keyframes)
            .map(|k| k.t)
            .chain([0.0, 20.0])
            .collect();
        cuts.sort_by(f64::total_cmp);
        for pair in cuts.windows(2).filter(|p| p[1] - p[0] > 1e-6) {
            let step = (pair[1] - pair[0] - 2e-7) / 50.0;
            let ticks: Vec<f64> =
                (0..=50).map(|i| camera.at(pair[0] + 1e-7 + step * f64::from(i)).world_tick).collect();
            prop_assert!(ticks.windows(2).all(|t| t[0] <= t[1] + 1e-9), "{ticks:?}");
        }
    }

    /// The answer for a tick is where that tick is on screen, and nothing is left out.
    #[test]
    fn ticks_are_found_on_the_timeline(scene in any_scene(), world in any_world(), tick in 0_u64..400, t in moment()) {
        let camera = SceneCamera::new(&scene, world, FOV);
        let times = camera.times_of_tick(tick);
        prop_assert!(times.windows(2).all(|t| t[0] < t[1]), "{times:?}");
        for t in &times {
            // Right after a timelapse that hid it, the tick is on screen only just after the moment.
            let near = [*t, t + 1e-7].map(|t| (camera.at(t).world_tick - tick as f64).abs());
            prop_assert!(near[0].min(near[1]) < 1e-4, "{t}: {near:?}");
        }
        // The other way: a whole tick that is on screen at t arrived at some moment up to t.
        let shown = camera.at(t).world_tick;
        if shown.fract() == 0.0 {
            let times = camera.times_of_tick(shown as u64);
            prop_assert!(times.iter().any(|first| *first <= t + 1e-6), "{shown} at {t}: {times:?}");
        }
        // The world passed every whole tick between two moments without a cut.
        let (before, after) = (camera.at(t).world_tick, camera.at(t + 0.2).world_tick);
        let cut = scene.tracks.iter().filter(|x| x.kind() == TrackKind::Timelapse).flat_map(|x| &x.keyframes)
            .any(|k| t - 1e-6 <= k.t && k.t <= t + 0.2 + 1e-6);
        let passed = before.floor() + 1.0;
        if !cut && passed < after - 1e-4 {
            let times = camera.times_of_tick(passed as u64);
            prop_assert!(times.iter().any(|x| t <= x + 1e-6 && *x <= t + 0.2), "{passed} after {t}: {times:?}");
        }
    }

    /// The stretches for the editor say the same as the camera itself.
    #[test]
    fn missing_targets_match_the_warnings(scene in any_scene(), world in any_world(), t in moment()) {
        let camera = SceneCamera::new(&scene, world, FOV);
        let stretches = camera.missing_targets();
        prop_assert!(stretches.iter().all(|m| m.from < m.to));
        // At the very edge of a stretch either answer is fine.
        let edge = |m: &MissingTarget| (m.from - t).abs() < 1e-4 || (m.to - t).abs() < 1e-4;
        let ranges = scene.tracks.iter().filter(|x| x.keyframes.len() > 1);
        let at_end = |x: &Track| {
            (x.keyframes[0].t - t).abs() < 1e-4 || (x.keyframes[x.keyframes.len() - 1].t - t).abs() < 1e-4
        };
        if !stretches.iter().any(edge) && !ranges.into_iter().any(at_end) {
            let here = stretches.iter().filter(|m| m.from < t && t < m.to);
            let expected: Vec<_> = here.map(|m| CameraWarning { track_id: m.track_id, kind: m.kind }).collect();
            prop_assert_eq!(camera.at(t).warnings, expected);
        }
    }

    /// Curves against the slow calculation, for every way of joining keyframes.
    #[test]
    fn curves_match_the_slow_calculation(track in any_track(), t in moment()) {
        let mut track = track;
        if track.kind().has_path() {
            // Their speed has a test of its own.
            track.keyframes.iter_mut().for_each(|k| k.ease = Ease::default());
        }
        let only = scene(vec![Track { enabled: true, ..track.clone() }]);
        let state = look(&only, t);
        if track.keyframes.is_empty() {
            return Ok(());
        }
        let slow = |pick, angle| slow_value(&track, pick, angle, t);
        let near = |a: f64, b: f64| (a - b).abs() < 1e-8 * b.abs().max(1.0);
        match track.kind() {
            TrackKind::Camera => {
                type Pick = fn(&KeyframeValue) -> f64;
                const PICKS: [Pick; 5] = [
                    |v| if let KeyframeValue::Camera { pos, .. } = v { pos[0] } else { f64::NAN },
                    |v| if let KeyframeValue::Camera { pos, .. } = v { pos[1] } else { f64::NAN },
                    |v| if let KeyframeValue::Camera { pos, .. } = v { pos[2] } else { f64::NAN },
                    |v| if let KeyframeValue::Camera { yaw, .. } = v { *yaw } else { f64::NAN },
                    |v| if let KeyframeValue::Camera { pitch, .. } = v { *pitch } else { f64::NAN },
                ];
                let [x, y, z] = state.pos;
                for (i, got) in [x, y, z, state.yaw, state.pitch].into_iter().enumerate() {
                    let want = slow(PICKS[i], i == 3);
                    prop_assert!(near(got, want), "number {i}: {got} is not {want}");
                }
            }
            TrackKind::Fov => prop_assert!(near(state.fov, slow(number, false).clamp(1.0, 170.0))),
            TrackKind::Roll => prop_assert!(near(state.roll, slow(number, true))),
            TrackKind::TimeOfDay => {
                let off = (state.time_of_day - slow(number, false)) / 24_000.0;
                prop_assert!((off - off.round()).abs() < 1e-9);
            }
            kind if kind.is_look() => {
                let (least, most) = kind.limits().unwrap();
                let slow: Vec<f64> = numbers_of(&track.keyframes[0].value).iter().enumerate()
                    .map(|(i, _)| slow(NTH[i], false).clamp(least, most)).collect();
                let got = look_numbers(&state.look);
                prop_assert_eq!(got.len(), slow.len());
                // Fog keeps its end behind its start.
                let apart = kind != TrackKind::Fog || slow[1] - slow[0] > 0.1;
                prop_assert!(!apart || got.iter().zip(&slow).all(|(a, b)| near(*a, *b)), "{got:?}, not {slow:?}");
            }
            _ => {}
        }
    }
}

proptest! {
    #![proptest_config(cases(1000))]

    /// The recording tick against adding up `speed` in very small steps, with every kind of curve, dips below 0
    /// and a timelapse on the way.
    #[test]
    fn speed_matches_stepping(speed in speed_track(), lapse in lapse_track(), t in moment()) {
        let speed = Track { enabled: true, ..speed };
        prop_assume!(!speed.keyframes.is_empty());
        let (mut from, mut tick) = (0.0, 7.0);
        if let ([a, b], true) = (&lapse.keyframes[..], lapse.enabled) {
            prop_assume!(!(a.t <= t && t <= b.t));
            if b.t < t {
                (from, tick) = (b.t, number(&b.value));
            }
        }
        let sum = slow_integral(&speed, from, t, |t| slow_value(&speed, number, false, t).max(0.0));
        let scene = Scene { start_tick: 7, ..scene(vec![lapse, speed]) };
        let got = camera_at(&scene, t, World { ticks: 1_000_000 }, FOV).world_tick;
        let want = tick + 20.0 * sum;
        prop_assert!((got - want).abs() < 1e-5 * want.max(100.0), "{got} is not {want}");
    }

    /// The angle of an orbit the same way. It may turn both ways, so nothing is cut off at 0.
    #[test]
    fn orbits_match_stepping(
        keyframes in keyframes(-90.0, 90.0, 2..6, |n| KeyframeValue::Orbit {
            radius: 1.0, height: 0.0, degrees_per_second: n[0],
        }),
        t in moment(),
    ) {
        prop_assume!(keyframes.len() > 1);
        let (first, last) = (keyframes[0].t, keyframes[keyframes.len() - 1].t);
        prop_assume!(first <= t && t <= last);
        let settings = TrackSettings::Orbit { around: OrbitCenter::Point([0.0; 3]), start_angle: 15.0 };
        let mut track = track(settings, keyframes);
        // Slopes made for this shape also carry a radius.
        for k in &mut track.keyframes {
            for slope in [&mut k.tangent_in, &mut k.tangent_out].into_iter().flatten() {
                if let KeyframeValue::Orbit { radius, .. } = slope { *radius = 0.0; }
            }
        }
        let turn = |v: &KeyframeValue| match v {
            KeyframeValue::Orbit { degrees_per_second, .. } => *degrees_per_second,
            _ => f64::NAN,
        };
        let want = 195.0 + slow_integral(&track, first, t, |t| slow_value(&track, turn, false, t));
        let got = look(&scene(vec![track]), t).yaw;
        prop_assert!((got - want).abs() < 1e-5 * want.abs().max(100.0), "{got} is not {want}");
    }
}

type Pick = fn(&KeyframeValue) -> f64;
const VIEW: [Pick; 5] = [
    |v| if let KeyframeValue::Camera { pos, .. } = v { pos[0] } else { f64::NAN },
    |v| if let KeyframeValue::Camera { pos, .. } = v { pos[1] } else { f64::NAN },
    |v| if let KeyframeValue::Camera { pos, .. } = v { pos[2] } else { f64::NAN },
    |v| if let KeyframeValue::Camera { yaw, .. } = v { *yaw } else { f64::NAN },
    |v| if let KeyframeValue::Camera { pitch, .. } = v { *pitch } else { f64::NAN },
];

proptest! {
    #![proptest_config(cases(300))]

    /// A camera with a speed of its own goes the way it went without, and is on it where a walk in very small steps says.
    #[test]
    fn a_chosen_speed_keeps_the_path(
        list in vec((-50.0..50.0, -20.0..20.0, -50.0..50.0, -400.0..400.0, -90.0..90.0), 2..5),
        ways in vec((way(), proptest::option::of(vec(-30.0..30.0, 5)), proptest::option::of(vec(-30.0..30.0, 5))), 5),
        paces in vec((0.0_f64..3.0, proptest::option::of(0.05_f64..1.0)), 10),
        moments in vec(0.0_f64..1.0, 1..6),
    ) {
        const STEPS: usize = 4000;
        let view = |n: &[f64]| KeyframeValue::Camera { pos: [n[0], n[1], n[2]], yaw: n[3], pitch: n[4] };
        let keys = list.iter().enumerate().map(|(i, &(x, y, z, yaw, pitch))| Keyframe {
            id: KeyframeId::random(),
            t: 2.5 * i as f64,
            value: view(&[x, y, z, yaw, pitch]),
            interpolation: ways[i].0,
            tangent_in: ways[i].1.as_deref().map(view),
            tangent_out: ways[i].2.as_deref().map(view),
            ease: Ease {
                pace_in: Some(paces[2 * i].0), reach_in: paces[2 * i].1,
                pace_out: Some(paces[2 * i + 1].0), reach_out: paces[2 * i + 1].1,
            },
        });
        let camera = track(TrackSettings::Camera, keys.collect());
        let scene_ = scene(vec![camera.clone()]);
        for (i, part) in (0..list.len() - 1).flat_map(|i| moments.iter().map(move |part| (i, *part))) {
            let (a, b) = (&camera.keyframes[i], &camera.keyframes[i + 1]);
            let at = |s: f64| VIEW.iter().enumerate().map(|(n, pick)| slow_value(&camera, *pick, n == 3, a.t + 2.5 * s)).collect::<Vec<_>>();
            let steps: Vec<Vec<f64>> = (0..=STEPS).map(|n| at(n as f64 / STEPS as f64 * (1.0 - 1e-12))).collect();
            let far = |a: &[f64], b: &[f64]| {
                let turn = |n: usize| if n < 3 { 1.0 } else { 1.0 / 180.0 };
                (0..5).map(|n| ((a[n] - b[n]) * turn(n)).powi(2)).sum::<f64>().sqrt()
            };
            let mut sums = vec![0.0];
            for pair in steps.windows(2) {
                sums.push(sums[sums.len() - 1] + far(&pair[0], &pair[1]));
            }
            let all = sums[STEPS];
            prop_assume!(a.interpolation == Interpolation::Hold || all > 0.1);
            let want = if a.interpolation == Interpolation::Hold {
                at(part)
            } else {
                let (r0, r1) = slow_reaches(a.ease.reach_out, b.ease.reach_in);
                let (y0, y1) = (a.ease.pace_out.unwrap() * r0, b.ease.pace_in.unwrap() * r1);
                // Handles that lead farther than the way goes get shorter, in time as well.
                let (short, _) = slow_reaches(Some(y0), Some(y1));
                let by = if y0 > 0.0 { short / y0 } else { (1.0 / y1).min(1.0) };
                let p = slow_rise(r0 * by, 1.0 - r1 * by, part);
                let gone = slow_bezier(y0 * by, 1.0 - y1 * by, p) * all;
                steps[sums.partition_point(|sum| *sum < gone).min(STEPS)].clone()
            };
            let got = look(&scene_, a.t + 2.5 * part);
            let [x, y, z] = got.pos;
            let got_ = [x, y, z, got.yaw, got.pitch];
            // As near as one step, and the steps are longest where the camera is fastest.
            let longest = steps.windows(2).map(|p| far(&p[0], &p[1])).fold(0.0, f64::max);
            prop_assert!(far(&got_, &want) <= 8.0 * longest + 1e-3 * all + 1e-9, "{part} of {i}: {got:?}, not {want:?}");
        }
    }
}

proptest! {
    #![proptest_config(cases(2000))]

    /// At a keyframe where at most one side was chosen the camera does not jerk, also after a keyframe was moved, and
    /// after one more was put on the track.
    #[test]
    fn a_joint_has_one_speed(
        list in vec((-50.0..50.0, -20.0..20.0, -50.0..50.0, -200.0..200.0, -90.0..90.0), 3..6),
        chosen in vec((0..3, 0.0_f64..3.0, proptest::option::weighted(0.3, 0.05_f64..0.95)), 6),
        (which, by) in (any::<prop::sample::Index>(), -0.9_f64..0.9),
        more in proptest::option::of((any::<prop::sample::Index>(), 0.1_f64..0.9)),
    ) {
        let list: Vec<_> = list.iter().enumerate()
            .map(|(i, &(x, y, z, yaw, pitch))| (2.0 * i as f64, ([x, y, z], yaw, pitch))).collect();
        let mut flown = camera(Interpolation::Smooth, &list);
        for (k, &(side, pace, reach)) in flown.keyframes.iter_mut().zip(&chosen) {
            k.ease = match side {
                0 => Ease { pace_in: Some(pace), reach_out: reach, ..Ease::default() },
                1 => Ease { pace_out: Some(pace), reach_out: reach, ..Ease::default() },
                _ => Ease { reach_in: reach, ..Ease::default() },
            };
        }
        let id = flown.id;
        let mut scene_ = scene(vec![flown]);
        if let Some((gap, part)) = more {
            let t = 2.0 * (gap.index(list.len() - 1) as f64 + part);
            by_hand(&mut scene_).keyframe_add(id, t, KeyframeId::random()).unwrap();
        }
        let track = &mut scene_.tracks[0];
        let i = which.index(track.keyframes.len());
        track.keyframes[i].t += by * 0.2 + 0.2;
        // One that passes another brings along what was chosen for its other side.
        prop_assume!(track.keyframes.windows(2).all(|k| k[1].t - k[0].t > 0.01));
        let ends = (track.keyframes[0].id, track.keyframes[track.keyframes.len() - 1].id);
        let (graph, _) = track_graph(&scene_, id, ends, &[], vec![], 2).unwrap();
        prop_assume!(graph.stretches.iter().all(|one| one.average.is_some_and(|average| average > 0.01)));
        for pair in graph.stretches.windows(2) {
            let (a, b) = (pair[0].points[2].speed.unwrap(), pair[1].points[0].speed.unwrap());
            prop_assert!((a - b).abs() < 1e-6 * a.max(1.0), "{a} and then {b}");
        }
        // What the graph says is what the camera does.
        for pair in graph.stretches.windows(2) {
            let (t, joint) = (pair[1].points[0].t, pair[1].points[0].speed.unwrap());
            // A camera that arrives much faster than the next stretch goes on average keeps that speed only for a blink.
            let sides = [pair[0].arrives.as_ref(), pair[1].leaves.as_ref()];
            if sides.into_iter().flatten().any(|side| side.pace.unwrap() * side.reach > 1.0) {
                continue;
            }
            let step = 1e-6;
            let speeds = [(t - step, t), (t, t + step)].map(|(from, to)| {
                let (a, b) = (look(&scene_, from), look(&scene_, to));
                let gone: f64 = a.pos.iter().zip(b.pos).map(|(a, b)| (a - b).powi(2)).sum();
                (gone + (((a.yaw - b.yaw).powi(2) + (a.pitch - b.pitch).powi(2)) / 32_400.0)).sqrt() / step
            });
            let scale = if pair[0].unit == Some(GraphUnit::Degrees) { 180.0 } else { 1.0 };
            // Right beside a joint where a very short handle begins the speed is already another one.
            let highest = pair.iter().filter_map(|one| one.average).fold(0.0, f64::max).max(joint) / scale;
            for speed in speeds {
                prop_assert!((speed - joint / scale).abs() < 0.02 * highest + 1e-3, "{speed} is not {joint} / {scale}");
            }
        }
    }
}

proptest! {
    #![proptest_config(cases(1000))]

    /// One speed for a move moves the keyframes between its ends, and neither the path nor anything outside of it.
    #[test]
    fn one_speed_keeps_the_path(
        list in vec((-50.0..50.0, -20.0..20.0, -50.0..50.0, -200.0..200.0, -90.0..90.0), 4..7),
        ways in vec(prop_oneof![Just(Interpolation::Smooth), Just(Interpolation::Linear), Just(Interpolation::Hermite)], 7),
        slopes in vec((-20.0..20.0, -20.0..20.0), 7),
        parts in vec(0.0_f64..1.0, 1..8),
    ) {
        let list: Vec<_> = list.iter().enumerate()
            .map(|(i, &(x, y, z, yaw, pitch))| (2.0 * i as f64, ([x, y, z], yaw, pitch))).collect();
        let mut flown = camera(Interpolation::Smooth, &list);
        for ((k, way), (a, b)) in flown.keyframes.iter_mut().zip(&ways).zip(&slopes) {
            k.interpolation = *way;
            k.tangent_out = Some(KeyframeValue::Camera { pos: [*a, *b, 0.0], yaw: 0.0, pitch: 1.0 });
        }
        let ids: Vec<_> = flown.keyframes.iter().map(|k| k.id).collect();
        // All but the last one are the move.
        let last = ids.len() - 2;
        let id = flown.id;
        let mut even = scene(vec![flown]);
        let mut one = even.clone();
        by_hand(&mut even).keyframes_ease(&ids[..=last], EaseShape::Even).unwrap();
        by_hand(&mut one).keyframes_one_speed(&ids[..=last]).unwrap();
        let (a, b) = (&even.tracks[0].keyframes, &one.tracks[0].keyframes);
        prop_assert_eq!((a[0].t, a[last].t, a[last + 1].t), (b[0].t, b[last].t, b[last + 1].t));
        // The same part of a stretch is the same place, whatever time the stretch takes now.
        for i in 0..=last {
            for part in &parts {
                let at = |k: &[Keyframe]| k[i].t + (k[i + 1].t - k[i].t) * part;
                let (was, now) = (look(&even, at(a)), look(&one, at(b)));
                // Behind the move the camera begins with another speed.
                prop_assert!(i == last || apart(&was, &CameraState { world_tick: was.world_tick, time_of_day: was.time_of_day, ..now.clone() }) < 1e-4, "{part} of {i}: {now:?} was {was:?}");
            }
        }
        let (graph, _) = track_graph(&one, id, (ids[0], ids[last]), &[], vec![], 8).unwrap();
        let speeds: Vec<f64> = graph.stretches.iter().flat_map(|one| &one.points).map(|point| point.speed.unwrap()).collect();
        prop_assert!(speeds.iter().all(|speed| (speed - speeds[0]).abs() < 1e-5 * speeds[0]), "{speeds:?}");
    }
}

/// Many answers boiled down to one number, the same on every computer. If it changes, every camera has
/// changed a little: only accept that on purpose.
#[test]
fn the_same_bits_on_every_computer() {
    let place = |i: u32| {
        let n = f64::from(i);
        (n * 1.7, ([n * 3.1, 64.0 - n, n * n], n * 137.0, n * 7.3))
    };
    let list: Vec<_> = (0..6).map(place).collect();
    let circle =
        |n: f64| KeyframeValue::Orbit { radius: 5.0 + n, height: n - 2.0, degrees_per_second: 40.0 - n };
    let shaking = |n: f64| KeyframeValue::CameraShake { intensity: n, frequency: 0.7 * n };
    let mut speed =
        numbers(TrackSettings::Speed, Interpolation::Hermite, &[(0.3, 1.0), (4.0, 0.4), (9.0, 1.3)]);
    speed.keyframes[0].tangent_out = Some(KeyframeValue::Number(-3.0));
    let settings = TrackSettings::Orbit { around: OrbitCenter::Entity(ALWAYS), start_angle: 12.3 };
    let scene = scene(vec![
        speed,
        camera(Interpolation::Smooth, &list),
        follow(TWICE, true, [0.3, 0.7, -1.9], 2.0, 4.1),
        track(settings, keys(Interpolation::Smooth, &[(4.0, 0.9), (5.0, 1.0), (7.3, 3.0)], circle)),
        track(
            TrackSettings::CameraShake { seed: 99 },
            keys(Interpolation::Smooth, &[(1.0, 1.1), (8.0, 3.3)], shaking),
        ),
        numbers(TrackSettings::Timelapse, Interpolation::Smooth, &[(6.1, 200.0), (6.9, 311.1)]),
    ]);
    let camera = SceneCamera::new(&scene, WORLD, FOV);
    let mut sum = 0_u64;
    for i in 0..6000 {
        for number in bits(&camera.at(f64::from(i) / 599.0)).0 {
            sum = (sum ^ number).wrapping_mul(0x0100_0000_01b3).rotate_left(5);
        }
    }
    assert_eq!(sum, 13_810_360_608_036_383_590);
}

/// Of a value of one of the kinds that change how the world looks.
fn numbers_of(value: &KeyframeValue) -> Vec<f64> {
    match *value {
        KeyframeValue::Number(n) => vec![n],
        KeyframeValue::Fog { start, end } => vec![start, end],
        KeyframeValue::Color { red, green, blue } => vec![red, green, blue],
        KeyframeValue::Weather { rain, thunder } => vec![rain, thunder],
        _ => vec![],
    }
}

const NTH: [fn(&KeyframeValue) -> f64; 3] =
    [|v| numbers_of(v)[0], |v| numbers_of(v)[1], |v| numbers_of(v)[2]];

/// The same for the kinds that came later: the look of the world, and a camera that looks aside while it follows.
#[test]
fn the_same_bits_of_the_look_on_every_computer() {
    let color = |n: f64| KeyframeValue::Color { red: n * 17.3, green: 255.0 - n * n, blue: 99.9 };
    let fog = |n: f64| KeyframeValue::Fog { start: n * 1.7, end: 40.1 + n * n };
    let rain = |n: f64| KeyframeValue::Weather { rain: n / 11.0, thunder: 1.0 - n / 13.0 };
    let aim = |n: f64| KeyframeValue::TrackEntity {
        offset: [0.1 * n, 0.3, 3.0],
        yaw: 140.0 + 77.7 * n,
        pitch: n,
        roll: -50.0 * n,
    };
    let list = [(0.2, 0.3), (2.9, 7.1), (4.4, 2.2), (9.7, 9.9)];
    let settings = TrackSettings::TrackEntity {
        target_uuid: ALWAYS,
        anchor: Anchor::Head,
        follow_rotation: true,
        follow_pitch: false,
    };
    let scene = scene(vec![
        track(TrackSettings::Fog, keys(Interpolation::Smooth, &list, fog)),
        track(TrackSettings::FogColor, keys(Interpolation::Smooth, &list, color)),
        track(TrackSettings::SkyColor, keys(Interpolation::Linear, &list, color)),
        track(TrackSettings::Weather { falls: Falls::Rain }, keys(Interpolation::Smooth, &list, rain)),
        numbers(TrackSettings::NightVision, Interpolation::Smooth, &[(0.0, 0.1), (3.3, 0.9), (7.0, 0.3)]),
        track(settings, keys(Interpolation::Smooth, &list, aim)),
    ]);
    let camera = SceneCamera::new(&scene, WORLD, FOV);
    let mut sum = 0_u64;
    for i in 0..6000 {
        for number in bits(&camera.at(f64::from(i) / 599.0)).0 {
            sum = (sum ^ number).wrapping_mul(0x0100_0000_01b3).rotate_left(5);
        }
    }
    assert_eq!(sum, 5_005_054_651_991_209_794);
}

/// The same for handles of any length and for speeds along a path.
#[test]
fn the_same_bits_with_handles_and_speeds_on_every_computer() {
    let ease = |n: f64| Ease {
        reach_in: Some(0.1 + 0.11 * n),
        reach_out: Some(0.97 - 0.13 * n),
        pace_in: None,
        pace_out: None,
    };
    let pulled = |mut track: Track| {
        for (i, k) in track.keyframes.iter_mut().enumerate() {
            k.ease = ease(i as f64);
        }
        track
    };
    let place = |i: u32| {
        let n = f64::from(i);
        (n * 1.7, ([n * 3.1, 64.0 - n * n, 5.0 * (n % 2.0)], n * 137.0, n * 7.3))
    };
    let mut flown = pulled(camera(Interpolation::Smooth, &(0..6).map(place).collect::<Vec<_>>()));
    for (i, k) in flown.keyframes.iter_mut().enumerate() {
        (k.ease.pace_in, k.ease.pace_out) =
            ((i % 3 > 0).then_some(0.4 * i as f64), (i % 2 > 0).then_some(1.3));
    }
    let circle =
        |n: f64| KeyframeValue::Orbit { radius: 5.0 + n, height: n - 2.0, degrees_per_second: 40.0 - n };
    let settings = TrackSettings::Orbit { around: OrbitCenter::Entity(ALWAYS), start_angle: 12.3 };
    let hermite = Interpolation::Hermite;
    let scene = scene(vec![
        pulled(numbers(TrackSettings::Speed, hermite, &[(0.3, 1.0), (4.0, 0.4), (9.0, 1.3)])),
        flown,
        pulled(track(settings, keys(hermite, &[(4.0, 0.9), (5.0, 1.0), (7.3, 3.0)], circle))),
        pulled(numbers(TrackSettings::Fov, hermite, &[(0.0, 70.0), (3.3, 31.0), (9.1, 88.8)])),
        pulled(numbers(TrackSettings::Roll, hermite, &[(1.0, 0.0), (2.2, 170.0), (8.0, -20.0)])),
    ]);
    let camera = SceneCamera::new(&scene, WORLD, FOV);
    let mut sum = 0_u64;
    for i in 0..6000 {
        for number in bits(&camera.at(f64::from(i) / 599.0)).0 {
            sum = (sum ^ number).wrapping_mul(0x0100_0000_01b3).rotate_left(5);
        }
    }
    assert_eq!(sum, 1_445_601_029_328_338_096);
}

/// The biggest difference between two cameras, relative to the size of the numbers. Angles count round the circle.
fn apart(a: &CameraState, b: &CameraState) -> f64 {
    let far = |a: f64, b: f64| (a - b).abs() / a.abs().max(1.0);
    let round = |a: f64, b: f64, turn: f64| {
        let d = (a - b).rem_euclid(turn);
        d.min(turn - d)
    };
    let places = a.pos.iter().zip(b.pos).map(|(a, b)| far(*a, b));
    let rest = [
        round(a.yaw, b.yaw, 360.0),
        far(a.pitch, b.pitch),
        round(a.roll, b.roll, 360.0),
        far(a.fov, b.fov),
        far(a.world_tick, b.world_tick),
        round(a.time_of_day, b.time_of_day, 24_000.0),
    ];
    let looks = [&a.look, &b.look].map(look_numbers);
    assert_eq!(looks[0].len(), looks[1].len());
    let looks = looks[0].iter().zip(&looks[1]).map(|(a, b)| far(*a, *b));
    places.chain(rest).chain(looks).fold(0.0, f64::max)
}

/// Slopes from anywhere throw an angle round more than half a turn and a speed below 0.
fn is_tame(track: &Track) -> bool {
    match track.kind() {
        TrackKind::Timelapse => false,
        TrackKind::Camera | TrackKind::Roll | TrackKind::Speed => {
            track.keyframes.iter().all(|k| k.interpolation != Interpolation::Hermite)
        }
        _ => true,
    }
}

proptest! {
    #![proptest_config(cases(4000))]

    /// One more keyframe between the others changes nothing, on any kind of track, whatever else the scene has.
    #[test]
    fn one_more_keyframe_leaves_everything_as_it_was(
        scene in any_scene(),
        pick in any::<prop::sample::Index>(),
        part in 0.02_f64..0.98,
        gap in any::<prop::sample::Index>(),
        more in vec(moment(), 0..20),
    ) {
        let tracks: Vec<&Track> =
            scene.tracks.iter().filter(|t| t.keyframes.len() > 1 && is_tame(t)).collect();
        prop_assume!(!tracks.is_empty());
        let track = *pick.get(&tracks);
        let i = gap.index(track.keyframes.len() - 1);
        let (a, b) = (&track.keyframes[i], &track.keyframes[i + 1]);
        let t = a.t + (b.t - a.t) * part;
        let id = track.id;
        let world = World { ticks: 1000 };
        let mut after = scene.clone();
        let new = KeyframeId::random();
        by_hand(&mut after).keyframe_add(id, t, new).unwrap();
        let found = after.tracks.iter().find(|t| t.id == id).unwrap();
        prop_assert_eq!(found.keyframes.len(), track.keyframes.len() + 1);
        prop_assert!(found.keyframes.iter().any(|k| k.id == new && k.t == t));
        // An angle can overshoot by more than half a turn, and a speed below 0. Neither can be said by a keyframe.
        let values = |k: &Keyframe| match k.value {
            KeyframeValue::Number(n) => n,
            KeyframeValue::Camera { yaw, .. } => yaw,
            _ => 0.0,
        };
        let turns = matches!(track.kind(), TrackKind::Roll | TrackKind::Camera);
        prop_assume!(!turns || found.keyframes.windows(2).all(|k| (values(&k[1]) - values(&k[0])).abs() % 360.0 < 170.0));
        // Whatever the curve did, the scene can be saved and read again.
        prop_assert_eq!(&serde_json::from_value::<Scene>(serde_json::to_value(&after).unwrap()).unwrap(), &after);
        // Where a curve is beyond its limits the new one lies at the limit.
        let made = found.keyframes.iter().find(|k| k.id == new).unwrap().value;
        if let Some((least, most)) = track.kind().limits() {
            prop_assume!(numbers_of(&made).iter().all(|n| least < *n && *n < most));
        }
        if let KeyframeValue::Fog { start, end } = made {
            prop_assume!(end - start > 0.11);
        }
        let mut times = moments(&after);
        times.extend(more);
        let (before, now) = (SceneCamera::new(&scene, world, FOV), SceneCamera::new(&after, world, FOV));
        for t in times {
            let (a, b) = (before.at(t), now.at(t));
            // A step to the side of a jump is a jump.
            if after.tracks.iter().flat_map(|t| &t.keyframes).any(|k| (k.t - t).abs() < 1e-9) && k_jumps(&before, t) {
                continue;
            }
            // The length of a path is measured, and each part of it anew. A thousandth of a block or a degree is less than
            // anybody sees, also where the camera is very fast for a blink.
            let near = if track.kind().has_path() { 1e-3 } else { 1e-5 };
            prop_assert!(apart(&a, &b) < near, "at {t}: {a:?} was {b:?}");
        }
        // Undo is one step.
        by_hand(&mut after).undo().unwrap();
        prop_assert_eq!(&after.tracks, &scene.tracks);
    }
}

proptest! {
    #![proptest_config(cases(2000))]

    /// The same before the first keyframe and after the last one. Tracks that work only between them work longer
    /// then, but where they did already nothing changes, except for the pattern of a shake that begins earlier.
    #[test]
    fn one_more_keyframe_outside_leaves_the_rest_as_it_was(
        track in any_track(),
        away in 0.05_f64..0.95,
        early in any::<bool>(),
        more in vec(moment(), 1..20),
    ) {
        prop_assume!(is_tame(&track) && track.keyframes.len() > 1);
        prop_assume!(!early || track.kind() != TrackKind::CameraShake);
        let (first, last) = (track.keyframes[0].t, track.keyframes[track.keyframes.len() - 1].t);
        prop_assume!(!early || first > 0.1);
        let t = if early { first * away } else { last + 5.0 * away };
        let between = matches!(track.kind(), TrackKind::Orbit | TrackKind::TrackEntity | TrackKind::CameraShake);
        let (id, before) = (track.id, scene(vec![track]));
        let mut after = before.clone();
        by_hand(&mut after).keyframe_add(id, t, KeyframeId::random()).unwrap();
        for t in more.into_iter().chain([first, last]).filter(|t| !between || (first..=last).contains(t)) {
            let world = World { ticks: 1000 };
            let (a, b) = (camera_at(&before, t, world, FOV), camera_at(&after, t, world, FOV));
            prop_assert!(apart(&a, &b) < 1e-5, "at {t}: {b:?} was {a:?}");
        }
    }
}

/// Whether the scene is another one a moment before or after.
fn k_jumps(camera: &SceneCamera<World>, t: f64) -> bool {
    let here = camera.at(t);
    [t - 1e-9, t + 1e-9].into_iter().any(|t| apart(&here, &camera.at(t)) > 1e-5)
}
