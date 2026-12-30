package teseract.export;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.function.IntToDoubleFunction;
import org.junit.jupiter.api.Test;

final class MomentsTest {
	private static Moments of(double fps, int frames, IntToDoubleFunction world) {
		Moments moments = new Moments(fps, frames, 1000, 48_000);
		for (int i = 0; i <= frames; i++) moments.put(i, world.applyAsDouble(i));
		return moments;
	}

	@Test
	void whatHappensAtNormalSpeedIsHeardAtItsTime() {
		Moments moments = of(60, 300, i -> i / 3.0);
		for (int tick = 1; tick < 90; tick++) {
			// It is seen for the first time in the first frame after it.
			int frame = tick * 3 + 1;
			assertTrue(moments.world(frame) > tick && moments.world(frame - 1) <= tick + 1e-9);
			assertEquals(tick * 2400, moments.at(tick, frame), 1);
			assertEquals(tick / 20.0, 290 / 60.0 - moments.since(tick, 290), 1e-9);
		}
	}

	@Test
	void inSlowMotionItIsHeardLater() {
		Moments moments = of(24, 480, i -> i * 20 / 24.0 / 4);
		// Tick 10 is half a second of the world and two seconds of the video.
		assertEquals(96_000, moments.at(10, 49), 1);
		assertEquals(3, moments.since(10, 120), 1e-9);
		assertEquals(0, moments.since(10, 48), 1e-9);
	}

	@Test
	void whileTheWorldStandsStillNothingBeginsUntilItGoesOn() {
		Moments moments = of(10, 100, i -> i < 20 ? i * 2 : i < 60 ? 40 : 40 + (i - 60) * 2);
		assertEquals(6 * 48_000, moments.at(40, 61));
		assertEquals(0, moments.since(40, 60), 1e-9);
		assertEquals(1, moments.since(40, 70), 1e-9);
		assertEquals(2 + 4 + 0.5, moments.since(0, 65), 1e-9);
	}

	@Test
	void beforeTheVideoTheWorldWentAtItsOwnSpeed() {
		Moments moments = of(60, 60, i -> 100 + i);
		assertEquals(2.5, moments.since(50, 0), 1e-9);
		assertEquals(2.5 + 0.5, moments.since(50, 30), 1e-9);
	}

	@Test
	void aLeapIsACutButATimeLapseIsNot() {
		Moments leap = of(60, 60, i -> i < 30 ? i / 3.0 : 500 + (i - 30) * 10);
		for (int i = 0; i <= 60; i++) assertEquals(i == 30, leap.isCut(i), "frame " + i);
		assertEquals(2, leap.since(460, 30), 1e-9);
		assertEquals(2 + 0.25, leap.since(460, 45), 1e-9);
		Moments back = of(60, 60, i -> i < 30 ? 500 + i : i);
		assertTrue(back.isCut(30));
		assertFalse(back.isCut(31));
		// A day in five seconds, after a while at normal speed.
		Moments lapse = new Moments(60, 400, 30_000, 48_000);
		for (int i = 0; i <= 400; i++) lapse.put(i, i < 50 ? i / 3.0 : i < 350 ? 50 / 3.0 + (i - 50) * 80 : 24_016 + (i - 350) / 3.0);
		for (int i = 0; i <= 400; i++) assertFalse(lapse.isCut(i), "frame " + i);
	}

	@Test
	void theEndOfTheRecordingIsTheEnd() {
		Moments moments = new Moments(60, 10, 5, 48_000);
		for (int i = 0; i <= 10; i++) moments.put(i, i);
		assertEquals(5, moments.world(10));
		assertEquals(6, moments.ticks(10));
		assertEquals(1, moments.part(10));
	}

	@Test
	void theWayToAFrameBeginsAtTheFirstOneIfThatIsNear() {
		Moments moments = of(60, 600, i -> i / 3.0);
		assertEquals(0, moments.lead(500, 1000, 100_000));
		assertEquals(0, moments.lead(0, 1000, 100_000));
		assertEquals(500 - 300, moments.lead(500, 100, 100_000), 1);
		assertEquals(450, moments.lead(500, 1000, 50));
		// Nobody runs through what the video leaves out.
		Moments leap = of(60, 60, i -> i < 30 ? i : 900 + i);
		assertEquals(0, leap.lead(60, 100, 100_000));
	}

	@Test
	void samplesAreThoseOfTheProtocol() {
		Moments moments = of(23.976, 2400, i -> i);
		long all = 0;
		for (int i = 0; i < 2400; i++) all += moments.sample(i + 1) - moments.sample(i);
		assertEquals((long) Math.floor(2400 * 48_000 / 23.976 + 0.5), all);
	}
}
