package teseract.editor;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class TriesTest {
	@Test
	void aPlainViewIsNotTriedForEver() {
		Tries tries = new Tries();
		int taken = 0;
		// A minute at 100 frames in a second.
		for (int i = 0; i < 6000; i++) if (tries.isWorth(3, i * 10_000_000L)) taken++;
		assertEquals(Tries.MOST, taken);
	}

	@Test
	void anotherMomentIsWorthATry() {
		Tries tries = new Tries();
		long now = 5;
		assertTrue(tries.isWorth(0, now));
		assertFalse(tries.isWorth(1, now + 1), "not right after the last one");
		assertTrue(tries.isWorth(1, now + Tries.PATIENCE));
		for (int i = 2; i < 10; i++) tries.isWorth(1, now + i * Tries.PATIENCE);
		assertFalse(tries.isWorth(1, now + 20 * Tries.PATIENCE));
		assertTrue(tries.isWorth(2, now + 21 * Tries.PATIENCE));
	}
}
