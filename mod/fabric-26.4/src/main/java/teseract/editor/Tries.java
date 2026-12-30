package teseract.editor;

/**
 * When it is worth taking a picture again after one with nothing to see: at another moment, or at the same one a few times, because the land may still have been on its way. Never right after
 * the last one, and not for ever.
 */
final class Tries {
	static final int MOST = 3;
	static final long PATIENCE = 2_000_000_000L;

	private double moment = Double.NaN;
	private int left;
	private long last;
	private boolean any;

	/** Whether to take one now, of this moment of the recording. If so, it counts. {@code now} is the time of {@link System#nanoTime}. */
	boolean isWorth(double moment, long now) {
		if (any && now - last < PATIENCE) return false;
		if (moment != this.moment) left = MOST;
		if (left == 0) return false;
		this.moment = moment;
		left--;
		last = now;
		any = true;
		return true;
	}
}
