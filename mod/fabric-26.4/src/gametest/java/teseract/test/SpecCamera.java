package teseract.test;

import com.google.gson.JsonObject;

/**
 * Where a point of the world lands in a picture, worked out from the words of the spec alone (6.5: directions, roll, the vertical angle of view), without anything of the game or of the
 * mod. It is what the pictures are held against.
 */
record SpecCamera(double x, double y, double z, double yaw, double pitch, double roll, double fov, double worldTick, double timeOfDay) {
	/** From the answer of {@code camera_at}. */
	static SpecCamera of(JsonObject said) {
		var pos = said.getAsJsonArray("pos");
		return new SpecCamera(pos.get(0).getAsDouble(), pos.get(1).getAsDouble(), pos.get(2).getAsDouble(), said.get("yaw").getAsDouble(), said.get("pitch").getAsDouble(), said.get("roll").getAsDouble(),
				said.get("fov").getAsDouble(), said.get("world_tick").getAsDouble(), said.get("time_of_day").getAsDouble());
	}

	/** {@code (-sin yaw cos pitch, -sin pitch, cos yaw cos pitch)} */
	double[] forward() {
		double a = Math.toRadians(yaw), b = Math.toRadians(pitch);
		return new double[] {-Math.sin(a) * Math.cos(b), -Math.sin(b), Math.cos(a) * Math.cos(b)};
	}

	/** Without roll, the right hand is level: west when looking south. */
	private double[] level() {
		double a = Math.toRadians(yaw);
		return new double[] {-Math.cos(a), 0, -Math.sin(a)};
	}

	private static double[] cross(double[] a, double[] b) {
		return new double[] {a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
	}

	private static double dot(double[] a, double[] b) {
		return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
	}

	private double[] right() {
		double[] level = level(), above = cross(level, forward());
		double r = Math.toRadians(roll);
		return new double[] {level[0] * Math.cos(r) - above[0] * Math.sin(r), level[1] * Math.cos(r) - above[1] * Math.sin(r), level[2] * Math.cos(r) - above[2] * Math.sin(r)};
	}

	/** Positive roll leans the camera clockwise as seen from behind it: its upper side goes to the right. */
	double[] up() {
		double[] level = level(), above = cross(level, forward());
		double r = Math.toRadians(roll);
		return new double[] {above[0] * Math.cos(r) + level[0] * Math.sin(r), above[1] * Math.cos(r) + level[1] * Math.sin(r), above[2] * Math.cos(r) + level[2] * Math.sin(r)};
	}

	/** Right and up from the middle of the picture, 1 at its edge, and how far in front of the camera. */
	double[] see(double px, double py, double pz, double aspect) {
		double[] to = {px - x, py - y, pz - z};
		double far = dot(to, forward()), half = Math.tan(Math.toRadians(fov) / 2);
		return new double[] {dot(to, right()) / far / half / aspect, dot(to, up()) / far / half, far};
	}

	/** The point of the world that is there in the picture, so far away. */
	double[] point(double atRight, double atUp, double far, double aspect) {
		double[] forward = forward(), right = right(), up = up();
		double half = Math.tan(Math.toRadians(fov) / 2), a = atRight * half * aspect * far, b = atUp * half * far;
		return new double[] {x + forward[0] * far + right[0] * a + up[0] * b, y + forward[1] * far + right[1] * a + up[1] * b, z + forward[2] * far + right[2] * a + up[2] * b};
	}

	/** The same in pixels from the upper left corner. */
	double[] pixel(double px, double py, double pz, int width, int height) {
		double[] seen = see(px, py, pz, (double) width / height);
		return new double[] {(1 + seen[0]) / 2 * width, (1 - seen[1]) / 2 * height, seen[2]};
	}
}
