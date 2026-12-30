package teseract.export;

import teseract.link.SoundFrames;

/**
 * Which moment of the recording each frame of a video shows, and with that, when something that happens in the recording is heard in the video. Between two frames the world is taken to go on
 * evenly.
 *
 * <p>A video may leap to another moment, as a time lapse does when it begins. That is a cut, as in a film: what sounded before ends there.
 */
final class Moments {
	/** A leap by fewer ticks is run through like any other way. */
	private static final double LEAP = 20;
	/** Ticks in a second of the world at its own speed. */
	static final double TICKS = 20;

	private final double fps, last;
	private final int rate;
	/** One for each frame, and one more: the moment at which the last frame ends. */
	private final double[] world;

	/** {@code last} is the last moment that the recording has, {@code rate} how many samples a second of sound has. */
	Moments(double fps, int frames, double last, int rate) {
		this.fps = fps;
		this.last = last;
		this.rate = rate;
		world = new double[frames + 1];
	}

	/** Frame {@code frame} shows this moment, in ticks of the recording. */
	void put(int frame, double tick) {
		world[frame] = Math.clamp(tick, 0, last);
	}

	double world(int frame) {
		return world[frame];
	}

	/** How many frames the video has. {@code world(frames())} is the moment at its very end. */
	int frames() {
		return world.length - 1;
	}

	/** So many ticks have run when this frame is shown, counted as the replay counts them. */
	long ticks(int frame) {
		return (long) Math.ceil(world[frame]) + 1;
	}

	/** How far things are on their way from the tick before to the last one that ran. */
	double part(int frame) {
		return world[frame] - Math.ceil(world[frame]) + 1;
	}

	/** The world leaps between the frame before and this one. */
	boolean isCut(int frame) {
		if (frame <= 0) return false;
		double way = world[frame] - world[frame - 1];
		if (way < 0) return true;
		if (way <= LEAP) return false;
		double before = frame > 1 ? world[frame - 1] - world[frame - 2] : 0, after = frame < frames() ? world[frame + 1] - world[frame] : 0;
		return way > 2 * Math.max(before, after) + LEAP;
	}

	/** The first frame that belongs to the same run of the world as this one. */
	private int begin(int frame) {
		while (frame > 0 && !isCut(frame)) frame--;
		return frame;
	}

	/** The first sample of a frame. */
	long sample(int frame) {
		return SoundFrames.first(frame, rate, fps);
	}

	/**
	 * So many seconds of the video lie between something that happens at {@code event}, in ticks, and the beginning of this frame. Before the video begins, and before a cut, the world is taken to have
	 * gone at its own speed.
	 */
	double since(double event, int frame) {
		int from = begin(frame);
		if (event < world[from]) return (frame - from) / fps + (world[from] - event) / TICKS;
		// The last frame that does not show it yet. If the world stands still there for a while, it happens when the world goes on.
		int low = from, high = frame;
		while (low < high) {
			int middle = low + high + 1 >>> 1;
			if (world[middle] <= event) low = middle;
			else high = middle - 1;
		}
		if (low == frame) return 0;
		return (frame - low - (event - world[low]) / (world[low + 1] - world[low])) / fps;
	}

	/** The sample at which something happens that is seen for the first time in this frame. It lies between the first sample of the frame before and that of this one. */
	long at(double event, int frame) {
		if (frame == 0) return sample(0);
		long from = sample(frame - 1), to = sample(frame);
		double way = world[frame] - world[frame - 1];
		if (way <= 0) return from;
		return Math.clamp(from + (long) Math.floor((event - world[frame - 1]) / way * (to - from)), from, Math.max(from, to - 1));
	}

	/**
	 * Where to begin so that the world, and all that sounds in it, has come to this frame as in a video that was made in one go: at the first frame, unless that is more than {@code most} ticks or {@code frames}
	 * frames away.
	 */
	int lead(int frame, double most, int frames) {
		double ticks = 0;
		int from = frame;
		while (from > 0 && frame - from < frames) {
			// At a cut nothing is run through.
			if (!isCut(from)) ticks += world[from] - world[from - 1];
			if (ticks > most) break;
			from--;
		}
		return from;
	}
}
