package teseract.export;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.Test;

final class MixerTest {
	private static final int RATE = 48_000, FRAME = 800;
	private static final Mixer.Kind PLAIN = new Mixer.Kind(16, false, false, 0), EVERYWHERE = new Mixer.Kind(0, true, false, 0), ROUND = new Mixer.Kind(0, true, true, 0);
	/** How loud something in front is in each ear. */
	private static final double FRONT = 0.5957;

	private static Mixer.Ears ears(double x, double yaw) {
		double a = Math.toRadians(yaw);
		return new Mixer.Ears(x, 0, 0, new double[] {-Math.cos(a), 0, -Math.sin(a)}, new double[] {0, 1, 0}, new double[] {-Math.sin(a), 0, Math.cos(a)});
	}

	private static Samples tone(double hertz, int rate, double seconds) {
		short[] data = new short[(int) (rate * seconds)];
		for (int i = 0; i < data.length; i++) data[i] = (short) Math.round(16_384 * Math.sin(2 * Math.PI * hertz * i / rate));
		return new Samples.Whole(1, rate, data);
	}

	private static Samples flat(double seconds) {
		short[] data = new short[(int) (RATE * seconds)];
		Arrays.fill(data, (short) 16_384);
		return new Samples.Whole(1, RATE, data);
	}

	private static Mixer.State at(double volume, double pitch, double x, double y, double z) {
		return new Mixer.State(volume, pitch, x, y, z);
	}

	private static float[] pass(Mixer mixer, Mixer.Ears from, Mixer.Ears to, int frame, boolean cut) {
		float[] out = new float[FRAME * 2];
		mixer.pass(from, to, 1, 1, cut, (long) frame * FRAME, FRAME, out);
		return out;
	}

	@Test
	void aSoundBeginsAtItsSampleAndEndsWithItsFile() {
		Mixer mixer = new Mixer(RATE);
		mixer.begin(flat(0.01), EVERYWHERE, at(1, 1, 0, 0, 0), 123, 0);
		float[] out = pass(mixer, ears(0, 0), ears(0, 0), 0, false);
		for (int n = 0; n < FRAME; n++) assertEquals(n >= 123 && n < 123 + 480 ? 0.5 * FRONT : 0, out[2 * n], 1e-3, "sample " + n);
		assertEquals(0, mixer.count());
	}

	@Test
	void anotherRateAndPitchKeepTheTone() {
		for (double pitch : new double[] {0.5, 1, 1.7}) {
			Mixer mixer = new Mixer(RATE);
			mixer.begin(tone(440, 44_100, 1), EVERYWHERE, at(1, pitch, 0, 0, 0), 0, 0);
			for (int frame = 0; frame < 5; frame++) {
				float[] out = pass(mixer, ears(0, 0), ears(0, 0), frame, false);
				for (int n = 0; n < FRAME; n++) assertEquals(0.5 * FRONT * Math.sin(2 * Math.PI * 440 * pitch * (frame * FRAME + n) / RATE), out[2 * n], 2e-3);
			}
		}
	}

	@Test
	void whatIsFarAwayIsQuietAndWhatIsBesideIsOnThatSide() {
		Mixer mixer = new Mixer(RATE);
		// Looking south, west is on the right.
		mixer.begin(flat(1), PLAIN, at(0.5, 1, -8, 0, 0), 0, 0);
		float[] out = pass(mixer, ears(0, 0), ears(0, 0), 0, false);
		assertEquals(0, out[600], 1e-3);
		assertEquals(0.5 * 0.5 * 0.5, out[601], 1e-3);
		// Turned around it is on the left.
		pass(mixer, ears(0, 0), ears(0, 180), 1, false);
		out = pass(mixer, ears(0, 180), ears(0, 180), 2, false);
		assertEquals(0.5 * 0.5 * 0.5, out[1200], 1e-3);
		mixer = new Mixer(RATE);
		mixer.begin(flat(1), PLAIN, at(1, 1, 16.5, 0, 0), 0, 0);
		assertEquals(0, Arrays.stream(boxed(pass(mixer, ears(0, 0), ears(0, 0), 0, false))).mapToDouble(Math::abs).max().orElseThrow());
	}

	private static Double[] boxed(float[] all) {
		Double[] boxed = new Double[all.length];
		for (int i = 0; i < all.length; i++) boxed[i] = (double) all[i];
		return boxed;
	}

	private static double[] doubles(Double[] all) {
		return Arrays.stream(all).mapToDouble(Double::doubleValue).toArray();
	}

	@Test
	void aFileForTwoEarsIsPlayedAsItIs() {
		Mixer mixer = new Mixer(RATE);
		short[] data = new short[4000];
		for (int i = 0; i < 2000; i++) data[2 * i] = 16_384;
		mixer.begin(new Samples.Whole(2, RATE, data), PLAIN, at(1, 1, 500, 0, 0), 0, 0);
		float[] out = pass(mixer, ears(0, 0), ears(0, 0), 0, false);
		assertEquals(0.5, out[800], 1e-6);
		assertEquals(0, out[801], 1e-6);
	}

	/** No sample is further from the last one than a loud tone would have it. */
	private static void smooth(float[] all, double most) {
		for (int i = 2; i < all.length; i++) assertTrue(Math.abs(all[i] - all[i - 2]) < most, "a step of " + (all[i] - all[i - 2]) + " at " + i / 2);
	}

	private static float[] join(float[]... parts) {
		float[] all = new float[Arrays.stream(parts).mapToInt(part -> part.length).sum()];
		int at = 0;
		for (float[] part : parts) {
			System.arraycopy(part, 0, all, at, part.length);
			at += part.length;
		}
		return all;
	}

	@Test
	void movingCamerasAndCutsMakeNoClicks() {
		Mixer mixer = new Mixer(RATE);
		Mixer.Voice voice = mixer.begin(flat(10), PLAIN, at(1, 1, -4, 0, 1), 0, 0.1);
		assertNotNull(voice);
		// Another world is there after the last cut.
		voice.stop(5 * FRAME);
		float[] all = join(pass(mixer, ears(0, 0), ears(3, 20), 0, false), pass(mixer, ears(3, 20), ears(-100, 0), 1, false), pass(mixer, ears(-100, 0), ears(-8, 0), 2, false), pass(mixer, ears(-8, 0), ears(-8, 180), 3, false), pass(mixer, ears(-8, 180), ears(-8, 180), 4, true),
				pass(mixer, ears(-8, 180), ears(-8, 180), 5, false));
		smooth(all, 0.004);
		// The camera leaps at the end of a frame, not on the way there.
		assertEquals(all[2 * FRAME * 2 - 1], all[2 * FRAME + 1], 1e-6);
		assertEquals(0, all[2 * (2 * FRAME + 300)], 1e-6);
		// After that the old sound is gone.
		assertEquals(0, all[2 * (5 * FRAME + 300)], 1e-6);
		assertEquals(0, mixer.count());
	}

	/** The world leaps, but it is the same one. Whoever knows more about a sound says so; by itself nothing ends. */
	@Test
	void aLeapEndsNothingByItself() {
		Mixer mixer = new Mixer(RATE);
		mixer.begin(tone(200, 44_100, 0.1), ROUND, at(1, 1, 0, 0, 0), 0, 0);
		float[] all = {};
		for (int frame = 0; frame < 12; frame++) all = join(all, pass(mixer, ears(0, 0), ears(0, 0), frame, frame % 3 == 1));
		for (int n = 0; n < 12 * FRAME; n++) assertEquals(0.5 * FRONT * Math.sin(2 * Math.PI * 200 * n / RATE), all[2 * n], 2e-3);
		assertEquals(1, mixer.count());
	}

	@Test
	void whatIsStoppedFadesQuickly() {
		Mixer mixer = new Mixer(RATE);
		Mixer.Voice voice = mixer.begin(flat(1), EVERYWHERE, at(1, 1, 0, 0, 0), 0, 0);
		assertNotNull(voice);
		voice.stop(400);
		float[] out = pass(mixer, ears(0, 0), ears(0, 0), 0, false);
		assertEquals(0.5 * FRONT, out[2 * 399], 1e-3);
		assertEquals(0, out[2 * 640], 1e-6);
		smooth(Arrays.copyOfRange(out, 20, out.length), 0.004);
		assertEquals(0, mixer.count());
	}

	@Test
	void whatWasPlayingAlreadyBeginsInTheMiddle() {
		Mixer mixer = new Mixer(RATE);
		assertNull(mixer.begin(tone(100, RATE, 1), EVERYWHERE, at(1, 1, 0, 0, 0), 0, 1.5));
		mixer.begin(tone(100, RATE, 1), EVERYWHERE, at(1, 1, 0, 0, 0), 0, 0.5025);
		mixer.look(ears(0, 0), 1);
		float[] out = pass(mixer, ears(0, 0), ears(0, 0), 0, false);
		assertEquals(0.5 * FRONT * Math.sin(2 * Math.PI * 100 * (0.5025 + 500.0 / RATE)), out[1000], 1e-3);
	}

	@Test
	void loopsHaveNoSeam() {
		Mixer mixer = new Mixer(RATE);
		mixer.begin(tone(200, 44_100, 0.1), ROUND, at(1, 1.1, 0, 0, 0), 0, 0);
		float[] all = {};
		for (int frame = 0; frame < 60; frame++) all = join(all, pass(mixer, ears(0, 0), ears(0, 0), frame, false));
		for (int n = 0; n < 60 * FRAME; n++) assertEquals(0.5 * FRONT * Math.sin(2 * Math.PI * 220 * n / RATE), all[2 * n], 2e-3);
		assertEquals(1, mixer.count());
	}

	/** Moving things, a moving camera, other pitches, loops, cuts and sounds that stop: all by chance. */
	private static final class Story {
		private final Random random;
		private final Mixer mixer = new Mixer(RATE);
		private final java.util.List<Mixer.Voice> moving = new java.util.ArrayList<>();
		private Mixer.Ears ears = ears(0, 0);
		private int frame;

		Story(long seed) {
			random = new Random(seed);
			mixer.look(ears, 1);
		}

		private Mixer.State state() {
			return at(random.nextDouble(), 0.5 + random.nextDouble() * 1.5, random.nextDouble() * 20 - 10, random.nextDouble() * 4, random.nextDouble() * 20 - 10);
		}

		float[] next(boolean heard) {
			if (random.nextInt(4) == 0) {
				double length = random.nextDouble() * 0.7 + 0.01;
				Samples whole = tone(100 + random.nextInt(900), random.nextBoolean() ? 44_100 : 22_050, length);
				Samples samples = random.nextBoolean() ? whole : flow((Samples.Whole) whole);
				boolean loops = samples == whole && random.nextInt(3) == 0;
				Mixer.Voice voice = mixer.begin(samples, new Mixer.Kind(random.nextBoolean() ? 16 : 0, random.nextInt(4) == 0, loops, loops && random.nextBoolean() ? 0.05 : 0), state(), (long) frame * FRAME + random.nextInt(FRAME), 0);
				if (voice != null) moving.add(voice);
			}
			for (Mixer.Voice one : moving) if (random.nextInt(3) == 0) one.moved(state());
			if (random.nextInt(10) == 0 && !moving.isEmpty()) moving.remove(random.nextInt(moving.size())).stop((long) frame * FRAME + random.nextInt(FRAME));
			Mixer.Ears to = random.nextInt(12) == 0 ? ears(random.nextDouble() * 400 - 200, random.nextDouble() * 360) : ears(ears.x() + random.nextDouble() - 0.5, random.nextDouble() * 20);
			float[] out = heard ? new float[FRAME * 2] : null;
			double before = random.nextDouble(), part = random.nextDouble();
			mixer.pass(ears, to, before, part, random.nextInt(25) == 0, (long) frame * FRAME, FRAME, out);
			ears = to;
			frame++;
			return out;
		}
	}

	static Samples flow(Samples.Whole of) {
		int[] at = {0};
		Random random = new Random(3);
		return new Samples.Flow(of.channels, of.rate, of.length(), new Samples.Reader() {
			@Override
			public short[] next() {
				if (at[0] == of.data.length) return null;
				int to = Math.min(of.data.length, at[0] + (1 + random.nextInt(2000)) * of.channels);
				short[] piece = Arrays.copyOfRange(of.data, at[0], to);
				at[0] = to;
				return piece;
			}

			@Override
			public void close() {}
		});
	}

	@Test
	void aVideoThatGoesOnLaterHasTheSameSamples() {
		for (int seed = 0; seed < 20; seed++) {
			Story whole = new Story(seed);
			float[][] all = new float[200][];
			double loudest = 0;
			for (int i = 0; i < all.length; i++) {
				all[i] = whole.next(true);
				for (float one : all[i]) loudest = Math.max(loudest, Math.abs(one));
			}
			assertTrue(loudest > 0.1, "nothing to hear");
			for (int from : new int[] {1, 50, 133}) {
				Story later = new Story(seed);
				for (int i = 0; i < from; i++) later.next(false);
				for (int i = from; i < all.length; i++) assertArrayEquals(all[i], later.next(true), 0, "seed " + seed + ", from " + from + ", frame " + i);
			}
		}
	}

	@Test
	void aLongFileIsReadWhileItPlays() {
		Samples.Whole whole = (Samples.Whole) tone(300, 44_100, 5);
		for (double since : new double[] {0, 3.2}) {
			Mixer a = new Mixer(RATE), b = new Mixer(RATE);
			a.begin(whole, EVERYWHERE, at(1, 1, 0, 0, 0), 0, since);
			b.begin(flow(whole), EVERYWHERE, at(1, 1, 0, 0, 0), 0, since);
			for (int frame = 0; frame < 400; frame++) assertArrayEquals(pass(a, ears(0, 0), ears(0, 0), frame, false), pass(b, ears(0, 0), ears(0, 0), frame, false), 0, "frame " + frame);
			assertEquals(0, a.count());
			assertEquals(0, b.count());
		}
		assertEquals(0, doubles(boxed(new float[1]))[0]);
	}
}
