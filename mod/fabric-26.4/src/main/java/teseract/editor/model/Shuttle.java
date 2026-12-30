package teseract.editor.model;

/**
 * J, K and L, as in programs for cutting videos: each press goes on in its direction and gets faster, and against the direction it first gets slower. All of it counts in times of the usual speed,
 * backward below 0, and 0 is at rest.
 */
public final class Shuttle {
	public static final double FASTEST = 8, SLOW = 0.25;

	private Shuttle() {}

	/** What another press makes of this speed. */
	public static double press(double now, boolean on) {
		double way = on ? now : -now;
		double next = way > -1 && way < 1 ? 1 : way == -1 ? 1 : way < 0 ? way / 2 : Math.min(FASTEST, way * 2);
		return on ? next : -next;
	}

	/** The slow way: a quarter of the speed, and with another press half of it. */
	public static double slow(double now, boolean on) {
		double way = on ? now : -now, next = way == SLOW ? 2 * SLOW : SLOW;
		return on ? next : -next;
	}
}
