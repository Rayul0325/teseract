package teseract.test;

/** Whether the graphics card is really done when the game believes so. Only on the thread that draws. */
public final class Waits {
	private Waits() {}

	/** So often was it asked, and so often did it hear yes although the card was still at work. */
	static long asked, early;

	/** {@code done}: all orders up to this one are done, as the card itself counts them. */
	public static void heard(long order, long done) {
		asked++;
		if (done < order) early++;
	}
}
