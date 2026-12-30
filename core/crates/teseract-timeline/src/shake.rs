//! Smooth shaking that is the same every time for the same seed.

/// How far yaw, pitch and roll are shaken, from -1 to 1, after `swings` full swings.
///
/// Each of the three goes from side to side once per swing. Its turning points are half a swing apart, on
/// alternating sides, and each has a size between 0.5 and 1 drawn from the seed. The three do not turn at the
/// same moments. The first half swing grows from nothing, so the picture does not jump.
pub(crate) fn shake(seed: u32, swings: f64) -> [f64; 3] {
    let start = ease((swings.abs() * 2.0).min(1.0));
    [(0, 0.0), (1, 0.375), (2, 0.75)].map(|(axis, offset)| {
        let place = swings * 2.0 + offset;
        let point = place.floor();
        let (from, to) =
            (turning_point(seed, axis, point as i64), turning_point(seed, axis, point as i64 + 1));
        start * (from + (to - from) * ease(place - point))
    })
}

/// From 0 to 1, flat at both ends.
fn ease(s: f64) -> f64 {
    s * s * (3.0 - 2.0 * s)
}

fn turning_point(seed: u32, axis: u64, number: i64) -> f64 {
    let own = mix(u64::from(seed) | (axis << 32));
    let draw = mix(own.wrapping_add((number as u64).wrapping_mul(STEP)));
    // The upper 53 bits as a number from 0 to 1.
    let size = 0.5 + 0.5 * ((draw >> 11) as f64 / (1_u64 << 53) as f64);
    if (own ^ number as u64) & 1 == 0 { size } else { -size }
}

const STEP: u64 = 0x9e37_79b9_7f4a_7c15;

/// The SplitMix64 generator (public domain): spreads any number evenly over 64 bits.
fn mix(number: u64) -> u64 {
    let z = number.wrapping_add(STEP);
    let z = (z ^ (z >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
    let z = (z ^ (z >> 27)).wrapping_mul(0x94d0_49bb_1331_11eb);
    z ^ (z >> 31)
}
