package teseract.replay;

import java.util.Map;
import org.joml.Quaternionfc;
import org.joml.Vector3f;

/**
 * How much of a picture shows a hole in the land, by looking along some hundred lines of sight. So a hole behind a hill does not count, and one at the far edge counts as little as it is seen. It walks through blocks and draws nothing.
 */
final class Sight {
	/** What there is to see in the world. */
	interface Ground {
		/** Whether this piece of land is drawn, as far as the recording goes. */
		boolean isDrawn(long chunk);

		/** Whether something is in the way here. Asked where land is drawn, and in holes, where it is what will be there. */
		boolean isSolid(int x, int y, int z);
	}

	private static final int COLUMNS = 32, ROWS = 18;
	/** A hole that takes less of the picture is not worth a word. The recording for which this was made has 20 to 34 % of them on its pictures. */
	private static final double LEAST = 0.02;

	private Sight() {}

	/** The tick from which all of the holes are filled that this camera sees, or -1 if it sees hardly any. {@code fov} is from the top to the bottom, in degrees, and {@code far} how many chunks far the game draws. */
	static long holes(double x, double y, double z, Quaternionfc turn, double fov, double aspect, int far, int bottom, int top, Map<Long, Long> holes, Ground ground) {
		if (holes.isEmpty()) return -1;
		double up = Math.tan(Math.toRadians(Math.min(fov, 170)) / 2);
		int seen = 0;
		long from = -1;
		for (int row = 0; row < ROWS; row++) {
			for (int column = 0; column < COLUMNS; column++) {
				Vector3f along = turn.transform(new Vector3f((float) (((column + 0.5) * 2 / COLUMNS - 1) * up * aspect), (float) ((1 - (row + 0.5) * 2 / ROWS) * up), -1)).normalize();
				long tick = look(x, y, z, along, far, bottom, top, holes, ground);
				if (tick < 0) continue;
				seen++;
				from = Math.max(from, tick);
			}
		}
		return seen >= LEAST * COLUMNS * ROWS ? from : -1;
	}

	/** The tick of the hole that this line meets first, or -1. */
	private static long look(double x, double y, double z, Vector3f along, int far, int bottom, int top, Map<Long, Long> holes, Ground ground) {
		int cy = (int) Math.floor(y) >> 4;
		long last = 0, tick = -1;
		boolean first = true, drawn = false;
		for (double way = 0.5; ; way += Math.max(1, way / 64)) {
			int bx = (int) Math.floor(x + along.x * way), by = (int) Math.floor(y + along.y * way), bz = (int) Math.floor(z + along.z * way);
			// The last row of what the game draws around the camera does not count: in every quick flight the land there is some ticks late, and took up to 3.5 % of the picture. Nor is anything drawn that is much higher or lower.
			if (Math.hypot(bx - x, bz - z) > (far - 1) * 16 || Math.abs((by >> 4) - cy) > far) return -1;
			if (along.y >= 0 && by > top || along.y <= 0 && by < bottom) return -1;
			if (by > top || by < bottom) continue;
			long chunk = LateLand.pack(bx >> 4, bz >> 4);
			if (first || chunk != last) {
				first = false;
				last = chunk;
				tick = holes.getOrDefault(chunk, -1L);
				drawn = tick < 0 && ground.isDrawn(chunk);
			}
			if (tick < 0 && !drawn || !ground.isSolid(bx, by, bz)) continue;
			return tick;
		}
	}
}
