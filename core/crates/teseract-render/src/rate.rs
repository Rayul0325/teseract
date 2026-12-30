//! Frame rates as exact fractions, and which sound belongs to which frame.

/// Frames per second as a fraction. A video file counts time in whole steps, so `59.94` must become `2997/50`:
/// rounded steps would add up to a drift.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub(crate) struct Rate {
    pub(crate) num: u32,
    pub(crate) den: u32,
}

/// The largest numbers in a fraction. Leaves room for [`Rate::timescale`].
const LARGEST: f64 = 1_000_000.0;
/// Steps for one second that every player handles well.
const FINE: u32 = 10_000;

impl Rate {
    /// The simplest fraction that is as good as equal: over ten hours the difference stays below 4 microseconds.
    /// `None` for rates no video has, such as a billion frames per second.
    pub(crate) fn new(fps: f64) -> Option<Self> {
        if !(fps.is_finite() && fps > 0.0) {
            return None;
        }
        // Continued fractions: each step gives the best fraction with numbers of that size.
        let (mut before, mut now) = ((0.0, 1.0), (1.0, 0.0));
        let mut rest = fps;
        for _ in 0..40 {
            let whole = rest.floor();
            let next = (whole * now.0 + before.0, whole * now.1 + before.1);
            if next.0 > LARGEST || next.1 > LARGEST {
                return None;
            }
            (before, now) = (now, next);
            if now.0 > 0.0 && (now.0 / now.1 - fps).abs() <= fps * 1e-10 {
                return Some(Self { num: now.0 as u32, den: now.1 as u32 });
            }
            rest = 1.0 / (rest - whole);
        }
        None
    }

    /// Steps per second in the file. Each frame lasts a whole number of them.
    pub(crate) fn timescale(self) -> u32 {
        self.num * FINE.div_ceil(self.num)
    }

    /// How long this many frames last, in seconds.
    pub(crate) fn seconds(self, frames: u64) -> f64 {
        frames as f64 * f64::from(self.den) / f64::from(self.num)
    }

    pub(crate) fn as_f64(self) -> f64 {
        f64::from(self.num) / f64::from(self.den)
    }
}

/// The first sample of a frame, counted from the beginning of the video. The game cuts its sound at the same
/// places; see `docs/protocol.md`, section 9.
pub(crate) fn first_sample(frame: u64, rate: u32, fps: f64) -> u64 {
    (frame as f64 * f64::from(rate) / fps + 0.5).floor() as u64
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rates_become_exact_fractions() {
        for (fps, num, den) in [
            (60.0, 60, 1),
            (59.94, 2997, 50),
            (60_000.0 / 1001.0, 60_000, 1001),
            (24_000.0 / 1001.0, 24_000, 1001),
            (23.976, 2997, 125),
            (12.5, 25, 2),
            (0.5, 1, 2),
            (7.0, 7, 1),
            (1000.0, 1000, 1),
        ] {
            let rate = Rate::new(fps).unwrap();
            assert_eq!((rate.num, rate.den), (num, den), "{fps}");
            assert_eq!(rate.timescale() % rate.num, 0);
            assert!(rate.timescale() >= 10_000);
        }
        for fps in [0.0, -1.0, f64::NAN, f64::INFINITY, 1e9, 1e-9] {
            assert_eq!(Rate::new(fps), None, "{fps}");
        }
    }

    #[test]
    fn sound_is_cut_where_the_game_cuts_it() {
        for (rate, fps) in [(48_000, 60.0), (48_000, 59.94), (44_100, 7.0), (48_000, 24_000.0 / 1001.0)] {
            let mut sum = 0;
            for frame in 0..3_000 {
                assert_eq!(first_sample(frame, rate, fps), sum);
                sum += teseract_link::sound_samples(frame, rate, fps);
            }
        }
    }
}
