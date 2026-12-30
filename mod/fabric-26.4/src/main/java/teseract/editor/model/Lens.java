package teseract.editor.model;

import org.joml.Quaterniond;
import org.joml.Vector3d;

/** A camera of the scene as the core worked it out, to be drawn as a small thing in the world: a pyramid from its place, as wide as it sees. Angles in degrees, {@code fov} from the bottom to the top of the picture. */
public record Lens(double x, double y, double z, double yaw, double pitch, double roll, double fov) {
	/** How much of the pyramid's half height the mark for "up" stands above it, and how much of its half width it has on each side. */
	private static final double MARK_HIGH = 0.55, MARK_LOW = 0.12, MARK_WIDE = 0.3;

	/**
	 * Its corners for a picture of this shape: upper left, upper right, lower right and lower left, as the camera itself sees them, each {@code length} away from it. After them the mark that says what is up: its left end,
	 * its tip, its right end.
	 */
	public double[][] corners(double aspect, double length) {
		// As the game turns its own camera.
		Quaterniond turned = new Quaterniond().rotationYXZ(Math.PI - Math.toRadians(yaw), -Math.toRadians(pitch), 0).rotateZ(-Math.toRadians(roll));
		double tall = Math.tan(Math.toRadians(fov) / 2), wide = tall * aspect, part = length / Math.sqrt(1 + tall * tall + wide * wide);
		double w = wide * part, h = tall * part, top = h * (1 + MARK_LOW), tip = h * (1 + MARK_HIGH), side = w * MARK_WIDE;
		double[][] flat = {{-w, h}, {w, h}, {w, -h}, {-w, -h}, {-side, top}, {0, tip}, {side, top}}, all = new double[flat.length][];
		for (int i = 0; i < flat.length; i++) {
			Vector3d one = turned.transform(new Vector3d(flat[i][0], flat[i][1], -part));
			all[i] = new double[] {x + one.x, y + one.y, z + one.z};
		}
		return all;
	}

	/** Whether somebody at this place sees the far side of these {@link #corners} from outside, and so has the camera turned towards them. */
	public boolean faces(double[][] corners, double ex, double ey, double ez) {
		// The middle of two corners across is the middle of the far side.
		double mx = (corners[0][0] + corners[2][0]) / 2, my = (corners[0][1] + corners[2][1]) / 2, mz = (corners[0][2] + corners[2][2]) / 2;
		return (ex - mx) * (mx - x) + (ey - my) * (my - y) + (ez - mz) * (mz - z) > 0;
	}
}
