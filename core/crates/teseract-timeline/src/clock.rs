//! From the time of the video to the time of the recording and back.

use teseract_core::{KeyframeValue, Scene, TICKS_PER_SECOND, TrackKind};

use crate::curve::{Curve, Shape};

/// Two recording ticks closer than this are the same tick when looking for a tick on the timeline.
const SAME_TICK: f64 = 1e-6;

/// Runs evenly between two recording ticks.
struct Lapse {
    from: f64,
    to: f64,
    first_tick: f64,
    last_tick: f64,
}

impl Lapse {
    fn tick(&self, t: f64) -> f64 {
        if t >= self.to {
            return self.last_tick;
        }
        self.first_tick + (self.last_tick - self.first_tick) * ((t - self.from) / (self.to - self.from))
    }
}

/// What moves the recording at some moment.
#[derive(Clone, Copy, PartialEq)]
enum Mover {
    /// The timelapse with this index.
    Lapse(usize),
    /// `speed`, counted from `tick` at `from` seconds.
    Speed { from: f64, tick: f64 },
}

/// A part of the timeline with one mover.
struct Piece {
    mover: Mover,
    from: f64,
    to: f64,
    /// Whether `to` itself still belongs to this piece.
    to_included: bool,
}

/// The recording tick at every moment of the video.
pub(crate) struct Clock {
    start_tick: f64,
    /// The world stands still here.
    end_tick: f64,
    speed: Option<Curve>,
    /// From top to bottom.
    lapses: Vec<Lapse>,
}

impl Clock {
    pub(crate) fn new(scene: &Scene, duration_ticks: u64) -> Self {
        let on = |kind: TrackKind| scene.tracks.iter().filter(move |t| t.enabled && t.kind() == kind);
        let lapses = on(TrackKind::Timelapse).filter_map(|track| match track.keyframes.as_slice() {
            [first, .., last] if first.t < last.t => Some(Lapse {
                from: first.t,
                to: last.t,
                first_tick: number(&first.value)?,
                last_tick: number(&last.value)?,
            }),
            _ => None,
        });
        Self {
            start_tick: scene.start_tick as f64,
            end_tick: duration_ticks as f64,
            speed: on(TrackKind::Speed).find_map(|track| Curve::new(track, Shape::NotNegative, number)),
            lapses: lapses.collect(),
        }
    }

    /// The recording tick on screen.
    pub(crate) fn tick(&self, t: f64) -> f64 {
        let tick = self.unlimited(self.mover(t), t).min(self.end_tick);
        // 20 × 0.35 must be tick 7, not the last moment of tick 6.
        let whole = tick.round();
        if (tick - whole).abs() < 1e-9 { whole } else { tick }
    }

    fn mover(&self, t: f64) -> Mover {
        if let Some(i) = self.lapses.iter().position(|l| l.from <= t && t <= l.to) {
            return Mover::Lapse(i);
        }
        // None is running, so go on from the one that ended last. If two ended together, the upper one was seen.
        let ended = self.lapses.iter().filter(|l| l.to < t).reduce(|a, b| if b.to > a.to { b } else { a });
        match ended {
            Some(lapse) => Mover::Speed { from: lapse.to, tick: lapse.last_tick },
            None => Mover::Speed { from: 0.0, tick: self.start_tick },
        }
    }

    /// The tick without the end of the recording.
    fn unlimited(&self, mover: Mover, t: f64) -> f64 {
        match mover {
            Mover::Lapse(i) => self.lapses[i].tick(t),
            Mover::Speed { from, tick } => {
                let seconds = match &self.speed {
                    Some(speed) => speed.integral(t) - speed.integral(from),
                    None => t - from,
                };
                tick + f64::from(TICKS_PER_SECOND) * seconds
            }
        }
    }

    /// Moments where the mover changes.
    pub(crate) fn changes(&self) -> impl Iterator<Item = f64> {
        self.lapses.iter().flat_map(|l| [l.from, l.to])
    }

    fn pieces(&self) -> Vec<Piece> {
        let mut cuts: Vec<f64> = self.changes().chain([0.0]).collect();
        cuts.sort_by(f64::total_cmp);
        cuts.dedup();
        cuts.push(f64::INFINITY);
        let mut pieces: Vec<Piece> = Vec::new();
        for pair in cuts.windows(2) {
            let (from, to) = (pair[0], pair[1]);
            let mover = self.mover(if to.is_finite() { from + (to - from) / 2.0 } else { from + 1.0 });
            let to_included = self.mover(to) == mover;
            match pieces.last_mut() {
                Some(last) if last.mover == mover && last.to_included => {
                    (last.to, last.to_included) = (to, to_included);
                }
                _ => pieces.push(Piece { mover, from, to, to_included }),
            }
        }
        pieces
    }

    /// Every moment of the video at which the recording arrives at this tick, in order.
    pub(crate) fn times_of_tick(&self, tick: u64) -> Vec<f64> {
        let tick = tick as f64;
        let mut times = Vec::new();
        if tick > self.end_tick {
            return times;
        }
        // The tick was already on screen when the piece before ended, so it does not appear again.
        let mut still_there = false;
        for piece in self.pieces() {
            let at = |t: f64| self.unlimited(piece.mover, t).min(self.end_tick);
            let start = at(piece.from);
            let time = if (start - tick).abs() <= SAME_TICK {
                Some(piece.from)
            } else if start > tick {
                None
            } else {
                // The second try is for a world that stops a rounding error short of the tick. Running past it
                // up to a cut does not count as stopping.
                [(tick, 1e-9), (tick - SAME_TICK, 1e-3)].into_iter().find_map(|(tick, before_cut)| {
                    self.first_time(piece.mover, tick)
                        .filter(|t| *t < piece.to - before_cut || piece.to_included && *t <= piece.to)
                })
            };
            if let Some(t) = time
                && !(still_there && t == piece.from)
            {
                times.push(t);
            }
            still_there = time.is_some() && piece.to.is_finite() && (at(piece.to) - tick).abs() <= SAME_TICK;
        }
        times
    }

    /// When a mover that is still before `tick` gets there. May lie after the end of the piece.
    fn first_time(&self, mover: Mover, tick: f64) -> Option<f64> {
        match mover {
            Mover::Lapse(i) => {
                let l = &self.lapses[i];
                let part = (tick - l.first_tick) / (l.last_tick - l.first_tick);
                (part <= 1.0).then_some(if part == 1.0 { l.to } else { l.from + (l.to - l.from) * part })
            }
            Mover::Speed { from, tick: base } => {
                let seconds = (tick - base) / f64::from(TICKS_PER_SECOND);
                match &self.speed {
                    Some(speed) => speed.when_integral_is(speed.integral(from) + seconds),
                    None => Some(from + seconds),
                }
            }
        }
    }
}

pub(crate) fn number(value: &KeyframeValue) -> Option<f64> {
    match value {
        KeyframeValue::Number(number) => Some(*number),
        _ => None,
    }
}
