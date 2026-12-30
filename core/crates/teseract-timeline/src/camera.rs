use serde::{Deserialize, Serialize};
use teseract_core::{
    Anchor, CameraState, CameraWarning, CameraWarningKind, EntitySnapshot, EntitySpan, KeyframeValue,
    OrbitCenter, Scene, TICKS_PER_DAY, Track, TrackId, TrackKind, TrackSettings, Uuid, Vec3,
};

use crate::angle::{atan2, nearest_turn, sin_cos};
use crate::clock::{Clock, number};
use crate::curve::{Curve, Shape};
use crate::look::LookCurves;
use crate::pace::Pace;
use crate::shake::shake;
use crate::{LARGEST_NUMBER, SummarySource};

/// The camera at second `t` of the video. The one calculation behind the editor, the previews, the videos and
/// the camera data.
///
/// `default_fov` is used without a `fov` track: `Advanced::default_fov`. A `t` below 0 counts as 0.
/// For many moments of one scene make a [`SceneCamera`]; the answers are the same to the last bit.
pub fn camera_at(scene: &Scene, t: f64, source: impl SummarySource, default_fov: f64) -> CameraState {
    SceneCamera::new(scene, source, default_fov).at(t)
}

/// A scene made ready for asking many moments, in any order. Holds the scene as it was when this was made.
///
/// `source` can be a reference or an `Arc`.
pub struct SceneCamera<S> {
    source: S,
    clock: Clock,
    end_tick: u64,
    place: Option<Place>,
    fov: Option<Curve>,
    default_fov: f64,
    roll: Option<Curve>,
    time_of_day: Option<Curve>,
    /// `track_entity` and `orbit`, from top to bottom.
    moves: Vec<Move>,
    /// From top to bottom.
    shakes: Vec<Shake>,
    look: LookCurves,
}

/// A stretch of the video where a track cannot follow its target as asked.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct MissingTarget {
    /// The track.
    pub track_id: TrackId,
    /// What is wrong.
    pub kind: CameraWarningKind,
    /// Seconds of the video.
    pub from: f64,
    /// Seconds of the video.
    pub to: f64,
}

/// The `camera` track.
struct Place {
    pos: [Curve; 3],
    yaw: Curve,
    pitch: Curve,
    pace: Pace,
}

struct Shake {
    range: (f64, f64),
    seed: u32,
    intensity: Curve,
    frequency: Curve,
}

struct Move {
    track_id: TrackId,
    range: (f64, f64),
    target: Option<Target>,
    way: Way,
}

enum Way {
    Follow {
        offset: [Curve; 3],
        /// Yaw, pitch and roll to add to where the camera looks.
        aim: Box<[Curve; 3]>,
        pace: Pace,
        anchor: Anchor,
        follow_rotation: bool,
        follow_pitch: bool,
    },
    Orbit {
        center: Vec3,
        start_angle: f64,
        radius: Curve,
        height: Curve,
        degrees_per_second: Curve,
    },
}

/// An entity and when it was around, by time.
struct Target {
    uuid: Uuid,
    spans: Vec<EntitySpan>,
}

/// An entity between two ticks.
struct Pose {
    pos: Vec3,
    pitch: f64,
    head_yaw: f64,
    height: f64,
    eye_height: f64,
}

impl Pose {
    fn point(&self, anchor: Anchor) -> Vec3 {
        let up = match anchor {
            Anchor::Root => 0.0,
            Anchor::Body => self.height / 2.0,
            Anchor::Head => self.eye_height,
        };
        [self.pos[0], self.pos[1] + up, self.pos[2]]
    }
}

/// So near to the eyes, in blocks, a camera that follows them is still inside of the head.
const IN_HEAD: f64 = 0.25;

/// The place, yaw and pitch of the camera.
type View = (Vec3, f64, f64);

/// The angle turned by some more. Not turned at all it stays the same to the last bit, also at -0.
fn turned(angle: f64, by: f64) -> f64 {
    if by == 0.0 { angle } else { angle + by }
}

impl<S: SummarySource> SceneCamera<S> {
    /// Makes the scene ready. See [`camera_at`] for `default_fov`.
    pub fn new(scene: &Scene, source: S, default_fov: f64) -> Self {
        let on = |kind: TrackKind| scene.tracks.iter().filter(move |t| t.enabled && t.kind() == kind);
        let single = |kind, shape| on(kind).find_map(|track| Curve::new(track, shape, number));
        let end_tick = source.duration_ticks();
        Self {
            clock: Clock::new(scene, end_tick),
            end_tick,
            place: on(TrackKind::Camera).find_map(Place::new),
            fov: single(TrackKind::Fov, Shape::Plain),
            default_fov,
            roll: single(TrackKind::Roll, Shape::Angle),
            time_of_day: single(TrackKind::TimeOfDay, Shape::Plain),
            moves: scene.tracks.iter().filter(|t| t.enabled).filter_map(|t| Move::new(t, &source)).collect(),
            shakes: on(TrackKind::CameraShake).filter_map(Shake::new).collect(),
            look: LookCurves::new(scene),
            source,
        }
    }

    /// The camera at second `t` of the video. Depends only on `t`, not on what was asked before.
    pub fn at(&self, t: f64) -> CameraState {
        let t = if t > 0.0 { t.min(LARGEST_NUMBER) } else { 0.0 };
        let world_tick = self.clock.tick(t);

        let mut warnings = Vec::new();
        let mut moved = None;
        let (mut eyes, mut aside) = (None, false);
        for one in self.moves.iter().filter(|m| m.runs_at(t)) {
            let (pose, warning) = match &one.target {
                Some(target) => self.pose(target, world_tick),
                None => (None, None),
            };
            warnings.extend(warning.map(|kind| CameraWarning { track_id: one.track_id, kind }));
            if moved.is_none() && warning != Some(CameraWarningKind::TargetMissing) {
                moved = one.view(t, pose.as_ref(), || self.own_view(t, world_tick));
                eyes = one.eyes(t).filter(|_| warning.is_none());
                aside = eyes.is_some() && one.looks_aside(t);
            }
        }
        if moved.is_none() && self.place.is_none() {
            eyes = self.read(world_tick as u64, |tick| self.source.recorder(tick)).map(|one| one.uuid);
        }
        let ((pos, mut yaw, mut pitch), tilt) = moved.unwrap_or_else(|| (self.own_view(t, world_tick), 0.0));

        let mut roll = turned(self.roll.as_ref().map_or(0.0, |roll| roll.value(t)), tilt);
        if let Some(shaking) = self.shakes.iter().find(|s| runs(s.range, t)) {
            let [by_yaw, by_pitch, by_roll] = shaking.angles(t);
            yaw += by_yaw;
            pitch += by_pitch;
            roll += by_roll;
        }
        CameraState {
            pos,
            yaw,
            pitch,
            roll,
            fov: self.fov.as_ref().map_or(self.default_fov, |fov| fov.value(t)).clamp(1.0, 170.0),
            world_tick,
            time_of_day: self.time_of_day(t, world_tick),
            warnings,
            look: self.look.at(t),
            eyes,
            aside,
        }
    }

    /// Every moment of the video, in order, at which the recording arrives at this tick. Empty if it is never
    /// shown, more than one if a `timelapse` goes back over it. Use [`crate::Frames::contains`] to leave out
    /// what is not in the video.
    pub fn times_of_tick(&self, tick: u64) -> Vec<f64> {
        self.clock.times_of_tick(tick)
    }

    /// Where `track_entity` and `orbit` tracks cannot follow their target as asked, by track from top to
    /// bottom, then by time. The same stretches in which [`Self::at`] gives the warning.
    pub fn missing_targets(&self) -> Vec<MissingTarget> {
        let mut found: Vec<MissingTarget> = Vec::new();
        for one in &self.moves {
            let Some(target) = &one.target else { continue };
            // The answer can only change where the entity comes or goes, or where the recording jumps.
            let ticks = target.spans.iter().flat_map(|s| [Some(s.appeared_tick), s.vanished_tick]).flatten();
            let mut cuts: Vec<f64> = ticks.flat_map(|tick| self.times_of_tick(tick)).collect();
            cuts.extend(self.clock.changes());
            cuts.retain(|t| one.range.0 < *t && *t < one.range.1);
            cuts.extend([one.range.0, one.range.1]);
            cuts.sort_by(f64::total_cmp);
            for pair in cuts.windows(2).filter(|pair| pair[0] < pair[1]) {
                let (from, to) = (pair[0], pair[1]);
                let tick = self.clock.tick(from + (to - from) / 2.0);
                let Some(kind) = self.pose(target, tick).1 else { continue };
                match found.last_mut() {
                    Some(last) if last.track_id == one.track_id && last.kind == kind && last.to == from => {
                        last.to = to;
                    }
                    _ => found.push(MissingTarget { track_id: one.track_id, kind, from, to }),
                }
            }
        }
        found
    }

    /// Where the camera is without `track_entity` and `orbit`.
    fn own_view(&self, t: f64, world_tick: f64) -> View {
        if let Some(place) = &self.place {
            let t = place.pace.moment(t);
            let pos = place.pos.each_ref().map(|curve| curve.value(t));
            return (pos, place.yaw.value(t), place.pitch.value(t));
        }
        let eyes = self.between(
            world_tick,
            |tick| self.source.recorder(tick),
            |a, b, part| {
                let pos = straight3(a.eye_pos, b.eye_pos, part);
                let yaw = straight(a.yaw, nearest_turn(a.yaw, b.yaw), part);
                (pos, yaw, straight(a.pitch, b.pitch, part))
            },
        );
        // Only a recording without a single tick has no eyes.
        eyes.unwrap_or(([0.0; 3], 0.0, 0.0))
    }

    /// Below a whole day.
    fn time_of_day(&self, t: f64, world_tick: f64) -> f64 {
        let day = f64::from(TICKS_PER_DAY);
        let time = match &self.time_of_day {
            Some(track) => track.value(t),
            None => {
                let recorded = |tick| self.source.time_of_day(tick).map(f64::from);
                let time = self.between(world_tick, recorded, |a, b, part| {
                    // The near way, so that midnight is not a run through the whole day.
                    straight(*a, b + day * ((a - b) / day + 0.5).floor(), part)
                });
                time.unwrap_or_default()
            }
        };
        let time = time.rem_euclid(day);
        if time < day { time } else { 0.0 }
    }

    /// Where the target is, or the place that stands in for it, and what is wrong if it is not there.
    fn pose(&self, target: &Target, world_tick: f64) -> (Option<Pose>, Option<CameraWarningKind>) {
        let tick = world_tick as u64;
        let missing = (None, Some(CameraWarningKind::TargetMissing));
        let Some(first) = target.spans.first() else { return missing };
        let at = |tick| self.source.entity(target.uuid, tick);
        let (pose, warning) = match target.spans.iter().rev().find(|s| s.appeared_tick <= tick) {
            None => (self.still(first.appeared_tick, at), Some(CameraWarningKind::TargetNotYet)),
            Some(EntitySpan { vanished_tick: Some(gone), .. }) if *gone <= tick => {
                (self.still(gone.saturating_sub(1), at), Some(CameraWarningKind::TargetGone))
            }
            Some(_) => (self.between(world_tick, at, blend), None),
        };
        if pose.is_some() { (pose, warning) } else { missing }
    }

    fn still(&self, tick: u64, read: impl Fn(u64) -> Option<EntitySnapshot>) -> Option<Pose> {
        self.read(tick, read).map(|e| blend(&e, &e, 0.0))
    }

    /// The value between two ticks. If there is nothing at the later one, the earlier one holds.
    fn between<T, R>(
        &self,
        world_tick: f64,
        read: impl Fn(u64) -> Option<T>,
        blend: impl Fn(&T, &T, f64) -> R,
    ) -> Option<R> {
        let tick = world_tick as u64;
        let part = world_tick - tick as f64;
        let now = self.read(tick, &read)?;
        let next = if part > 0.0 { self.read(tick + 1, &read) } else { None };
        Some(match next {
            Some(next) => blend(&now, &next, part),
            None => blend(&now, &now, 0.0),
        })
    }

    /// Reads one tick. The end of the recording may have no data of its own.
    fn read<T>(&self, tick: u64, read: impl Fn(u64) -> Option<T>) -> Option<T> {
        read(tick).or_else(|| if tick == self.end_tick { read(tick.checked_sub(1)?) } else { None })
    }
}

fn straight(a: f64, b: f64, part: f64) -> f64 {
    a + (b - a) * part
}

fn straight3(a: Vec3, b: Vec3, part: f64) -> Vec3 {
    [straight(a[0], b[0], part), straight(a[1], b[1], part), straight(a[2], b[2], part)]
}

fn blend(a: &EntitySnapshot, b: &EntitySnapshot, part: f64) -> Pose {
    Pose {
        pos: straight3(a.pos, b.pos, part),
        pitch: straight(a.pitch, b.pitch, part),
        head_yaw: straight(a.head_yaw, nearest_turn(a.head_yaw, b.head_yaw), part),
        height: straight(a.height, b.height, part),
        eye_height: straight(a.eye_height, b.eye_height, part),
    }
}

fn runs((from, to): (f64, f64), t: f64) -> bool {
    from <= t && t <= to
}

/// From the first to the last keyframe. `None` with fewer than two.
fn range(track: &Track) -> Option<(f64, f64)> {
    match track.keyframes.as_slice() {
        [first, .., last] => Some((first.t, last.t)),
        _ => None,
    }
}

impl Place {
    fn new(track: &Track) -> Option<Self> {
        macro_rules! part {
            ($shape:ident, $value:ident => $number:expr) => {
                Curve::new(track, Shape::$shape, |v| match v {
                    KeyframeValue::Camera { $value, .. } => Some($number),
                    _ => None,
                })?
            };
        }
        let pos = [part!(Plain, pos => pos[0]), part!(Plain, pos => pos[1]), part!(Plain, pos => pos[2])];
        let (yaw, pitch) = (part!(Angle, yaw => *yaw), part!(Plain, pitch => *pitch));
        let pace = Pace::new(track, &pos.each_ref(), &[&yaw, &pitch]);
        Some(Self { pos, yaw, pitch, pace })
    }
}

impl Shake {
    fn new(track: &Track) -> Option<Self> {
        let TrackSettings::CameraShake { seed } = track.settings else { return None };
        let intensity = |v: &KeyframeValue| match v {
            KeyframeValue::CameraShake { intensity, .. } => Some(*intensity),
            _ => None,
        };
        let frequency = |v: &KeyframeValue| match v {
            KeyframeValue::CameraShake { frequency, .. } => Some(*frequency),
            _ => None,
        };
        Some(Self {
            range: range(track)?,
            seed,
            intensity: Curve::new(track, Shape::Plain, intensity)?,
            frequency: Curve::new(track, Shape::Plain, frequency)?,
        })
    }

    /// What to add to yaw, pitch and roll.
    fn angles(&self, t: f64) -> [f64; 3] {
        let swings = self.frequency.integral(t) - self.frequency.integral(self.range.0);
        let intensity = self.intensity.value(t);
        shake(self.seed, swings).map(|part| part * intensity)
    }
}

impl Move {
    fn new(track: &Track, source: &impl SummarySource) -> Option<Self> {
        let target = |uuid: Uuid| {
            let mut spans = source.entity_spans(uuid);
            spans.sort_by_key(|s| s.appeared_tick);
            Target { uuid, spans }
        };
        let range = range(track)?;
        let (target, way) = match track.settings {
            TrackSettings::TrackEntity { target_uuid, anchor, follow_rotation, follow_pitch } => {
                macro_rules! part {
                    ($shape:ident, $value:ident => $number:expr) => {
                        Curve::new(track, Shape::$shape, |v| match v {
                            KeyframeValue::TrackEntity { $value, .. } => Some($number),
                            _ => None,
                        })?
                    };
                }
                let offset = [
                    part!(Plain, offset => offset[0]),
                    part!(Plain, offset => offset[1]),
                    part!(Plain, offset => offset[2]),
                ];
                let aim =
                    [part!(Angle, yaw => *yaw), part!(Plain, pitch => *pitch), part!(Angle, roll => *roll)];
                let pace = Pace::new(track, &offset.each_ref(), &aim.each_ref());
                let aim = Box::new(aim);
                let way = Way::Follow { offset, aim, pace, anchor, follow_rotation, follow_pitch };
                (Some(target(target_uuid)), way)
            }
            TrackSettings::Orbit { around, start_angle } => {
                macro_rules! part {
                    ($name:ident) => {
                        Curve::new(track, Shape::Plain, |v| match v {
                            KeyframeValue::Orbit { $name, .. } => Some(*$name),
                            _ => None,
                        })?
                    };
                }
                let (target, center) = match around {
                    OrbitCenter::Point(center) => (None, center),
                    OrbitCenter::Entity(uuid) => (Some(target(uuid)), [0.0; 3]),
                };
                let (radius, height) = (part!(radius), part!(height));
                let degrees_per_second = part!(degrees_per_second);
                (target, Way::Orbit { center, start_angle, radius, height, degrees_per_second })
            }
            _ => return None,
        };
        Some(Self { track_id: track.id, range, target, way })
    }

    fn runs_at(&self, t: f64) -> bool {
        runs(self.range, t)
    }

    /// Whose eyes the camera is if this track moves it.
    fn eyes(&self, t: f64) -> Option<Uuid> {
        let Way::Follow { offset, pace, anchor: Anchor::Head, .. } = &self.way else { return None };
        let t = pace.moment(t);
        let away: f64 = offset.iter().map(|curve| curve.value(t).powi(2)).sum();
        self.target.as_ref().filter(|_| away < IN_HEAD * IN_HEAD).map(|target| target.uuid)
    }

    /// Whether the keyframes turn the camera away from where the target looks. A tilt alone does not: one still looks there.
    fn looks_aside(&self, t: f64) -> bool {
        let Way::Follow { aim, pace, follow_rotation, follow_pitch, .. } = &self.way else { return false };
        let t = pace.moment(t);
        let [yaw, pitch, _] = &**aim;
        yaw.value(t) % 360.0 != 0.0 || pitch.value(t) != 0.0 || (*follow_rotation && !follow_pitch)
    }

    /// `pose` is the target, if the track has one. `own_view` is the camera without this track. Answers also how
    /// much to tilt it.
    fn view(&self, t: f64, pose: Option<&Pose>, own_view: impl Fn() -> View) -> Option<(View, f64)> {
        match &self.way {
            Way::Follow { offset, aim, pace, anchor, follow_rotation, follow_pitch } => {
                let pose = pose?;
                let t = pace.moment(t);
                let [x, y, z] = pose.point(*anchor);
                let [a, up, b] = offset.each_ref().map(|curve| curve.value(t));
                let [by_yaw, by_pitch, tilt] = aim.each_ref().map(|curve| curve.value(t));
                if !follow_rotation {
                    let (_, yaw, pitch) = own_view();
                    let view = ([x + a, y + up, z + b], turned(yaw, by_yaw), turned(pitch, by_pitch));
                    return Some((view, tilt));
                }
                // Looking along (-sin, cos), the right hand is at (-cos, -sin).
                let (sin, cos) = sin_cos(pose.head_yaw);
                let pos = [x - cos * a - sin * b, y + up, z - sin * a + cos * b];
                let pitch = if *follow_pitch { pose.pitch } else { 0.0 };
                Some(((pos, turned(pose.head_yaw, by_yaw), turned(pitch, by_pitch)), tilt))
            }
            Way::Orbit { center, start_angle, radius, height, degrees_per_second } => {
                let [x, y, z] = pose.map_or(*center, |pose| pose.point(Anchor::Body));
                let turned = degrees_per_second.integral(t) - degrees_per_second.integral(self.range.0);
                let angle = start_angle + turned;
                let (radius, height) = (radius.value(t), height.value(t));
                let (sin, cos) = sin_cos(angle);
                // Below 0 the camera is on the other side of the center, and there it looks the other way.
                let yaw = if radius < 0.0 { angle } else { angle + 180.0 };
                let pos = [x - sin * radius, y + height, z + cos * radius];
                Some(((pos, yaw, atan2(height, radius.abs())), 0.0))
            }
        }
    }
}
