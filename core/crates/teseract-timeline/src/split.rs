//! One more keyframe on a track that leaves everything as it was.

use teseract_core::{Ease, Interpolation as Way, Keyframe, KeyframeId, KeyframeValue, Track, TrackKind};

use crate::SAME_MOMENT;
use crate::angle::nearest_turn;
use crate::curve::{REACH, reaches, rise};
use crate::graph::paced;
use crate::look::{apart, within};
use crate::pace::{Paced, Timing, place};

/// How far a slope may be off and still be the same, as a part of its size.
const SAME_SLOPE: f64 = 1e-9;

/// The slopes with which a bent stretch leaves its first keyframe and arrives at the second one.
pub(crate) type Slopes = (Vec<f64>, Vec<f64>);

/// How a stretch bends.
pub(crate) struct Bend {
    pub slopes: Slopes,
    /// The reach of its handles, if somebody has pulled one.
    reach: Option<(f64, f64)>,
    /// Whether a slope is written down at its ends that does not count now, but would if it were bent by hand.
    stale: (bool, bool),
}

/// The heights of a handle curve from 0 to 1 that is cut in two at `p`: the two handles of the first part, the cut, and
/// the two handles of the second part. This is how de Casteljau cuts a curve without changing it.
struct Cut {
    first: [f64; 2],
    middle: f64,
    second: [f64; 2],
}

/// Nothing is divided by less than this.
const LEAST: f64 = 1e-9;

impl Cut {
    fn new(out: f64, into: f64, p: f64) -> Self {
        let mix = |a: f64, b: f64| a + (b - a) * p;
        let (low, high) = (out, 1.0 - into);
        let (a, m, b) = (mix(0.0, low), mix(low, high), mix(high, 1.0));
        let (c, d) = (mix(a, m), mix(m, b));
        Self { first: [a, c], middle: mix(c, d), second: [d, b] }
    }

    /// The lengths of the four handles: out and in of the first part, out and in of the second.
    fn handles(&self) -> [f64; 4] {
        let ([a, c], m, [d, b]) = (self.first, self.middle, self.second);
        [a, m - c, d - m, 1.0 - b]
    }

    /// The same as parts of the part they lie in.
    fn reaches(&self) -> [f64; 4] {
        let [a, b, c, d] = self.handles();
        let (first, second) = (self.middle.max(LEAST), (1.0 - self.middle).max(LEAST));
        [a / first, b / first, c / second, d / second].map(|n| n.clamp(LEAST, Ease::FARTHEST_REACH))
    }
}

/// The timing of both parts of a stretch that is cut where its curves are at `p`.
fn cut_timing(timing: Timing, p: f64) -> (Timing, Timing) {
    let (time, way) = timing.handles();
    let (time, way) = (Cut::new(time.0, time.1, p), Cut::new(way.0, way.1, p));
    let (t, w) = (time.handles(), way.handles());
    let average = [way.middle / time.middle.max(LEAST), (1.0 - way.middle) / (1.0 - time.middle).max(LEAST)];
    let pace = |i: usize| {
        let average = average[i / 2];
        if average > 0.0 { (w[i] / t[i].max(LEAST) / average).clamp(0.0, Ease::HIGHEST_PACE) } else { 0.0 }
    };
    let reach = time.reaches();
    let part = |i: usize| Timing {
        reach_out: reach[i],
        reach_in: reach[i + 1],
        pace_out: pace(i),
        pace_in: pace(i + 1),
    };
    (part(0), part(2))
}

/// The keyframes of `track` with a new one at `t`, on the curve that is there already, so that every moment
/// stays as it was. `None` without keyframes, or if there is one at `t`.
///
/// A smooth keyframe takes its slope from its neighbours, and the new one is a new neighbour. Wherever that would
/// bend the curve, the slope it had until now is written down, and the stretch becomes `hermite`. Before the
/// first keyframe and after the last one the curve is flat, and so it stays.
///
/// A stretch with handles of another length, or with a speed of its own, is cut into two that together are the same.
///
/// Two things cannot be kept to the last bit: a curve that swings past what a keyframe may hold, such as a speed below
/// 0 (the new one lies at the limit), and an angle that swings more than half a turn beyond the keyframes around it.
pub(crate) fn split(track: &Track, t: f64, id: KeyframeId) -> Option<Vec<Keyframe>> {
    let old = &track.keyframes;
    let (first, last) = (old.first()?, old.last()?);
    if old.iter().any(|k| k.t == t) {
        return None;
    }
    let kind = track.kind();
    let mut values = unwound(kind, old);
    let mut wanted: Vec<Option<Bend>> = (1..old.len()).map(|i| bend(kind, old, &values, i - 1)).collect();
    let paced = paced(track);
    let mut timing = None;
    let none = vec![0.0; values[0].len()];
    let flat = || Some(Bend { slopes: (none.clone(), none.clone()), reach: None, stale: (false, false) });
    let bends = |way: Way| matches!(way, Way::Smooth | Way::Hermite);

    let at = old.partition_point(|k| k.t < t);
    let (value, way) = if t < first.t {
        wanted.insert(0, flat().filter(|_| bends(first.interpolation)));
        (values[0].clone(), first.interpolation)
    } else if t > last.t {
        wanted.push(flat().filter(|_| bends(last.interpolation)));
        (values[old.len() - 1].clone(), last.interpolation)
    } else {
        let (a, b, way) = (&old[at - 1], &old[at], old[at - 1].interpolation);
        let (from, to) = (&values[at - 1], &values[at]);
        let (seconds, s) = (b.t - a.t, (t - a.t) / (b.t - a.t));
        // Where on the curves it is, and by how much the slopes of both parts change, because each part of the path
        // now takes another time than its share.
        let (mut u, mut factors) = (s, (1.0, 1.0));
        if let Some(paced) = paced.get(at - 1).and_then(Option::as_ref).filter(|paced| paced.timed) {
            let (time, gone) = paced.timing.curves();
            u = place(&paced.line, time, gone, s);
            factors = (u * seconds / (t - a.t), (1.0 - u) * seconds / (b.t - t));
            timing = Some(cut_timing(paced.timing, time.when(s)));
        }
        match (way, wanted[at - 1].take()) {
            (Way::Hold, _) => {
                wanted.insert(at, None);
                (from.clone(), way)
            }
            (_, Some(Bend { slopes: (out, into), reach, .. })) => {
                let (mut value, mut slope) = (Vec::new(), Vec::new());
                let (mut parts, mut by_hand, mut rate) = ([None, None], (1.0, 1.0), 1.0);
                if let Some((first, second)) = reach {
                    let time = rise(first, second);
                    u = time.when(s);
                    (by_hand, rate) = ((3.0 * first, 3.0 * second), time.slope(u).max(LEAST));
                    let [a, b, c, d] = Cut::new(first, second, u).reaches();
                    parts = [Some((a, b)), Some((c, d))];
                }
                for i in 0..from.len() {
                    let (v, d) = bent(from[i], to[i], out[i] * by_hand.0, into[i] * by_hand.1, seconds, u);
                    let held = within(kind, v);
                    value.push(held);
                    slope.push(if held == v { d / rate } else { 0.0 });
                }
                keep_apart(kind, &mut value);
                let times =
                    |slopes: &[f64], factor: f64| slopes.iter().map(|n| n * factor).collect::<Vec<_>>();
                let before = (times(&out, factors.0), times(&slope, factors.0));
                let after = (times(&slope, factors.1), times(&into, factors.1));
                wanted[at - 1] = Some(Bend { slopes: before, reach: parts[0], stale: (false, false) });
                wanted.insert(at, Some(Bend { slopes: after, reach: parts[1], stale: (false, false) }));
                (value, way)
            }
            (_, None) => {
                wanted.insert(at, None);
                let mut value: Vec<f64> =
                    from.iter().zip(to).map(|(a, b)| within(kind, a + (b - a) * u)).collect();
                keep_apart(kind, &mut value);
                (value, way)
            }
        }
    };
    let mut new = old.clone();
    new.insert(
        at,
        Keyframe {
            id,
            t,
            value: like(&first.value, &value),
            interpolation: if way == Way::Hermite { Way::Smooth } else { way },
            tangent_in: None,
            tangent_out: None,
            ease: Ease::default(),
        },
    );
    values.insert(at, value);

    write_slopes(kind, &mut new, &values, wanted);
    let ends = |i: usize| paced.get(i).and_then(Option::as_ref).filter(|paced| paced.timed).map(|p| p.timing);
    if let Some((before, after)) = timing {
        (new[at - 1].ease.reach_out, new[at + 1].ease.reach_in) =
            (Some(before.reach_out), Some(after.reach_in));
        // The way out of the new one is left open, so that it goes on as fast as the camera arrives, also after it moves.
        new[at].ease = Ease {
            reach_in: Some(before.reach_in),
            reach_out: Some(after.reach_out),
            pace_in: Some(before.pace_in),
            pace_out: None,
        };
        let first = &mut new[at - 1].ease;
        if first.pace_out.is_some() || must_say(old, &paced, at.checked_sub(2), first.pace_in) {
            first.pace_out = Some(before.pace_out);
        }
        let last = &mut new[at + 1].ease;
        if last.pace_in.is_some() || must_say(old, &paced, Some(at), last.pace_out) {
            last.pace_in = Some(after.pace_in);
        }
    } else if at == 0 && kind.has_path() {
        // Before the first one and after the last one the camera stood already. That must not reach into the track.
        new[1].ease.pace_in = None;
        new[1].ease.pace_out = ends(0).map_or(new[1].ease.pace_out, |timing| Some(timing.pace_out));
    } else if at == old.len() && kind.has_path() {
        new[at - 1].ease.pace_out = None;
        let last = at.checked_sub(2).and_then(ends);
        new[at - 1].ease.pace_in = last.map_or(new[at - 1].ease.pace_in, |timing| Some(timing.pace_in));
    }
    Some(new)
}

/// Writes slopes down wherever a stretch would not have those that are `wanted` by itself.
pub(crate) fn write_slopes(
    kind: TrackKind,
    new: &mut [Keyframe],
    values: &[Vec<f64>],
    wanted: Vec<Option<Bend>>,
) {
    let Some(shape) = new.first().map(|k| k.value) else { return };
    // The slopes that everything has now, against those it should have.
    let now: Vec<_> = (1..new.len()).map(|i| bend(kind, new, values, i - 1)).collect();
    for (i, (now, wanted)) in now.into_iter().zip(wanted).enumerate() {
        let (Some(now), Some(wanted)) = (now, wanted) else { continue };
        let ((out, into), (now_out, now_into)) = (&wanted.slopes, &now.slopes);
        if !same(now_out, out) || !same(now_into, into) || now.reach != wanted.reach {
            new[i].interpolation = Way::Hermite;
            // A side that has the right slope by itself keeps it by itself. Written down, it would not follow when the
            // keyframes around it move, and the other side of its keyframe would.
            if !same(now_out, out) || now.stale.0 {
                new[i].tangent_out = Some(like(&shape, out));
            }
            if !same(now_into, into) || now.stale.1 {
                new[i + 1].tangent_in = Some(like(&shape, into));
            }
            if !kind.has_path() {
                new[i].ease.reach_out = wanted.reach.map(|(out, _)| out);
                new[i + 1].ease.reach_in = wanted.reach.map(|(_, into)| into);
            }
        }
    }
}

/// After keyframes between `until` and `from` have changed: every stretch up to `until` and every one after `from` gets
/// the slopes back that it had in `old`. Both moments have a keyframe, see [`split`]. Not for tracks with a path.
pub(crate) fn keep_outside(track: &mut Track, old: &[Keyframe], until: Option<f64>, from: Option<f64>) {
    let kind = track.kind();
    let (before, after) = (unwound(kind, old), unwound(kind, &track.keyframes));
    let new = &mut track.keyframes;
    let wanted = (1..new.len()).map(|i| {
        let (a, b) = (&new[i - 1], &new[i]);
        let outside =
            until.is_some_and(|t| b.t < t + SAME_MOMENT) || from.is_some_and(|t| a.t > t - SAME_MOMENT);
        let was = old.windows(2).position(|k| k[0].id == a.id && k[1].id == b.id).filter(|_| outside)?;
        bend(kind, old, &before, was)
    });
    let wanted = wanted.collect();
    write_slopes(kind, new, &after, wanted);
}

/// Whether the value stays the same from the keyframe at `from` until `to`.
pub(crate) fn stands(track: &Track, from: f64, to: f64) -> bool {
    let (kind, keys) = (track.kind(), &track.keyframes);
    let values = unwound(kind, keys);
    let during = |i: &usize| keys[*i].t > from - SAME_MOMENT && keys[*i].t < to - SAME_MOMENT;
    let Some(first) = (0..keys.len()).find(during) else { return true };
    (first..keys.len()).filter(during).all(|i| {
        let goes_on = i + 1 == keys.len()
            || keys[i].interpolation == Way::Hold
            || same(&values[i], &values[i + 1])
                && bend(kind, keys, &values, i).is_none_or(|bend| {
                    bend.slopes.0.iter().chain(&bend.slopes.1).all(|n| n.abs() < SAME_SLOPE)
                });
        goes_on && same(&values[i], &values[first])
    })
}

/// Whether the speed at an outer end of a cut stretch has to be written down so that it stays, though nobody chose it.
/// `beside` is the stretch on the other side of that keyframe, if there is one, and `other` the speed that was chosen there.
fn must_say(keys: &[Keyframe], paced: &[Option<Paced>], beside: Option<usize>, other: Option<f64>) -> bool {
    match beside.filter(|i| i + 1 < keys.len() && keys[*i].interpolation != Way::Hold) {
        // The path itself said how fast it was, and this path is another one now.
        None => true,
        // The same if both sides met in the middle of what their paths have. One of them is enough: the other follows.
        Some(i) => other.is_none() && paced.get(i).and_then(Option::as_ref).is_some_and(|paced| paced.timed),
    }
}

/// The numbers of each keyframe, with angles that go the near way from one to the next.
pub(crate) fn unwound(kind: TrackKind, keyframes: &[Keyframe]) -> Vec<Vec<f64>> {
    let mut values: Vec<Vec<f64>> = keyframes.iter().map(|k| numbers(&k.value)).collect();
    for &angle in angles(kind) {
        for i in 1..values.len() {
            values[i][angle] = nearest_turn(values[i - 1][angle], values[i][angle]);
        }
    }
    values
}

fn same(a: &[f64], b: &[f64]) -> bool {
    a.iter().zip(b).all(|(a, b)| (a - b).abs() <= SAME_SLOPE * b.abs().max(1.0))
}

/// Of the stretch after keyframe `i`. `None` if it does not bend.
pub(crate) fn bend(kind: TrackKind, keyframes: &[Keyframe], values: &[Vec<f64>], i: usize) -> Option<Bend> {
    let own = |i: usize| -> Vec<f64> {
        if i == 0 || i + 1 == keyframes.len() {
            return vec![0.0; values[i].len()];
        }
        let seconds = keyframes[i + 1].t - keyframes[i - 1].t;
        values[i + 1].iter().zip(&values[i - 1]).map(|(after, before)| (after - before) / seconds).collect()
    };
    match keyframes[i].interpolation {
        Way::Hold | Way::Linear => None,
        Way::Smooth => Some(Bend {
            slopes: (own(i), own(i + 1)),
            reach: None,
            stale: (keyframes[i].tangent_out.is_some(), keyframes[i + 1].tangent_in.is_some()),
        }),
        Way::Hermite => {
            let (out, into) = (keyframes[i].ease.reach_out, keyframes[i + 1].ease.reach_in);
            let pulled = !kind.has_path() && (out.is_some() || into.is_some());
            Some(Bend {
                slopes: (
                    keyframes[i].tangent_out.as_ref().map_or_else(|| own(i), numbers),
                    keyframes[i + 1].tangent_in.as_ref().map_or_else(|| own(i + 1), numbers),
                ),
                reach: pulled.then(|| reaches(out.unwrap_or(REACH), into.unwrap_or(REACH))),
                stale: (false, false),
            })
        }
    }
}

/// Value and slope at `s`, from 0 to 1, of a bent stretch that takes `seconds`.
fn bent(a: f64, b: f64, out: f64, into: f64, seconds: f64, s: f64) -> (f64, f64) {
    let (out, into, change) = (out * seconds, into * seconds, b - a);
    let (c2, c3) = (3.0 * change - 2.0 * out - into, out + into - 2.0 * change);
    (a + s * (out + s * (c2 + s * c3)), (out + s * (2.0 * c2 + s * 3.0 * c3)) / seconds)
}

/// A keyframe of fog needs its end behind its start, wherever the curves of the two cross.
fn keep_apart(kind: TrackKind, value: &mut [f64]) {
    if let (TrackKind::Fog, [start, end]) = (kind, value)
        && *end <= *start
    {
        (*start, *end) = apart(*start, *end);
    }
}

/// Which of the numbers go round.
pub(crate) const fn angles(kind: TrackKind) -> &'static [usize] {
    match kind {
        TrackKind::Roll => &[0],
        TrackKind::Camera => &[3],
        TrackKind::TrackEntity => &[3, 5],
        _ => &[],
    }
}

/// The same slope for a curve that takes `factor` times as long.
pub(crate) fn slower(slope: &KeyframeValue, factor: f64) -> KeyframeValue {
    like(slope, &numbers(slope).iter().map(|n| n / factor).collect::<Vec<_>>())
}

pub(crate) fn numbers(value: &KeyframeValue) -> Vec<f64> {
    match *value {
        KeyframeValue::Number(n) => vec![n],
        KeyframeValue::Camera { pos: [x, y, z], yaw, pitch } => vec![x, y, z, yaw, pitch],
        KeyframeValue::TrackEntity { offset: [x, y, z], yaw, pitch, roll } => {
            vec![x, y, z, yaw, pitch, roll]
        }
        KeyframeValue::Orbit { radius, height, degrees_per_second } => {
            vec![radius, height, degrees_per_second]
        }
        KeyframeValue::CameraShake { intensity, frequency } => vec![intensity, frequency],
        KeyframeValue::Fog { start, end } => vec![start, end],
        KeyframeValue::Color { red, green, blue } => vec![red, green, blue],
        KeyframeValue::Weather { rain, thunder } => vec![rain, thunder],
    }
}

/// `n` in the shape of another value.
pub(crate) fn like(shape: &KeyframeValue, n: &[f64]) -> KeyframeValue {
    match shape {
        KeyframeValue::Number(_) => KeyframeValue::Number(n[0]),
        KeyframeValue::Camera { .. } => {
            KeyframeValue::Camera { pos: [n[0], n[1], n[2]], yaw: n[3], pitch: n[4] }
        }
        KeyframeValue::TrackEntity { .. } => {
            KeyframeValue::TrackEntity { offset: [n[0], n[1], n[2]], yaw: n[3], pitch: n[4], roll: n[5] }
        }
        KeyframeValue::Orbit { .. } => {
            KeyframeValue::Orbit { radius: n[0], height: n[1], degrees_per_second: n[2] }
        }
        KeyframeValue::CameraShake { .. } => KeyframeValue::CameraShake { intensity: n[0], frequency: n[1] },
        KeyframeValue::Fog { .. } => KeyframeValue::Fog { start: n[0], end: n[1] },
        KeyframeValue::Color { .. } => KeyframeValue::Color { red: n[0], green: n[1], blue: n[2] },
        KeyframeValue::Weather { .. } => KeyframeValue::Weather { rain: n[0], thunder: n[1] },
    }
}
