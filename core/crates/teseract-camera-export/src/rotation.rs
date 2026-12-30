//! From the angles of Minecraft to a rotation other programs understand.

/// How a camera is turned, as a unit quaternion x, y, z, w.
///
/// Minecraft and glTF have the same axes: x to the right, y up and z towards the viewer when looking north.
/// A camera that is not turned looks north, along -z.
#[derive(Debug, Clone, Copy)]
pub(crate) struct Rotation(pub(crate) [f64; 4]);

impl Rotation {
    /// Tilted around the line of sight first, then up or down, then around the vertical. Yaw 180 is north.
    pub(crate) fn of_camera(yaw: f64, pitch: f64, roll: f64) -> Self {
        let ((ys, yc), (xs, xc), (zs, zc)) = (half(180.0 - yaw), half(-pitch), half(-roll));
        Self([
            yc * xs * zc + ys * xc * zs,
            ys * xc * zc - yc * xs * zs,
            yc * xc * zs - ys * xs * zc,
            yc * xc * zc + ys * xs * zs,
        ])
    }

    fn dot(&self, other: &Self) -> f64 {
        (0..4).map(|i| self.0[i] * other.0[i]).sum()
    }

    /// The turn from one to the other, 0 to 180 degrees.
    pub(crate) fn angle_to(&self, other: &Self) -> f64 {
        (2.0 * libm::acos(self.dot(other).abs().min(1.0))).to_degrees()
    }

    /// The same rotation, with the sign that is nearer to `before`.
    pub(crate) fn near(self, before: &Self) -> Self {
        if self.dot(before) < 0.0 { Self(self.0.map(|n| -n)) } else { self }
    }
}

/// Sine and cosine of half the angle, with the same bits on every computer.
fn half(degrees: f64) -> (f64, f64) {
    libm::sincos((degrees % 720.0 / 2.0).to_radians())
}
