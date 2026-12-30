package teseract.replay;

/** The plain way to play: a clock with a speed that follows real time. An editor or a video has its own {@link Replay.Driver} instead. */
public final class Playback implements Replay.Driver {
	/** A computer that was busy for a moment must not leap over what happened. */
	private static final double LONGEST = 0.25;

	private double time, speed = 1;
	private boolean playing;

	/** In ticks of the recording. */
	public double time() {
		return time;
	}

	public boolean isPlaying() {
		return playing;
	}

	/** Goes on, from the beginning if it had come to the end. */
	public void play(Replay replay) {
		if (time >= replay.last()) time = 0;
		playing = true;
	}

	public void pause() {
		playing = false;
	}

	public double speed() {
		return speed;
	}

	/** 1 is as it was, 0 stands still. Time never runs backwards. */
	public void speed(double speed) {
		this.speed = Math.max(0, speed);
	}

	public void go(double tick) {
		time = Math.max(0, tick);
	}

	/** Stops and goes whole ticks forward or back. */
	public void step(int ticks) {
		playing = false;
		time = Math.max(0, (ticks > 0 ? Math.floor(time) : Math.ceil(time)) + ticks);
	}

	@Override
	public void frame(Replay replay, double seconds) {
		// While the world is still on its way, the clock waits.
		if (playing && replay.isShown()) time += Math.min(seconds, LONGEST) * 20 * speed;
		time = Math.clamp(time, 0, replay.last());
		if (time >= replay.last()) playing = false;
		replay.show(time);
	}
}
