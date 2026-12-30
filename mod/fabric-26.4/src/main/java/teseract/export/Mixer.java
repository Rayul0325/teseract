package teseract.export;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Adds up all that sounds, for two ears, one frame of the video after the other. It knows nothing of real time and nothing of the game.
 *
 * <p>Everything is a plain function of what it was told: how far a sound has come follows from when it began, and how loud it is from where it and the ears are at the frames before and after. So a
 * video that goes on later has exactly the samples that it would have had in one go, if the frames before are passed through again. Without an {@code out} that costs next to nothing.
 */
final class Mixer {
	/** Where the ears are and which way they look. The three directions are at right angles and one long. */
	record Ears(double x, double y, double z, double[] right, double[] up, double[] ahead) {
		private static final double FAR = 8, TURNED = Math.cos(Math.toRadians(50));

		/** The camera was put somewhere else between two frames instead of moving there. */
		boolean isCutFrom(Ears before) {
			double dx = x - before.x, dy = y - before.y, dz = z - before.z;
			return dx * dx + dy * dy + dz * dz > FAR * FAR || dot(ahead, before.ahead) < TURNED || dot(up, before.up) < TURNED;
		}

		private static double dot(double[] a, double[] b) {
			return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
		}
	}

	/** How something sounds at one moment: how loud, how much quicker than recorded, and where. */
	record State(double volume, double pitch, double x, double y, double z) {
		private State between(State other, double part) {
			if (this == other || part >= 1) return other;
			return new State(volume + (other.volume - volume) * part, pitch + (other.pitch - pitch) * part, x + (other.x - x) * part, y + (other.y - y) * part, z + (other.z - z) * part);
		}
	}

	/** What does not change about a sound. Beyond {@code reach} blocks nobody hears it; 0 is everywhere the same. {@code relative}: its place is seen from the head. {@code gap}: seconds of silence before each new round. */
	record Kind(double reach, boolean relative, boolean loops, double gap) {}

	/** Gains, and how many moments of the file pass with each sample. */
	private record Level(double left, double right, double step) {}

	/** One sound that is heard now. */
	final class Voice {
		private final Samples samples;
		private final Kind kind;
		private State before, now;
		/** The first sample with it, the first one in which it fades away, and where it is in its file at the beginning of the next frame. */
		private final long begins;
		private final boolean soft;
		private long fades = NEVER;
		private double at;
		private @Nullable Level level;
		/** How loud it really was at the end of the last frame. */
		private double left, right;
		private boolean over;

		private Voice(Samples samples, Kind kind, State state, long begins, double since) {
			this.samples = samples;
			this.kind = kind;
			before = now = state;
			this.begins = begins;
			soft = since > 0;
			at = since * samples.rate * state.pitch;
		}

		/** A tick has passed for it. */
		void moved(State state) {
			before = now;
			now = state;
		}

		/** It ends at this sample, quickly but without a click. */
		void stop(long sample) {
			fades = Math.min(fades, Math.max(sample, begins));
		}

		/** It ends, or has ended. */
		boolean isStopped() {
			return over || fades != NEVER;
		}

		/** Nobody will hear it any more. */
		boolean isOver() {
			return over;
		}

		private void end() {
			over = true;
			samples.close();
		}

		/** It is heard from the beginning of the next frame on. */
		private void arrives(Ears ears, double part) {
			level = level(ears, part);
			left = level.left;
			right = level.right;
		}

		/** With the silence between two rounds. */
		private double round() {
			return samples.length() + kind.gap * samples.rate;
		}

		private Level level(Ears ears, double part) {
			State state = before.between(now, part);
			double step = state.pitch * samples.rate / rate;
			// A file for two ears has no place. The game plays it as it is.
			if (samples.channels > 1) return new Level(state.volume, state.volume, step);
			double x = state.x, y = state.y, z = state.z, far;
			if (kind.relative) {
				far = Math.sqrt(x * x + y * y + z * z);
				Panning.ears(x, y, -z, both);
			} else {
				x -= ears.x;
				y -= ears.y;
				z -= ears.z;
				far = Math.sqrt(x * x + y * y + z * z);
				Panning.ears(x * ears.right[0] + y * ears.right[1] + z * ears.right[2], x * ears.up[0] + y * ears.up[1] + z * ears.up[2], x * ears.ahead[0] + y * ears.ahead[1] + z * ears.ahead[2], both);
			}
			double volume = kind.reach > 0 ? state.volume * Math.max(0, 1 - far / kind.reach) : state.volume;
			return new Level(both[0] * volume, both[1] * volume, step);
		}
	}

	/** Whatever leaps does so over so many samples: 5 ms. */
	static final int SMOOTH = 240;
	private static final double SCALE = 1 / 32768.0;
	private static final long NEVER = Long.MAX_VALUE / 2;

	private final int rate;
	private final List<Voice> voices = new ArrayList<>();
	private final double[] both = new double[2];
	private @Nullable Ears ears;

	Mixer(int rate) {
		this.rate = rate;
	}

	int count() {
		return voices.size();
	}

	/**
	 * A new sound. It is heard from sample {@code begins} on, which lies in the frame that is passed next. Then it has already been playing for {@code since} seconds. Null if it is over by then.
	 */
	@Nullable Voice begin(Samples samples, Kind kind, State state, long begins, double since) {
		Voice voice = new Voice(samples, kind, state, begins, since);
		if (samples.length() == 0 || !kind.loops && voice.at >= samples.length()) {
			samples.close();
			return null;
		}
		if (kind.loops) voice.at %= voice.round();
		voices.add(voice);
		return voice;
	}

	/** The first frame that is looked at. What has begun before it is heard from there on. */
	void look(Ears ears, double part) {
		for (Voice one : voices) one.arrives(ears, part);
	}

	/**
	 * One frame of the video passes: samples {@code first} to {@code first + count - 1}.
	 *
	 * @param from where the ears are when it begins. {@code to} is where they are when it ends.
	 * @param part how far things are on their way from their last but one tick to the last one, at the end
	 * @param cut the world leaps at the end: until then all stays as it was. Nothing ends by itself: whoever knows whether it is still the same world ends what is over, or moves it on.
	 * @param out left and right in turn, added to what is there. Null: nobody listens yet
	 */
	void pass(Ears from, Ears to, double partBefore, double part, boolean cut, long first, int count, float @Nullable [] out) {
		boolean holds = cut || to.isCutFrom(from);
		for (Iterator<Voice> each = voices.iterator(); each.hasNext(); ) {
			Voice one = each.next();
			if (one.begins >= first + count) {
				one.arrives(to, part);
				continue;
			}
			Level begin = one.level;
			if (begin == null) {
				// Its first frame: it was at its place from the beginning.
				State now = one.now;
				one.now = one.before;
				begin = one.level(from, partBefore);
				one.now = now;
				one.left = begin.left;
				one.right = begin.right;
			}
			Level next = one.level(to, part), end = holds ? new Level(begin.left, begin.right, next.step) : next;
			int skip = (int) Math.max(0, one.begins - first);
			if (out != null) mix(one, begin, end, first, count, skip, out);
			one.at += begin.step * (count - skip) + (end.step - begin.step) * ((double) count * count - (double) skip * skip) / (2.0 * count);
			one.left = end.left;
			one.right = end.right;
			one.level = next;
			if (one.kind.loops) one.at %= one.round();
			if (first + count >= one.fades + SMOOTH || one.fades <= one.begins && one.fades < first + count || !one.kind.loops && one.at >= one.samples.length()) {
				each.remove();
				one.end();
			}
		}
	}

	private void mix(Voice one, Level begin, Level end, long first, int count, int skip, float[] out) {
		Samples samples = one.samples;
		int channels = samples.channels;
		boolean loops = one.kind.loops, wraps = loops && one.kind.gap == 0;
		double turn = (end.step - begin.step) / (2.0 * count), behind = begin.step * skip + turn * skip * skip;
		double jumpLeft = one.left - begin.left, jumpRight = one.right - begin.right;
		if (!loops) samples.reach((long) one.at - 1, (long) (one.at + Math.max(begin.step, end.step) * count) + 4);
		long length = samples.length();
		double round = loops ? one.round() : 0;
		short[] data = samples.data;
		long low = samples.from, high = low + samples.count;
		for (int n = skip; n < count; n++) {
			double at = one.at + begin.step * n + turn * n * n - behind;
			if (loops) at %= round;
			else if (at >= length) break;
			long moment = (long) at;
			double part = at - moment, way = (double) n / count;
			double left = begin.left + (end.left - begin.left) * way, right = begin.right + (end.right - begin.right) * way;
			if (n < SMOOTH) {
				double old = 1 - (double) n / SMOOTH;
				left += jumpLeft * old;
				right += jumpRight * old;
			}
			long sample = first + n;
			double fade = 1;
			if (one.soft) fade = Math.min(1, (double) (sample - one.begins + 1) / SMOOTH);
			if (sample >= one.fades) fade *= Math.max(0, 1 - (double) (sample - one.fades + 1) / SMOOTH);
			if (fade <= 0) continue;
			double a = curve(data, channels, 0, moment, part, low, high, wraps, length), b = channels > 1 ? curve(data, channels, 1, moment, part, low, high, wraps, length) : a;
			out[2 * n] += (float) (a * left * fade * SCALE);
			out[2 * n + 1] += (float) (b * right * fade * SCALE);
		}
	}

	/** Between two moments, on a smooth curve through the four around. */
	private static double curve(short[] data, int channels, int channel, long moment, double part, long low, long high, boolean wraps, long length) {
		double b = value(data, channels, channel, moment, low, high, wraps, length);
		if (part == 0) return b;
		double a = value(data, channels, channel, moment - 1, low, high, wraps, length), c = value(data, channels, channel, moment + 1, low, high, wraps, length), d = value(data, channels, channel, moment + 2, low, high, wraps, length);
		return b + part * (c - a + part * (2 * a - 5 * b + 4 * c - d + part * (3 * (b - c) + d - a))) / 2;
	}

	private static double value(short[] data, int channels, int channel, long moment, long low, long high, boolean wraps, long length) {
		if (wraps) moment = moment < 0 ? moment + length : moment >= length ? moment - length : moment;
		return moment < low || moment >= high ? 0 : data[(int) (moment - low) * channels + channel];
	}

	void close() {
		voices.forEach(Voice::end);
		voices.clear();
	}
}
