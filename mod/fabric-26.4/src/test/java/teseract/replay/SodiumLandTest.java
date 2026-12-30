package teseract.replay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SodiumLandTest {
	/** Frames with so many nanoseconds between them, until the land counts as complete. */
	private static int frames(SodiumLand land, long each) {
		for (int frame = 1; frame < 100_000; frame++) if (land.isCalm(true, frame * each)) return frame;
		return -1;
	}

	/** Without Sodium nothing is known of it, as with one that has other names inside. */
	@Test
	void anUnknownOneIsWaitedForAlsoByTheClock() {
		// 1000 frames in a second.
		assertEquals(2001, frames(new SodiumLand(), 1_000_000));
		// 10 frames in a second.
		assertEquals(60, frames(new SodiumLand(), 100_000_000));
	}

	@Test
	void buildingBeginsTheWaitAnew() {
		SodiumLand land = new SodiumLand();
		for (int frame = 0; frame < 900; frame++) assertFalse(land.isCalm(true, frame * 1_000_000L));
		assertFalse(land.isCalm(false, 900_000_000));
		assertFalse(land.isCalm(true, 1_500_000_000));
		for (int frame = 0; frame < 100; frame++) assertFalse(land.isCalm(true, 1_600_000_000));
		assertFalse(land.isCalm(true, 3_400_000_000L));
		assertTrue(land.isCalm(true, 3_500_000_000L));
	}

	/** A video would take two seconds for each of its pictures. */
	@Test
	void theClockCountsOnlyAfterALeap() {
		SodiumLand land = new SodiumLand();
		frames(land, 1_000_000);
		land.follows(true);
		assertFalse(land.isCalm(false, 3_000_000_000L));
		int frame = 1;
		while (!land.isCalm(true, 3_000_000_000L + frame * 1_000_000L)) frame++;
		assertEquals(60, frame);
		land.follows(false);
		assertEquals(2001, frames(land, 1_000_000));
	}
}
