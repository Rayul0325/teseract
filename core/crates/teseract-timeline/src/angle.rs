//! Angles in degrees.

/// `angle` moved by whole turns until it is as near to `from` as possible. Exactly opposite: the larger one.
pub(crate) fn nearest_turn(from: f64, angle: f64) -> f64 {
    angle + 360.0 * ((from - angle) / 360.0 + 0.5).floor()
}

/// Sine and cosine. Exact at multiples of 90, and the same bits on every computer.
pub(crate) fn sin_cos(degrees: f64) -> (f64, f64) {
    // The remainder is exact, so 3690 degrees gives the same as 90.
    let turn = degrees % 360.0;
    let quarter = (turn / 90.0).round();
    let rest = (turn - quarter * 90.0).to_radians();
    let (sin, cos) = (libm::sin(rest), libm::cos(rest));
    match (quarter as i32).rem_euclid(4) {
        0 => (sin, cos),
        1 => (cos, -sin),
        2 => (-sin, -cos),
        _ => (-cos, sin),
    }
}

/// The angle whose tangent is `y / x`, in degrees.
pub(crate) fn atan2(y: f64, x: f64) -> f64 {
    libm::atan2(y, x).to_degrees()
}

/// The yaw and pitch of a camera at `from` that looks at `to`. `None` if both are the same place. Straight up or down the yaw
/// is 0.
pub fn turn_towards(from: [f64; 3], to: [f64; 3]) -> Option<(f64, f64)> {
    let [x, y, z] = [to[0] - from[0], to[1] - from[1], to[2] - from[2]];
    let level = libm::hypot(x, z);
    if level == 0.0 && y == 0.0 {
        return None;
    }
    // 0 is south, where z grows, and 90 is west, where x falls. Without the first case there would be a yaw of -0.
    let yaw = if x == 0.0 && z >= 0.0 { 0.0 } else { atan2(-x, z) };
    Some((yaw, atan2(-y, level)))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn turns_go_the_near_way() {
        assert_eq!(nearest_turn(350.0, 10.0), 370.0);
        assert_eq!(nearest_turn(370.0, 30.0), 390.0);
        assert_eq!(nearest_turn(10.0, 350.0), -10.0);
        assert_eq!(nearest_turn(0.1, 0.3), 0.3);
        // Exactly opposite: always up.
        assert_eq!(nearest_turn(0.0, 180.0), 180.0);
        assert_eq!(nearest_turn(180.0, 0.0), 360.0);
        assert_eq!(nearest_turn(0.0, -180.0), 180.0);
    }

    #[test]
    fn a_camera_turns_towards_a_place() {
        let turn = |to| turn_towards([10.0, 64.0, -5.0], to).unwrap();
        assert_eq!(turn([10.0, 64.0, 5.0]), (0.0, 0.0));
        assert_eq!(turn([0.0, 64.0, -5.0]), (90.0, 0.0));
        assert_eq!(turn([20.0, 64.0, -5.0]), (-90.0, 0.0));
        assert_eq!(turn([10.0, 64.0, -9.0]).0.abs(), 180.0);
        assert_eq!(turn([10.0, 54.0, -5.0]), (0.0, 90.0));
        let (yaw, pitch) = turn([0.0, 74.0, 5.0]);
        assert!(
            (yaw - 45.0).abs() < 1e-12 && (pitch + 35.264_389_682_754_654).abs() < 1e-12,
            "{yaw} {pitch}"
        );
        assert_eq!(turn_towards([1.0; 3], [1.0; 3]), None);
    }

    #[test]
    fn quarters_are_exact() {
        for (degrees, sin, cos) in [
            (0.0, 0.0, 1.0),
            (90.0, 1.0, 0.0),
            (180.0, 0.0, -1.0),
            (270.0, -1.0, 0.0),
            (-90.0, -1.0, 0.0),
            (3690.0, 1.0, 0.0),
        ] {
            assert_eq!(sin_cos(degrees), (sin, cos), "{degrees}");
        }
        for tenth in -7200..7200 {
            let degrees = f64::from(tenth) / 10.0;
            let (sin, cos) = sin_cos(degrees);
            assert!((sin - degrees.to_radians().sin()).abs() < 1e-14, "{degrees}");
            assert!((cos - degrees.to_radians().cos()).abs() < 1e-14, "{degrees}");
        }
    }
}
