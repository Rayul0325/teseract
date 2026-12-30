//! What a curve looks like, for whoever draws it.

use serde::Serialize;
use teseract_core::{Interpolation, KeyframeId, KeyframeValue, Track, TrackKind};

use crate::curve::{Curve, REACH, Shape, in_order, reaches};
use crate::pace::{BLOCKS_PER_DEGREE, Paced, place, stretches};
use crate::split::{angles, numbers};

/// The curves of a track between two keyframes.
#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct Graph {
    /// From one keyframe to the next, by time.
    pub stretches: Vec<GraphStretch>,
}

/// What the speed of a camera counts.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum GraphUnit {
    /// It mostly goes somewhere.
    Blocks,
    /// It mostly turns.
    Degrees,
}

/// The way from one keyframe to the next.
#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct GraphStretch {
    /// The keyframe where it begins.
    pub from: KeyframeId,
    /// The keyframe where it ends.
    pub to: KeyframeId,
    /// At even steps of time, both ends included.
    pub points: Vec<GraphPoint>,
    /// What `speed` counts, per second. `None` if there is no path, or no movement on it.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub unit: Option<GraphUnit>,
    /// The average speed. A pace of 1 is this.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub average: Option<f64>,
    /// How it leaves the first keyframe. `None` if it waits.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub leaves: Option<GraphSide>,
    /// How it arrives at the second one. `None` if it waits.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub arrives: Option<GraphSide>,
}

/// One moment of a stretch.
#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct GraphPoint {
    /// Seconds of the video.
    pub t: f64,
    /// The numbers of the value, in the order in which a keyframe has them. Angles go on beyond a whole turn.
    pub values: Vec<f64>,
    /// How fast the camera goes along its path.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub speed: Option<f64>,
}

/// One end of a stretch, as it counts, whether somebody chose it or not.
#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct GraphSide {
    /// Change per second of each number.
    pub slopes: Vec<f64>,
    /// How far the handle reaches, as a part of the stretch.
    pub reach: f64,
    /// Speed along the path as a part of the average.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub pace: Option<f64>,
}

/// One curve for each number of the value, in the same order. Empty without keyframes.
pub(crate) fn curves(track: &Track) -> Vec<Curve> {
    fn nth<const N: usize>(value: &KeyframeValue) -> Option<f64> {
        numbers(value).get(N).copied()
    }
    const NTH: [fn(&KeyframeValue) -> Option<f64>; 6] =
        [nth::<0>, nth::<1>, nth::<2>, nth::<3>, nth::<4>, nth::<5>];
    let kind = track.kind();
    let of = |(i, pick): (usize, &fn(&KeyframeValue) -> Option<f64>)| {
        let shape = match kind {
            TrackKind::Speed => Shape::NotNegative,
            _ if angles(kind).contains(&i) => Shape::Angle,
            _ => Shape::Plain,
        };
        Curve::new(track, shape, *pick)
    };
    NTH.iter().enumerate().map_while(of).collect()
}

/// How the camera goes from each keyframe to the next. Empty for a track without a path.
pub(crate) fn paced(track: &Track) -> Vec<Option<Paced>> {
    if !track.kind().has_path() {
        return Vec::new();
    }
    paced_by(track, &curves(track))
}

fn paced_by(track: &Track, curves: &[Curve]) -> Vec<Option<Paced>> {
    let curves: Vec<&Curve> = curves.iter().collect();
    // The place comes first in both kinds of value that have one.
    let (places, angles) = curves.split_at(3.min(curves.len()));
    stretches(track, places, angles, false)
}

impl Graph {
    /// `steps` is how many parts each stretch is drawn in.
    pub fn new(track: &Track, from: KeyframeId, to: KeyframeId, steps: u32) -> Self {
        let (keys, curves) = (in_order(track), curves(track));
        let paced = if track.kind().has_path() { paced_by(track, &curves) } else { Vec::new() };
        let place = |id: KeyframeId| keys.iter().position(|k| k.id == id);
        let (first, last) = (place(from).unwrap_or(keys.len()), place(to).unwrap_or(0));
        // One unit for all that is shown: whatever the camera does more.
        let shares = paced.iter().take(last).skip(first).flatten().map(|paced| paced.line.shares());
        let (goes, turns) = shares.fold((0.0, 0.0), |(goes, turns), (a, b)| (goes + a, turns + b));
        let (unit, scale) = if turns > goes {
            (GraphUnit::Degrees, 1.0 / BLOCKS_PER_DEGREE)
        } else {
            (GraphUnit::Blocks, 1.0)
        };
        let mut paced = paced.into_iter();
        let mut all = Vec::new();
        for (i, pair) in keys.windows(2).enumerate() {
            let paced = paced.next().flatten();
            if i < first || i >= last {
                continue;
            }
            let (a, b) = (pair[0], pair[1]);
            let seconds = b.t - a.t;
            let waits = a.interpolation == Interpolation::Hold;
            let timing = paced.as_ref().map(|paced| paced.timing.curves());
            let point = |step: u32| {
                let part = f64::from(step) / f64::from(steps.max(1));
                let (mut u, mut speed) = (part, None);
                if let (Some(paced), Some((time, way))) = (&paced, timing) {
                    let average = paced.line.length / seconds * scale;
                    if paced.timed {
                        let p = time.when(part);
                        u = place_of(paced, part);
                        let (out, into) = (paced.timing.pace_out, paced.timing.pace_in);
                        let now = way.slope(p).max(0.0) / time.slope(p).max(f64::MIN_POSITIVE);
                        // Two handles as long as the stretch make one moment endlessly fast. Nobody could draw that.
                        speed = Some(now.min(out.max(into).max(100.0)) * average);
                    } else {
                        speed = Some(paced.line.speed(part) / seconds * scale);
                    }
                }
                let values = curves.iter().map(|curve| curve.on(i, u)).collect();
                GraphPoint { t: a.t + seconds * part, values, speed }
            };
            let points = (0..=steps.max(1)).map(point).collect();
            let hand = (a.ease.reach_out.unwrap_or(REACH), b.ease.reach_in.unwrap_or(REACH));
            let bent = track.kind().has_path() || a.interpolation == Interpolation::Hermite;
            let reach = if bent { reaches(hand.0, hand.1) } else { (REACH, REACH) };
            let side = |end: f64, reach: f64, pace: Option<f64>| {
                let slopes = curves.iter().map(|curve| curve.slope_at_end(i, end) / seconds).collect();
                (!waits).then_some(GraphSide { slopes, reach, pace })
            };
            let pace = paced.as_ref().map(|paced| (paced.timing.pace_out, paced.timing.pace_in));
            all.push(GraphStretch {
                from: a.id,
                to: b.id,
                points,
                unit: paced.as_ref().map(|_| unit),
                average: paced.as_ref().map(|paced| paced.line.length / seconds * scale),
                leaves: side(0.0, reach.0, pace.map(|pace| pace.0)),
                arrives: side(1.0, reach.1, pace.map(|pace| pace.1)),
            });
        }
        Self { stretches: all }
    }
}

fn place_of(paced: &Paced, part: f64) -> f64 {
    let (time, way) = paced.timing.curves();
    place(&paced.line, time, way, part)
}
