package teseract.editor.model;

/** Which seconds of the video are seen on the timeline, and where each of them is on the screen. */
public final class Axis {
	private static final double[] STEPS = {0.1, 0.25, 0.5, 1, 2, 5, 10, 15, 30, 60, 120, 300, 600, 1800, 3600};
	/** Seconds that are seen at least, and how much room there is before 0 and after the end, as a part of what is seen. */
	private static final double LEAST = 0.25, BEFORE = 0.016, AFTER = 0.08, BESIDE = 0.12;

	private double from, span = 10, length = 10;
	private float left, right = 1;

	public Axis() {
		whole();
	}

	/** Where it is on the screen. */
	public void place(float left, float right) {
		this.left = left;
		this.right = Math.max(left + 1, right);
	}

	public float left() {
		return left;
	}

	public float right() {
		return right;
	}

	/** So many seconds are worth seeing. Whoever saw all of them before sees all of them now. */
	public void length(double seconds) {
		boolean all = isWhole();
		length = Math.max(1, seconds);
		if (all) whole();
		else keep();
	}

	public double length() {
		return length;
	}

	public double from() {
		return from;
	}

	public double to() {
		return from + span;
	}

	private double most() {
		return length / (1 - BEFORE - AFTER);
	}

	public boolean isWhole() {
		return span >= most() * 0.999;
	}

	/** Everything is seen. */
	public void whole() {
		span = most();
		keep();
	}

	/** These seconds and a little more on both sides. */
	public void show(double first, double last) {
		span = Math.max(LEAST, (last - first) / (1 - 2 * BESIDE));
		from = (first + last - span) / 2;
		keep();
	}

	private void keep() {
		span = Math.clamp(span, LEAST, Math.max(LEAST, most()));
		from = Math.clamp(from, -span * BEFORE, Math.max(-span * BEFORE, length + span * AFTER - span));
	}

	public float x(double seconds) {
		return left + (float) ((seconds - from) / span * (right - left));
	}

	public double at(float x) {
		return from + (x - left) / (right - left) * span;
	}

	/** How many seconds so many pixels are. */
	public double seconds(float pixels) {
		return pixels / (right - left) * span;
	}

	/** Above 1 shows less, and larger. The moment {@code around} stays where it is. */
	public void zoom(double factor, double around) {
		double part = (around - from) / span;
		span = Math.clamp(span / factor, LEAST, Math.max(LEAST, most()));
		from = around - part * span;
		keep();
	}

	/** 0 shows everything, 1 the least. For a slider. */
	public double closeness() {
		double all = Math.log(most() / LEAST);
		return all <= 0 ? 0 : Math.clamp(Math.log(most() / span) / all, 0, 1);
	}

	public void closeness(double closeness, double around) {
		zoom(span / (most() / Math.exp(closeness * Math.log(most() / LEAST))), around);
	}

	public void scroll(double seconds) {
		from += seconds;
		keep();
	}

	/** Goes to the page with this moment if it is not seen. */
	public void follow(double seconds) {
		if (seconds < from || seconds > to()) {
			from = seconds - span * 0.1;
			keep();
		}
	}

	/** The distance between numbered marks that leaves so many pixels for a number. */
	public double step(float room) {
		for (double one : STEPS) if (one / span * (right - left) >= room) return one;
		return STEPS[STEPS.length - 1];
	}

	/** The nearest frame of a video that has one at {@code start}. */
	public static double frame(double seconds, double start, double fps) {
		double at = start + Math.rint((seconds - start) * fps) / fps;
		return at < 0 ? at + Math.ceil(-at * fps) / fps : at;
	}
}
