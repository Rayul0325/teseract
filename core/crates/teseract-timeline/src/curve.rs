//! One number that changes over time, and its integral.

use teseract_core::{Interpolation, Keyframe, KeyframeValue, Track};

use crate::angle::nearest_turn;

/// One keyframe of one number.
#[derive(Clone, Copy)]
struct Key {
    t: f64,
    value: f64,
    way: Interpolation,
    slope_in: Option<f64>,
    slope_out: Option<f64>,
    reach_in: Option<f64>,
    reach_out: Option<f64>,
}

/// How far a handle reaches that nobody has pulled: then time runs evenly along the curve.
pub(crate) const REACH: f64 = 1.0 / 3.0;

/// The keyframes by time, never two at the same time. Already so in every scene made here. A file changed by hand must
/// not break the calculation.
pub(crate) fn in_order(track: &Track) -> Vec<&Keyframe> {
    let mut keys: Vec<&Keyframe> = track.keyframes.iter().collect();
    keys.sort_by(|a, b| a.t.total_cmp(&b.t));
    keys.dedup_by(|a, b| a.t == b.t);
    keys
}

/// The reach of the two handles of a stretch, made shorter if time would run backwards between them.
///
/// The speed of time along the curve is `3 ((1-p)² a + 2p(1-p) (1-a-b) + p² b)`. That is nowhere below 0 exactly if
/// `1 - a - b >= -√(ab)`. Both sides grow alike with the handles, so dividing by the excess is enough.
pub(crate) fn reaches(out: f64, into: f64) -> (f64, f64) {
    let by = excess(out, into);
    if by > 1.0 { (out / by, into / by) } else { (out, into) }
}

/// How many times too long two handles are. Up to 1 they fit.
pub(crate) fn excess(out: f64, into: f64) -> f64 {
    out + into - (out * into).sqrt()
}

/// From 0 to 1 with handles that end at `out` and at `1 - into`.
pub(crate) fn rise(out: f64, into: f64) -> Cubic {
    let (first, second) = (3.0 * out, 3.0 * (1.0 - into));
    Cubic([0.0, first, second - 2.0 * first, 1.0 + first - second])
}

/// What a curve does besides joining its keyframes.
#[derive(Clone, Copy, PartialEq)]
pub(crate) enum Shape {
    /// Nothing.
    Plain,
    /// Neighbouring keyframes are joined the near way round.
    Angle,
    /// Never below 0, even where the curve overshoots.
    NotNegative,
}

/// Before the first keyframe the first value holds, after the last one the last value.
#[derive(Clone)]
pub(crate) struct Curve {
    segments: Vec<Segment>,
    first: (f64, f64),
    last: (f64, f64),
    not_negative: bool,
    /// The integral from second 0 to the start of each segment, then to the last keyframe.
    sums: Vec<f64>,
}

impl Curve {
    /// The curve of one number of a track. `None` without keyframes.
    pub(crate) fn new(track: &Track, shape: Shape, pick: fn(&KeyframeValue) -> Option<f64>) -> Option<Self> {
        // Along a path the reach belongs to the speed of the camera, see `pace.rs`.
        let reaches = !track.kind().has_path();
        let mut keys: Vec<Key> = in_order(track)
            .into_iter()
            .filter_map(|k| {
                Some(Key {
                    t: k.t,
                    value: pick(&k.value)?,
                    way: k.interpolation,
                    slope_in: k.tangent_in.as_ref().and_then(pick),
                    slope_out: k.tangent_out.as_ref().and_then(pick),
                    reach_in: k.ease.reach_in.filter(|_| reaches),
                    reach_out: k.ease.reach_out.filter(|_| reaches),
                })
            })
            .collect();
        if shape == Shape::Angle {
            for i in 1..keys.len() {
                keys[i].value = nearest_turn(keys[i - 1].value, keys[i].value);
            }
        }
        Self::join(&keys, shape == Shape::NotNegative)
    }

    fn join(keys: &[Key], not_negative: bool) -> Option<Self> {
        let (first, last) = (keys.first()?, keys.last()?);
        let own_slope = |i: usize| match (i.checked_sub(1).and_then(|i| keys.get(i)), keys.get(i + 1)) {
            (Some(before), Some(after)) => (after.value - before.value) / (after.t - before.t),
            _ => 0.0,
        };
        let segments: Vec<Segment> = keys
            .windows(2)
            .enumerate()
            .map(|(i, pair)| {
                let (a, b) = (&pair[0], &pair[1]);
                let length = b.t - a.t;
                let change = b.value - a.value;
                let bend = |out: f64, into: f64| {
                    let (out, into) = (out * length, into * length);
                    [a.value, out, 3.0 * change - 2.0 * out - into, out + into - 2.0 * change]
                };
                let (mut by_hand, mut time) = ((1.0, 1.0), None);
                if a.way == Interpolation::Hermite && (a.reach_out.is_some() || b.reach_in.is_some()) {
                    let (out, into) =
                        self::reaches(a.reach_out.unwrap_or(REACH), b.reach_in.unwrap_or(REACH));
                    by_hand = (3.0 * out, 3.0 * into);
                    time = Some(rise(out, into));
                }
                let cubic = match a.way {
                    Interpolation::Hold => [a.value, 0.0, 0.0, 0.0],
                    Interpolation::Linear => [a.value, change, 0.0, 0.0],
                    Interpolation::Smooth => bend(own_slope(i), own_slope(i + 1)),
                    Interpolation::Hermite => bend(
                        a.slope_out.unwrap_or_else(|| own_slope(i)) * by_hand.0,
                        b.slope_in.unwrap_or_else(|| own_slope(i + 1)) * by_hand.1,
                    ),
                };
                Segment::new(a.t, length, Cubic(cubic), time, not_negative)
            })
            .collect();
        let floor = |v: f64| if not_negative { v.max(0.0) } else { v };
        let (first, last) = ((first.t, floor(first.value)), (last.t, floor(last.value)));
        let mut sums = vec![first.0 * first.1];
        let mut sum = first.0 * first.1;
        for segment in &segments {
            let part = segment.integral(1.0);
            sum += if not_negative { part.max(0.0) } else { part };
            sums.push(sum);
        }
        Some(Self { segments, first, last, not_negative, sums })
    }

    /// The segment `t` lies in, and how far along it is, from 0 to 1. `t` must be between the first and the
    /// last keyframe.
    fn locate(&self, t: f64) -> Option<(usize, &Segment, f64)> {
        let i = self.segments.partition_point(|s| s.start <= t).checked_sub(1)?;
        let segment = self.segments.get(i)?;
        Some((i, segment, (t - segment.start) / segment.length))
    }

    pub(crate) fn value(&self, t: f64) -> f64 {
        if t <= self.first.0 {
            return self.first.1;
        }
        if t >= self.last.0 {
            return self.last.1;
        }
        let value =
            self.locate(t).map_or(self.first.1, |(_, segment, s)| segment.cubic.value(segment.along(s)));
        if self.not_negative { value.max(0.0) } else { value }
    }

    /// The integral from second 0 to `t`, from the formula of the curve.
    pub(crate) fn integral(&self, t: f64) -> f64 {
        if t <= self.first.0 {
            return t * self.first.1;
        }
        if t >= self.last.0 {
            return self.sum_at_last() + (t - self.last.0) * self.last.1;
        }
        self.locate(t).map_or(0.0, |(i, segment, s)| self.sums[i] + segment.integral(s))
    }

    /// The value on the stretch `i` after the part `s` of its time.
    pub(crate) fn on(&self, i: usize, s: f64) -> f64 {
        let value =
            self.segments.get(i).map_or(self.first.1, |segment| segment.cubic.value(segment.along(s)));
        if self.not_negative { value.max(0.0) } else { value }
    }

    /// How much the value changes, over the whole time of the stretch `i`, at its beginning (0) or its end (1).
    pub(crate) fn slope_at_end(&self, i: usize, end: f64) -> f64 {
        self.segments.get(i).map_or(0.0, |segment| {
            segment.cubic.slope(end) / segment.time.map_or(1.0, |time| time.slope(end))
        })
    }

    /// The way between two neighbouring keyframes, over 0 to 1.
    pub(crate) fn cubics(&self) -> impl Iterator<Item = Cubic> {
        self.segments.iter().map(|segment| segment.cubic)
    }

    fn sum_at_last(&self) -> f64 {
        self.sums.last().copied().unwrap_or_default()
    }

    /// The first moment the integral is at least `sum`. Only for curves that are never negative.
    /// `None` if it never gets there.
    pub(crate) fn when_integral_is(&self, sum: f64) -> Option<f64> {
        if sum <= 0.0 {
            return Some(0.0);
        }
        let i = self.sums.partition_point(|s| *s < sum);
        if i == 0 {
            return Some(sum / self.first.1);
        }
        match self.segments.get(i - 1) {
            Some(segment) => Some(segment.when_integral_is(sum - self.sums[i - 1])),
            None if self.last.1 > 0.0 => Some(self.last.0 + (sum - self.sum_at_last()) / self.last.1),
            None => None,
        }
    }
}

/// `c0 + c1 s + c2 s² + c3 s³`
#[derive(Clone, Copy)]
pub(crate) struct Cubic(pub(crate) [f64; 4]);

impl Cubic {
    pub(crate) fn value(self, s: f64) -> f64 {
        let [c0, c1, c2, c3] = self.0;
        c0 + s * (c1 + s * (c2 + s * c3))
    }

    /// How fast it changes at `s`.
    pub(crate) fn slope(self, s: f64) -> f64 {
        let [_, c1, c2, c3] = self.0;
        c1 + s * (2.0 * c2 + s * (3.0 * c3))
    }

    /// Where it is `value`, if it only rises from 0 at 0 to 1 at 1.
    pub(crate) fn when(self, value: f64) -> f64 {
        if value <= 0.0 {
            0.0
        } else if value >= 1.0 {
            1.0
        } else {
            first_true(0.0, 1.0, |p| self.value(p) >= value)
        }
    }

    /// From 0 to `s`.
    fn integral(self, s: f64) -> f64 {
        let [c0, c1, c2, c3] = self.0;
        s * (c0 + s * (c1 / 2.0 + s * (c2 / 3.0 + s * (c3 / 4.0))))
    }

    /// 0, the turning points between 0 and 1 in order, and 1. Between two of them it only rises or only falls.
    pub(crate) fn turning_points(self) -> Vec<f64> {
        let [_, c, b, a] = self.0;
        let (a, b) = (3.0 * a, 2.0 * b);
        let mut points = vec![0.0, 1.0];
        let square = b * b - 4.0 * a * c;
        if square >= 0.0 {
            // This way of solving a quadratic loses no digits and also covers a = 0.
            let q = -0.5 * (b + square.sqrt().copysign(b));
            points.extend([q / a, c / q].into_iter().filter(|s| *s > 0.0 && *s < 1.0));
        }
        points.sort_by(f64::total_cmp);
        points
    }

    /// The parts of 0 to 1 where it is above 0.
    fn parts_above_zero(self) -> Vec<(f64, f64)> {
        let mut parts = Vec::new();
        for pair in self.turning_points().windows(2) {
            let (from, to) = (pair[0], pair[1]);
            let above = |s: f64| self.value(s) > 0.0;
            match (above(from), above(to)) {
                (true, true) => parts.push((from, to)),
                (true, false) => parts.push((from, first_true(from, to, |s| !above(s)))),
                (false, true) => parts.push((first_true(from, to, above), to)),
                (false, false) => {}
            }
        }
        parts
    }
}

/// Where `test` turns from false to true between `low` and `high`, by halving until no number is left between.
pub(crate) fn first_true(mut low: f64, mut high: f64, test: impl Fn(f64) -> bool) -> f64 {
    loop {
        let middle = low + (high - low) / 2.0;
        if middle <= low || middle >= high {
            return high;
        }
        if test(middle) {
            high = middle;
        } else {
            low = middle;
        }
    }
}

/// The way from one keyframe to the next.
#[derive(Clone)]
struct Segment {
    start: f64,
    length: f64,
    /// Over 0 to 1.
    cubic: Cubic,
    /// The part of the time that has passed there. `None`: it runs evenly along the cubic.
    time: Option<Cubic>,
    /// Where the curve counts. `None`: everywhere. Otherwise it dips below 0 and only these parts count.
    parts: Option<Vec<(f64, f64)>>,
}

impl Segment {
    fn new(start: f64, length: f64, cubic: Cubic, time: Option<Cubic>, not_negative: bool) -> Self {
        let dips = not_negative && cubic.turning_points().iter().any(|s| cubic.value(*s) < 0.0);
        Self { start, length, cubic, time, parts: dips.then(|| cubic.parts_above_zero()) }
    }

    /// Where on the cubic it is after the part `s` of the time.
    fn along(&self, s: f64) -> f64 {
        self.time.map_or(s, |time| time.when(s))
    }

    /// From the start of the segment to `s`, in seconds times value.
    fn integral(&self, s: f64) -> f64 {
        self.integral_along(self.along(s))
    }

    /// The same up to a place on the cubic.
    fn integral_along(&self, p: f64) -> f64 {
        let up_to = |p: f64| match self.time {
            None => self.cubic.integral(p),
            Some(time) => integral_over(self.cubic, time, p),
        };
        let sum = match &self.parts {
            None => up_to(p),
            Some(parts) => parts
                .iter()
                .filter(|(from, _)| *from < p)
                .map(|(from, to)| up_to(p.min(*to)) - up_to(*from))
                .sum(),
        };
        sum * self.length
    }

    /// The first moment the integral is at least `sum`, which must be reached inside.
    fn when_integral_is(&self, sum: f64) -> f64 {
        if let (Cubic([speed, 0.0, 0.0, 0.0]), None) = (self.cubic, self.time) {
            return self.start + (sum / speed).min(self.length);
        }
        let p = first_true(0.0, 1.0, |p| self.integral_along(p) >= sum);
        self.start + self.length * self.time.map_or(p, |time| time.value(p))
    }
}

/// The integral of `value` over `time` from 0 to `p`: that of `value(q) time'(q) dq`, a polynomial of degree 6.
fn integral_over(value: Cubic, time: Cubic, p: f64) -> f64 {
    let [_, t1, t2, t3] = time.0;
    let mut product = [0.0; 6];
    for (i, v) in value.0.into_iter().enumerate() {
        for (j, t) in [t1, 2.0 * t2, 3.0 * t3].into_iter().enumerate() {
            product[i + j] += v * t;
        }
    }
    let sum =
        product.iter().zip([1.0, 2.0, 3.0, 4.0, 5.0, 6.0]).rev().fold(0.0, |sum, (c, n)| c / n + p * sum);
    p * sum
}
