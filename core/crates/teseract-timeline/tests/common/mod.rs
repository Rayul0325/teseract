//! A made-up recording, short ways to build scenes, and a second, slower way to calculate curves.
#![allow(dead_code, clippy::unwrap_used, clippy::panic)]

use std::time::{Duration, UNIX_EPOCH};

use proptest::test_runner::Config as ProptestConfig;
use teseract_core::*;
use teseract_timeline::*;

pub const FOV: f64 = 70.0;

/// Ten minutes for everyone.
pub const IDLE: Idle = Idle { human: Duration::from_secs(600), ai: Duration::from_secs(600) };

/// There from the first to the last tick.
pub const ALWAYS: Uuid = Uuid::from_u128(1);
/// Appears at tick 40 and is gone from tick 120.
pub const GUEST: Uuid = Uuid::from_u128(2);
/// There from 10 to 30 and again from 80 to the end.
pub const TWICE: Uuid = Uuid::from_u128(3);
/// Never there.
pub const NOBODY: Uuid = Uuid::from_u128(4);

/// A recording where everything moves by simple formulas.
#[derive(Debug, Clone, Copy)]
pub struct World {
    pub ticks: u64,
}

impl World {
    pub fn spans(uuid: Uuid) -> &'static [(u64, Option<u64>)] {
        match uuid {
            ALWAYS => &[(0, None)],
            GUEST => &[(40, Some(120))],
            TWICE => &[(80, None), (10, Some(30))],
            _ => &[],
        }
    }
}

impl SummarySource for World {
    fn duration_ticks(&self) -> u64 {
        self.ticks
    }

    /// Walks 0.1 blocks east per tick and turns its head by 3 degrees per tick, written as -180 to 180.
    fn entity(&self, uuid: Uuid, tick: u64) -> Option<EntitySnapshot> {
        let there = |(from, to): &(u64, Option<u64>)| *from <= tick && to.is_none_or(|to| tick < to);
        if tick >= self.ticks || !Self::spans(uuid).iter().any(there) {
            return None;
        }
        let n = tick as f64;
        Some(EntitySnapshot {
            uuid,
            kind: EntityKind::Mob,
            entity_type: "minecraft:zombie".into(),
            name: "Zombie".into(),
            pos: [n / 10.0, 64.0, uuid.as_u128() as f64],
            yaw: 0.0,
            pitch: 10.0,
            head_yaw: (n * 3.0 + 180.0).rem_euclid(360.0) - 180.0,
            height: 2.0,
            eye_height: 1.75,
        })
    }

    fn entity_spans(&self, uuid: Uuid) -> Vec<EntitySpan> {
        let spans = Self::spans(uuid).iter().filter(|(from, _)| *from < self.ticks);
        spans
            .map(|(from, to)| EntitySpan {
                uuid,
                kind: EntityKind::Mob,
                entity_type: "minecraft:zombie".into(),
                name: "Zombie".into(),
                appeared_tick: *from,
                vanished_tick: to.filter(|to| *to < self.ticks),
            })
            .collect()
    }

    fn recorder(&self, tick: u64) -> Option<Recorder> {
        let n = tick as f64;
        (tick < self.ticks).then_some(Recorder {
            uuid: ALWAYS,
            eye_pos: [-n, 65.0, n / 2.0],
            yaw: (350.0 + n * 20.0) % 360.0,
            pitch: -5.0,
        })
    }

    fn time_of_day(&self, tick: u64) -> Option<u32> {
        (tick < self.ticks).then(|| ((23_990 + tick) % 24_000) as u32)
    }
}

pub const WORLD: World = World { ticks: 1000 };

pub fn at(seconds: u64) -> Timestamp {
    (UNIX_EPOCH + Duration::from_secs(1_800_000_000 + seconds)).into()
}

pub fn ai(name: &str) -> Actor {
    Actor::Ai(AiName::new(name).unwrap())
}

pub fn scene(tracks: Vec<Track>) -> Scene {
    Scene {
        id: SceneId(Uuid::from_u128(100)),
        recording_id: RecordingId(Uuid::from_u128(101)),
        name: "Scene".into(),
        created_by: Actor::Human,
        start_tick: 0,
        in_point: None,
        out_point: None,
        tracks,
        visible: std::collections::BTreeMap::new(),
        export_settings: ExportSettings::default(),
        turn: Turn::free(at(0)),
        history: Vec::new(),
    }
}

/// Whoever changes a scene as the person.
pub fn by_hand(scene: &mut Scene) -> SceneEditor<'_> {
    let mut activity = Activity::new(at(0));
    let (stamp, _) =
        begin_edit(&mut scene.turn, &mut activity, &Actor::Human, TurnId::random(), IDLE, at(1)).unwrap();
    SceneEditor::new(scene, stamp, 500)
}

pub fn track(settings: TrackSettings, keyframes: Vec<Keyframe>) -> Track {
    let name = settings.kind().to_string();
    Track { id: TrackId::random(), name, color: Color::default(), enabled: true, settings, keyframes }
}

/// Keyframes `(t, value)` that are all joined in one way.
pub fn keys<V: Copy>(way: Interpolation, list: &[(f64, V)], value: fn(V) -> KeyframeValue) -> Vec<Keyframe> {
    let key = |&(t, v): &(f64, V)| Keyframe {
        id: KeyframeId::random(),
        t,
        value: value(v),
        interpolation: way,
        tangent_in: None,
        tangent_out: None,
        ease: Ease::default(),
    };
    list.iter().map(key).collect()
}

/// A track with one number per keyframe.
pub fn numbers(settings: TrackSettings, way: Interpolation, list: &[(f64, f64)]) -> Track {
    track(settings, keys(way, list, KeyframeValue::Number))
}

pub fn camera(way: Interpolation, list: &[(f64, (Vec3, f64, f64))]) -> Track {
    track(
        TrackSettings::Camera,
        keys(way, list, |(pos, yaw, pitch)| KeyframeValue::Camera { pos, yaw, pitch }),
    )
}

pub fn follow(target_uuid: Uuid, follow_rotation: bool, offset: Vec3, from: f64, to: f64) -> Track {
    let settings =
        TrackSettings::TrackEntity { target_uuid, anchor: Anchor::Root, follow_rotation, follow_pitch: true };
    let list = [(from, offset), (to, offset)];
    track(settings, keys(Interpolation::Smooth, &list, at_offset))
}

/// Only the distance, looking straight ahead.
pub fn at_offset(offset: Vec3) -> KeyframeValue {
    KeyframeValue::TrackEntity { offset, yaw: 0.0, pitch: 0.0, roll: 0.0 }
}

/// Radius 10, height 0 and 90 degrees per second.
pub fn orbit(around: OrbitCenter, from: f64, to: f64) -> Track {
    let value = |()| KeyframeValue::Orbit { radius: 10.0, height: 0.0, degrees_per_second: 90.0 };
    let settings = TrackSettings::Orbit { around, start_angle: 0.0 };
    track(settings, keys(Interpolation::Linear, &[(from, ()), (to, ())], value))
}

pub fn look(scene: &Scene, t: f64) -> CameraState {
    camera_at(scene, t, WORLD, FOV)
}

#[track_caller]
pub fn close(a: f64, b: f64) {
    assert!((a - b).abs() <= 1e-9 * a.abs().max(b.abs()).max(1.0), "{a} is not {b}");
}

#[track_caller]
pub fn close3(a: Vec3, b: Vec3) {
    (0..3).for_each(|i| close(a[i], b[i]));
}

/// The bits of every number of the answer.
pub fn bits(state: &CameraState) -> (Vec<u64>, Vec<CameraWarning>) {
    let CameraState { pos: [x, y, z], yaw, pitch, roll, fov, world_tick, time_of_day, warnings, .. } = state;
    let all = [x, y, z, yaw, pitch, roll, fov, world_tick, time_of_day];
    let all = all.into_iter().copied().chain(look_numbers(&state.look));
    (all.map(f64::to_bits).collect(), warnings.clone())
}

/// Every number of the look that a scene says something about.
pub fn look_numbers(look: &Look) -> Vec<f64> {
    let color = |color: Option<Rgb>| color.map(|c| vec![c.red, c.green, c.blue]).unwrap_or_default();
    let mut all = look.fog.map(|fog| vec![fog.start, fog.end]).unwrap_or_default();
    all.extend(color(look.fog_color));
    all.extend(color(look.sky_color));
    all.extend(look.weather.map(|w| vec![w.rain, w.thunder]).unwrap_or_default());
    all.extend(look.night_vision);
    all
}

/// The value of a curve straight from the text of the spec: Hermite base functions, everything looked up anew.
pub fn slow_value(track: &Track, pick: fn(&KeyframeValue) -> f64, angle: bool, t: f64) -> f64 {
    let keys = &track.keyframes;
    let mut values: Vec<f64> = keys.iter().map(|k| pick(&k.value)).collect();
    if angle {
        for i in 1..values.len() {
            while values[i] - values[i - 1] > 180.0 {
                values[i] -= 360.0;
            }
            while values[i] - values[i - 1] <= -180.0 {
                values[i] += 360.0;
            }
        }
    }
    let last = keys.len() - 1;
    if t <= keys[0].t {
        return values[0];
    }
    if t >= keys[last].t {
        return values[last];
    }
    let own = |i: usize| match i {
        0 => 0.0,
        i if i == last => 0.0,
        i => (values[i + 1] - values[i - 1]) / (keys[i + 1].t - keys[i - 1].t),
    };
    let i = (0..last).rfind(|i| keys[*i].t <= t).unwrap();
    let (a, b) = (&keys[i], &keys[i + 1]);
    let length = b.t - a.t;
    let mut s = (t - a.t) / length;
    let (mut out, mut into) = match a.interpolation {
        Interpolation::Hold => return values[i],
        Interpolation::Linear => return values[i] * (1.0 - s) + values[i + 1] * s,
        Interpolation::Smooth => (own(i), own(i + 1)),
        Interpolation::Hermite => {
            (a.tangent_out.as_ref().map_or(own(i), pick), b.tangent_in.as_ref().map_or(own(i + 1), pick))
        }
    };
    let (reach_out, reach_in) = (a.ease.reach_out, b.ease.reach_in);
    if a.interpolation == Interpolation::Hermite
        && !track.kind().has_path()
        && (reach_out.is_some() || reach_in.is_some())
    {
        let (r0, r1) = slow_reaches(reach_out, reach_in);
        s = slow_rise(r0, 1.0 - r1, s);
        (out, into) = (out * 3.0 * r0, into * 3.0 * r1);
    }
    let (s2, s3) = (s * s, s * s * s);
    (2.0 * s3 - 3.0 * s2 + 1.0) * values[i]
        + (s3 - 2.0 * s2 + s) * length * out
        + (3.0 * s2 - 2.0 * s3) * values[i + 1]
        + (s3 - s2) * length * into
}

/// Both handles, made shorter alike until time runs forward everywhere: tried out, not calculated.
pub fn slow_reaches(out: Option<f64>, into: Option<f64>) -> (f64, f64) {
    let (out, into) = (out.unwrap_or(1.0 / 3.0), into.unwrap_or(1.0 / 3.0));
    let forward = |by: f64| {
        let (a, b) = (out * by, into * by);
        (0..=1000).map(|i| f64::from(i) / 1000.0).all(|p| {
            let q = 1.0 - p;
            q * q * a + 2.0 * p * q * (1.0 - a - b) + p * p * b >= -1e-9
        })
    };
    if forward(1.0) {
        return (out, into);
    }
    let (mut low, mut high) = (0.0, 1.0);
    for _ in 0..50 {
        let middle = (low + high) / 2.0;
        if forward(middle) { low = middle } else { high = middle }
    }
    (out * low, into * low)
}

/// Where the curve from 0 to 1 with handles at the heights `x1` and `x2` is as high as `height`.
pub fn slow_rise(x1: f64, x2: f64, height: f64) -> f64 {
    let (mut low, mut high) = (0.0, 1.0);
    for _ in 0..60 {
        let p = (low + high) / 2.0;
        if slow_bezier(x1, x2, p) < height { low = p } else { high = p }
    }
    (low + high) / 2.0
}

/// The height at `p`, by the text book.
pub fn slow_bezier(x1: f64, x2: f64, p: f64) -> f64 {
    let q = 1.0 - p;
    3.0 * q * q * p * x1 + 3.0 * q * p * p * x2 + p * p * p
}

/// The integral of `value` from `from` to `to` in very small steps, stopping at every keyframe.
pub fn slow_integral(track: &Track, from: f64, to: f64, value: impl Fn(f64) -> f64) -> f64 {
    const STEPS: u32 = 4000;
    let mut cuts = vec![from, to];
    cuts.extend(track.keyframes.iter().map(|k| k.t).filter(|t| from < *t && *t < to));
    cuts.sort_by(f64::total_cmp);
    let mut sum = 0.0;
    for pair in cuts.windows(2) {
        let step = (pair[1] - pair[0]) / f64::from(STEPS);
        sum += (0..STEPS).map(|i| value(pair[0] + step * (f64::from(i) + 0.5))).sum::<f64>() * step;
    }
    sum
}

pub fn number(value: &KeyframeValue) -> f64 {
    match value {
        KeyframeValue::Number(n) => *n,
        _ => panic!("not a number: {value:?}"),
    }
}

/// How many random tries a test makes. `TESERACT_TEST_TIMES=100` makes a hundred times as many.
pub fn cases(cases: u32) -> ProptestConfig {
    let times = std::env::var("TESERACT_TEST_TIMES").map_or(1, |times| times.parse().unwrap());
    ProptestConfig {
        cases: cases * times,
        max_global_rejects: u32::MAX,
        failure_persistence: None,
        ..ProptestConfig::default()
    }
}
