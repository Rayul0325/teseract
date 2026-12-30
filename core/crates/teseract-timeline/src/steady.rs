//! One speed for a move over several keyframes.

use teseract_core::{Interpolation, Keyframe, Track};

use crate::graph::paced;
use crate::split::{bend, unwound, write_slopes};

/// Two keyframes are not put closer together than this, in seconds.
const NEAREST: f64 = 1e-3;

/// The keyframes of a track with a path, so that the camera goes from the one at `first` to the one at `last` at one speed. For
/// that those between them move in time: each stretch gets as much of it as it has of the way. The first and the last stay
/// where they are, and so does the path, on all of the track. `None` if two of them would be at the same moment, because the
/// camera does not get from one to the other.
pub(crate) fn steady(track: &Track, first: usize, last: usize) -> Option<Vec<Keyframe>> {
    let kind = track.kind();
    let mut track = track.clone();
    for keyframe in &mut track.keyframes[first..last] {
        if keyframe.interpolation == Interpolation::Hold {
            keyframe.interpolation = Interpolation::Smooth;
        }
    }
    let old = &track.keyframes;
    let values = unwound(kind, old);
    let mut wanted: Vec<_> = (1..old.len()).map(|i| bend(kind, old, &values, i - 1)).collect();
    let lengths: Vec<f64> = paced(&track)
        .iter()
        .take(last)
        .skip(first)
        .map(|paced| paced.as_ref().map_or(0.0, |paced| paced.line.length))
        .collect();
    if lengths.contains(&0.0) {
        return None;
    }
    let (from, to) = (old[first].t, old[last].t);
    let all: f64 = lengths.iter().sum();
    let mut new = old.clone();
    let mut gone = 0.0;
    for (i, length) in (first..last).zip(&lengths) {
        gone += length;
        // The last one keeps its moment to the last bit.
        if i + 1 < last {
            new[i + 1].t = from + (to - from) * (gone / all);
        }
        let seconds = new[i + 1].t - new[i].t;
        if seconds < NEAREST {
            return None;
        }
        // A slope is a change per second. In another time the same path has another one.
        if let Some(bend) = &mut wanted[i] {
            let factor = (old[i + 1].t - old[i].t) / seconds;
            bend.slopes.0.iter_mut().chain(&mut bend.slopes.1).for_each(|slope| *slope *= factor);
        }
        (new[i].ease.pace_out, new[i].ease.reach_out) = (Some(1.0), None);
        (new[i + 1].ease.pace_in, new[i + 1].ease.reach_in) = (Some(1.0), None);
    }
    write_slopes(kind, &mut new, &values, wanted);
    Some(new)
}
