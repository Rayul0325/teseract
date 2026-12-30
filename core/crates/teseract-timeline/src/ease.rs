//! Ready-made ways to begin and end a move.

use std::collections::HashSet;

use teseract_core::{EaseShape, Interpolation, KeyframeId, KeyframeValue, Track, TrackKind};

use crate::split::{like, numbers, unwound};

/// How one end of a stretch is to be.
#[derive(Clone, Copy, PartialEq)]
enum End {
    /// From a standstill, or to one.
    Gentle,
    /// At the average speed of the stretch.
    Even,
    /// As the keyframes around it have it.
    Free,
    /// As it is.
    Keep,
}

/// Gives this shape to what is picked. Answers the keyframes of all stretches that it is about.
///
/// Keyframes that follow each other are one move, which begins at the first and ends at the last. A single keyframe means
/// itself: how the camera arrives there and how it leaves, as far as it does.
///
/// Along a path only the speed changes. Other tracks have no path that must stay, so there it is their curves.
pub(crate) fn shape(track: &mut Track, picked: &HashSet<KeyframeId>, to: EaseShape) -> HashSet<KeyframeId> {
    let mut shaped = HashSet::new();
    if track.kind() == TrackKind::Timelapse {
        return shaped;
    }
    let count = track.keyframes.len();
    for (first, last) in runs(track, picked) {
        let stretches = if first == last { around(to, first, count) } else { along(to, first, last, count) };
        for (i, ends) in stretches {
            stretch(track, i, to, ends);
            shaped.extend([track.keyframes[i].id, track.keyframes[i + 1].id]);
        }
    }
    shaped
}

/// The first and the last of the picked keyframes that follow each other.
pub(crate) fn runs(track: &Track, picked: &HashSet<KeyframeId>) -> Vec<(usize, usize)> {
    let mut runs: Vec<(usize, usize)> = Vec::new();
    for (i, _) in track.keyframes.iter().enumerate().filter(|(_, k)| picked.contains(&k.id)) {
        match runs.last_mut() {
            Some((_, last)) if *last + 1 == i => *last = i,
            _ => runs.push((i, i)),
        }
    }
    runs
}

/// The stretches that a single keyframe is about, and what happens to their ends.
///
/// To start and to stop is about the keyframe itself. One speed, or a wait, needs a whole stretch: the one after it, or for
/// the last keyframe the one that leads to it.
fn around(to: EaseShape, i: usize, count: usize) -> Vec<(usize, (End, End))> {
    let before = i.checked_sub(1);
    let after = Some(i).filter(|i| i + 1 < count);
    let mut stretches: Vec<(usize, (End, End))> = Vec::new();
    match to {
        EaseShape::GentleStart => stretches.extend(after.map(|i| (i, (End::Gentle, End::Keep)))),
        EaseShape::GentleStop => stretches.extend(before.map(|i| (i, (End::Keep, End::Gentle)))),
        EaseShape::Gentle => {
            stretches.extend(before.map(|i| (i, (End::Keep, End::Gentle))));
            stretches.extend(after.map(|i| (i, (End::Gentle, End::Keep))));
        }
        EaseShape::Even => stretches.extend(after.or(before).map(|i| (i, (End::Even, End::Even)))),
        EaseShape::Sudden => stretches.extend(after.or(before).map(|i| (i, (End::Free, End::Free)))),
        // Also what stopping here has set, or there would be no way to take that back.
        EaseShape::Auto => {
            let arrives = if after.is_some() { End::Keep } else { End::Free };
            stretches.extend(before.map(|i| (i, (arrives, End::Free))));
            stretches.extend(after.map(|i| (i, (End::Free, End::Free))));
        }
    }
    stretches
}

/// The stretches of a move over several keyframes.
fn along(to: EaseShape, first: usize, last: usize, count: usize) -> Vec<(usize, (End, End))> {
    let (starts, stops) = match to {
        EaseShape::GentleStart => (true, false),
        EaseShape::GentleStop => (false, true),
        EaseShape::Gentle => (true, true),
        EaseShape::Even => return (first..last).map(|i| (i, (End::Even, End::Even))).collect(),
        EaseShape::Sudden | EaseShape::Auto => {
            return (first..last).map(|i| (i, (End::Free, End::Free))).collect();
        }
    };
    // Where the track itself begins or ends, a curve left to itself is gentle, and that was not asked for.
    let end = |here: bool, gentle: bool, outermost: bool| match (here, gentle, outermost) {
        (true, true, _) => End::Gentle,
        (true, false, true) => End::Even,
        _ => End::Free,
    };
    (first..last)
        .map(|i| (i, (end(i == first, starts, i == 0), end(i + 1 == last, stops, i + 2 == count))))
        .collect()
}

fn stretch(track: &mut Track, i: usize, to: EaseShape, (out, into): (End, End)) {
    if to == EaseShape::Sudden {
        track.keyframes[i].interpolation = Interpolation::Hold;
        return;
    }
    let kind = track.kind();
    let way = track.keyframes[i].interpolation;
    let by_hand = if kind.has_path() { way != Interpolation::Hold } else { way == Interpolation::Hermite };
    if to == EaseShape::Auto && out == End::Keep && !by_hand {
        // Nothing was chosen for the end of this stretch, and a wait or a straight line before it is not meant.
        return;
    }
    let straight = {
        let values = unwound(kind, &track.keyframes);
        let seconds = track.keyframes[i + 1].t - track.keyframes[i].t;
        let slope: Vec<f64> = values[i + 1].iter().zip(&values[i]).map(|(b, a)| (b - a) / seconds).collect();
        like(&track.keyframes[i].value, &slope)
    };
    let [a, b] = &mut track.keyframes[i..=i + 1] else { return };
    if kind.has_path() {
        let set = |end: End, pace: &mut Option<f64>, reach: &mut Option<f64>| {
            let chosen = match end {
                End::Gentle => Some(0.0),
                End::Even => Some(1.0),
                End::Free => None,
                End::Keep => return,
            };
            (*pace, *reach) = (chosen, None);
        };
        set(out, &mut a.ease.pace_out, &mut a.ease.reach_out);
        set(into, &mut b.ease.pace_in, &mut b.ease.reach_in);
        if a.interpolation == Interpolation::Hold {
            a.interpolation = Interpolation::Smooth;
        }
        return;
    }
    // First the same curve in the form of one that is bent by hand. What it does not use now must not come back.
    if a.interpolation != Interpolation::Hermite {
        let slope = (a.interpolation == Interpolation::Linear).then_some(straight);
        (a.tangent_out, b.tangent_in) = (slope, slope);
        (a.ease.reach_out, b.ease.reach_in) = (None, None);
    }
    let set = |end: End, slope: &mut Option<KeyframeValue>, reach: &mut Option<f64>| {
        let chosen = match end {
            End::Gentle => Some(like(&straight, &vec![0.0; numbers(&straight).len()])),
            End::Even => Some(straight),
            End::Free => None,
            End::Keep => return,
        };
        (*slope, *reach) = (chosen, None);
    };
    set(out, &mut a.tangent_out, &mut a.ease.reach_out);
    set(into, &mut b.tangent_in, &mut b.ease.reach_in);
    // And back to the simplest form that says the same.
    let pulled = a.ease.reach_out.is_some() || b.ease.reach_in.is_some();
    a.interpolation = match (a.tangent_out, b.tangent_in) {
        (None, None) if !pulled => Interpolation::Smooth,
        (Some(x), Some(y)) if !pulled && x == straight && y == straight => {
            (a.tangent_out, b.tangent_in) = (None, None);
            Interpolation::Linear
        }
        _ => Interpolation::Hermite,
    };
}
