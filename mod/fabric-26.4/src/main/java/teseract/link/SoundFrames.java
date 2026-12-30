package teseract.link;

/** Which samples of the sound belong to which frame of a video. */
public final class SoundFrames {
	private SoundFrames() {}

	/** The first sample of a frame, for one ear. */
	public static long first(long frame, int rate, double fps) {
		return (long) Math.floor(frame * (double) rate / fps + 0.5);
	}

	/** How many samples a frame has, for each ear. */
	public static int count(long frame, int rate, double fps) {
		return Math.toIntExact(first(frame + 1, rate, fps) - first(frame, rate, fps));
	}
}
