package teseract.camera;

/**
 * Where a video stands, in seconds. It has frames at {@code start + i / fps}. While it plays it goes on evenly, whatever the screen shows; at rest it can be anywhere, and
 * {@link #step} and {@link #pause} put it on a frame.
 */
public final class VideoClock {
	/** A computer that was busy for a moment must not leap over what happened. */
	private static final double LONGEST = 0.25;
	/** Of a frame. A time that was worked out in another way still belongs to its frame. */
	private static final double NEAR = 1e-6;

	private double time, start, fps = 60, end = Double.POSITIVE_INFINITY, pace = 1, rate = 1;
	private boolean playing;

	public double time() {
		return time;
	}

	public boolean isPlaying() {
		return playing;
	}

	/** Which moments are frames of the video: {@code in_point} or the first keyframe, and the fps of the export settings. */
	public void frames(double start, double fps) {
		if (!(fps > 0) || !Double.isFinite(fps) || !Double.isFinite(start)) throw new IllegalArgumentException(start + " at " + fps + " fps");
		this.start = start;
		this.fps = fps;
	}

	public double fps() {
		return fps;
	}

	/** How fast somebody watches. 1 is as fast as the video will be, which stays the same whatever this is. */
	public void pace(double pace) {
		if (!(pace > 0) || !Double.isFinite(pace)) throw new IllegalArgumentException("a pace of " + pace);
		this.pace = pace;
	}

	public double pace() {
		return pace;
	}

	/** Playing stops here. Infinite from the beginning. */
	public void end(double end) {
		this.end = end;
	}

	/** The time of a frame, worked out as for a video. */
	public double timeOf(long frame) {
		return start + frame / fps;
	}

	/** The nearest frame. Below 0 before the start of the video. */
	public long frame() {
		return Math.round((time - start) * fps);
	}

	/** Goes on, from the start of the video if it had come to the end. */
	public void play() {
		run(1);
	}

	/** The same, so many times as fast as {@link #pace}, and backward below 0. That lasts until it stops. */
	public void run(double rate) {
		if (rate == 0 || !Double.isFinite(rate)) throw new IllegalArgumentException("a rate of " + rate);
		if (rate > 0 && time >= end) time = Math.max(0, start);
		playing = rate > 0 || time > 0;
		this.rate = playing ? rate : 1;
	}

	/** See {@link #run}. 1 at rest. */
	public double rate() {
		return rate;
	}

	/** Whether it plays backward. */
	public boolean isGoingBack() {
		return playing && rate < 0;
	}

	private void stop() {
		playing = false;
		rate = 1;
	}

	/** Stops on the nearest frame. */
	public void pause() {
		if (playing) time = Math.clamp(timeOf(frame()), 0, Math.max(0, end));
		stop();
	}

	/** Goes to any moment and plays on from there if it plays. */
	public void seek(double time) {
		if (!Double.isNaN(time)) this.time = Math.clamp(time, 0, Double.MAX_VALUE);
	}

	/** Stops, and goes so many frames forward or back. From between two frames, the first step leads to the next one. */
	public void step(int frames) {
		stop();
		if (frames == 0) return;
		double at = (time - start) * fps;
		long from = Math.abs(at - Math.rint(at)) < NEAR ? Math.round(at) : (long) (frames > 0 ? Math.floor(at) : Math.ceil(at));
		seek(timeOf(from + frames));
	}

	/** So much real time has passed. */
	void pass(double seconds) {
		if (!playing) return;
		time += Math.clamp(seconds, 0, LONGEST) * pace * rate;
		if (rate < 0 ? time > 0 : time < end) return;
		time = rate < 0 ? 0 : Math.max(0, end);
		stop();
	}
}
