//! How fast a camera goes along its path. The keyframes and their slopes make the path; this only says when the camera is
//! where on it.
//!
//! The distance along the path is one more number that goes from 0 to the length of the stretch, joined like any
//! other: with a slope at both ends, the speed, and with handles that reach a part of the time.

use teseract_core::{Interpolation, Keyframe, Track};

use crate::curve::{Cubic, Curve, REACH, excess, first_true, in_order, reaches, rise};

/// How much of a block a camera goes that only turns by one degree: half a turn is one block. So a camera that stays in its
/// place still has a way to go, one that drifts by a hair while it turns is not timed by that hair alone, and for one that
/// flies the turn hardly counts. There is no point where one measure jumps to another.
pub(crate) const BLOCKS_PER_DEGREE: f64 = 1.0 / 180.0;
/// Below this length the camera neither moves nor turns.
const STILL: f64 = 1e-9;
/// Into how many pieces a stretch is cut to measure it, besides the places where a number of it turns round.
const PIECES: u32 = 32;
/// The places and weights of Gauss and Legendre for five points between -1 and 1.
const POINTS: [(f64, f64); 5] = [
    (-0.906_179_845_938_664, 0.236_926_885_056_189_1),
    (-0.538_469_310_105_683_1, 0.478_628_670_499_366_5),
    (0.0, 0.568_888_888_888_888_9),
    (0.538_469_310_105_683_1, 0.478_628_670_499_366_5),
    (0.906_179_845_938_664, 0.236_926_885_056_189_1),
];

/// The way of the camera from one keyframe to the next, over 0 to 1, and how long it is.
#[derive(Clone)]
pub(crate) struct Line {
    /// The place, then the angles, in blocks.
    parts: Vec<Cubic>,
    /// How many of them are the place.
    places: usize,
    /// Places between 0 and 1, and the length up to there.
    marks: Vec<(f64, f64)>,
    pub(crate) length: f64,
}

impl Line {
    /// `None` if the camera neither moves nor turns.
    pub(crate) fn new(places: Vec<Cubic>, angles: Vec<Cubic>) -> Option<Self> {
        let count = places.len();
        let mut parts = places;
        parts.extend(angles.into_iter().map(|Cubic(c)| Cubic(c.map(|c| c * BLOCKS_PER_DEGREE))));
        // Where a camera on a straight line turns back its speed has a corner, so no piece may go across.
        let mut cuts: Vec<f64> = parts.iter().flat_map(|part| part.turning_points()).collect();
        cuts.extend((0..=PIECES).map(|i| f64::from(i) / f64::from(PIECES)));
        cuts.sort_by(f64::total_cmp);
        cuts.dedup();
        let mut line = Self { parts, places: count, marks: Vec::with_capacity(cuts.len()), length: 0.0 };
        let mut before = 0.0;
        for cut in cuts {
            line.length += line.between(before, cut);
            line.marks.push((cut, line.length));
            before = cut;
        }
        Some(line).filter(|line| line.length >= STILL)
    }

    /// How far it goes and how far it turns, both in blocks.
    pub(crate) fn shares(&self) -> (f64, f64) {
        let (places, angles) = self.parts.split_at(self.places);
        let length = |parts: &[Cubic]| -> f64 {
            self.marks.windows(2).map(|pair| between(parts, pair[0].0, pair[1].0)).sum()
        };
        (length(places), length(angles))
    }

    /// How fast the place changes at `u`.
    pub(crate) fn speed(&self, u: f64) -> f64 {
        speed(&self.parts, u)
    }

    fn between(&self, from: f64, to: f64) -> f64 {
        between(&self.parts, from, to)
    }

    /// Where on the way the camera is after this part of its length.
    fn place(&self, part: f64) -> f64 {
        let gone = part * self.length;
        if part <= 0.0 {
            return 0.0;
        }
        if part >= 1.0 {
            return 1.0;
        }
        let i = self.marks.partition_point(|(_, length)| *length < gone);
        let (Some((from, before)), Some((to, _))) =
            (i.checked_sub(1).and_then(|i| self.marks.get(i)), self.marks.get(i))
        else {
            return part;
        };
        first_true(*from, *to, |u| before + self.between(*from, u) >= gone)
    }
}

fn speed(parts: &[Cubic], u: f64) -> f64 {
    parts.iter().map(|part| part.slope(u)).map(|slope| slope * slope).sum::<f64>().sqrt()
}

/// The length from one place to another.
fn between(parts: &[Cubic], from: f64, to: f64) -> f64 {
    let (half, middle) = ((to - from) / 2.0, (to + from) / 2.0);
    POINTS.iter().map(|(at, weight)| weight * speed(parts, middle + half * at)).sum::<f64>() * half
}

/// How the camera leaves one keyframe and arrives at the next, as parts of the time and of the average speed.
#[derive(Debug, Clone, Copy, PartialEq)]
pub(crate) struct Timing {
    pub reach_out: f64,
    pub reach_in: f64,
    pub pace_out: f64,
    pub pace_in: f64,
}

impl Timing {
    /// How far the handles reach in time and along the way, as parts of both.
    ///
    /// At a high speed a handle would lead farther than the way goes. Then both get shorter in time as well, so that the
    /// camera still has at both ends the speed that it should have.
    pub(crate) fn handles(self) -> ((f64, f64), (f64, f64)) {
        let (out, into) = reaches(self.reach_out, self.reach_in);
        let (gone_out, gone_into) = (self.pace_out * out, self.pace_in * into);
        let by = excess(gone_out, gone_into).max(1.0);
        ((out / by, into / by), (gone_out / by, gone_into / by))
    }

    /// The part of the time and the part of the way, over 0 to 1. Neither ever goes back.
    pub(crate) fn curves(self) -> (Cubic, Cubic) {
        let (time, way) = self.handles();
        (rise(time.0, time.1), rise(way.0, way.1))
    }
}

/// One stretch whose speed somebody has chosen.
#[derive(Clone)]
struct Stretch {
    start: f64,
    length: f64,
    line: Line,
    time: Cubic,
    way: Cubic,
}

/// What has to be known of a stretch to change or to draw it.
pub(crate) struct Paced {
    pub line: Line,
    /// Also what nobody has chosen.
    pub timing: Timing,
    /// Whether somebody has chosen anything here or at a keyframe it touches. Otherwise the camera follows the curves as
    /// they are.
    pub timed: bool,
}

/// The moments at which the curves of a camera have to be asked.
#[derive(Clone, Default)]
pub(crate) struct Pace {
    /// By time.
    stretches: Vec<Stretch>,
}

impl Pace {
    /// `places` and `angles` are the curves of the track, made from all of its keyframes.
    pub(crate) fn new(track: &Track, places: &[&Curve], angles: &[&Curve]) -> Self {
        let keys = in_order(track);
        let stretches = stretches(track, places, angles, true).into_iter().zip(keys.windows(2)).filter_map(
            |(paced, pair)| {
                let Paced { line, timing, .. } = paced?;
                let (time, way) = timing.curves();
                Some(Stretch { start: pair[0].t, length: pair[1].t - pair[0].t, line, time, way })
            },
        );
        Self { stretches: stretches.collect() }
    }

    /// When the camera would be, without a chosen speed, where it is at `t`.
    pub(crate) fn moment(&self, t: f64) -> f64 {
        let i = self.stretches.partition_point(|s| s.start <= t);
        let Some(stretch) = i.checked_sub(1).and_then(|i| self.stretches.get(i)) else { return t };
        let part = (t - stretch.start) / stretch.length;
        if part >= 1.0 {
            return t;
        }
        stretch.start + stretch.length * place(&stretch.line, stretch.time, stretch.way, part)
    }
}

/// Where on its way the camera is after a part of the time.
pub(crate) fn place(line: &Line, time: Cubic, way: Cubic, part: f64) -> f64 {
    line.place(way.value(time.when(part)))
}

/// A stretch before it is known how fast the camera is at its ends.
struct Raw<'a> {
    from: &'a Keyframe,
    to: &'a Keyframe,
    seconds: f64,
    waits: bool,
    timed: bool,
    line: Option<Line>,
}

impl Raw<'_> {
    /// The speed that the path itself has at the beginning (0) or the end (1). 0 if the camera stands still.
    fn own(&self, end: f64) -> f64 {
        self.line.as_ref().map_or(0.0, |line| line.speed(end) / self.seconds)
    }

    fn chosen(&self, end: f64) -> Option<f64> {
        if end == 0.0 { self.from.ease.pace_out } else { self.to.ease.pace_in }
    }

    /// The speed at one end. If nobody chose it, it is that on the other side of the keyframe, on `beside`, so that the
    /// camera does not jerk there, whatever moves later.
    fn speed(&self, end: f64, beside: Option<&Self>) -> f64 {
        let average = |raw: &Self| raw.line.as_ref().map_or(0.0, |line| line.length / raw.seconds);
        if let Some(pace) = self.chosen(end) {
            return pace * average(self);
        }
        // Where the camera waits there is no other side: what follows is a cut.
        let Some(beside) = beside.filter(|raw| !raw.waits) else { return self.own(end) };
        let other = 1.0 - end;
        if beside.line.is_none() {
            return 0.0;
        }
        match beside.chosen(other) {
            Some(pace) => pace * average(beside),
            None if !beside.timed => beside.own(other),
            // Nobody has chosen either. A smooth path has the same speed on both sides, any other meets in the middle.
            None => (self.own(end) + beside.own(other)) / 2.0,
        }
    }
}

/// Every stretch from a keyframe to the next. `None` where the camera waits or stays as it is, and, if `only_timed`, where
/// nobody has chosen a speed: measuring a path takes a while, and most of them need it only to be drawn.
pub(crate) fn stretches(
    track: &Track,
    places: &[&Curve],
    angles: &[&Curve],
    only_timed: bool,
) -> Vec<Option<Paced>> {
    let keys = in_order(track);
    let mut raws: Vec<Raw> = keys
        .windows(2)
        .map(|pair| Raw {
            from: pair[0],
            to: pair[1],
            seconds: pair[1].t - pair[0].t,
            waits: pair[0].interpolation == Interpolation::Hold,
            timed: false,
            line: None,
        })
        .collect();
    let timed: Vec<bool> = (0..raws.len())
        .map(|i| {
            let (from, to) = (raws[i].from.ease, raws[i].to.ease);
            // A speed that was chosen beside a stretch reaches into it.
            let before = i > 0 && !raws[i - 1].waits && from.pace_in.is_some();
            let after = raws.get(i + 1).is_some_and(|next| !next.waits) && to.pace_out.is_some();
            let own = [from.reach_out, from.pace_out, to.reach_in, to.pace_in];
            !raws[i].waits && (before || after || own.iter().any(Option::is_some))
        })
        .collect();
    if only_timed && !timed.contains(&true) {
        return raws.iter().map(|_| None).collect();
    }
    let all = |curves: &[&Curve]| -> Vec<Vec<Cubic>> {
        curves.iter().map(|curve| curve.cubics().collect()).collect()
    };
    let (places, angles) = (all(places), all(angles));
    let nth =
        |curves: &[Vec<Cubic>], i: usize| curves.iter().filter_map(|curve| curve.get(i).copied()).collect();
    for (i, raw) in raws.iter_mut().enumerate() {
        raw.timed = timed[i];
        let near = i.saturating_sub(1)..(i + 2).min(timed.len());
        if !raw.waits && (!only_timed || timed[near].contains(&true)) {
            raw.line = Line::new(nth(&places, i), nth(&angles, i));
        }
    }
    let timing = |i: usize| {
        let raw = &raws[i];
        let average = raw.line.as_ref().filter(|_| raw.timed || !only_timed)?.length / raw.seconds;
        let speed = |end: f64, beside: Option<&Raw>| {
            if raw.timed { raw.speed(end, beside) } else { raw.own(end) }
        };
        Some(Timing {
            reach_out: raw.from.ease.reach_out.unwrap_or(REACH),
            reach_in: raw.to.ease.reach_in.unwrap_or(REACH),
            pace_out: speed(0.0, i.checked_sub(1).and_then(|i| raws.get(i))) / average,
            pace_in: speed(1.0, raws.get(i + 1)) / average,
        })
    };
    let timings: Vec<Option<Timing>> = (0..raws.len()).map(timing).collect();
    let paced = |(raw, timing): (Raw, Option<Timing>)| {
        Some(Paced { line: raw.line?, timing: timing?, timed: raw.timed })
    };
    raws.into_iter().zip(timings).map(paced).collect()
}
