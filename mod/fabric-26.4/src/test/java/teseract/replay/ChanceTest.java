package teseract.replay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** The same tick and the same thing give the same chance, anything else another one. */
class ChanceTest {
	private static List<Long> some(long what, long tick) {
		Chance.about(what, tick);
		return Stream.generate(Chance::next).limit(5).toList();
	}

	@Test
	void followsFromTheTickAndTheThing() {
		assertEquals(some(7, 100), some(7, 100));
		Set<Long> all = new HashSet<>();
		for (long tick = 0; tick < 100; tick++) for (long what = 0; what < 100; what++) all.addAll(some(what, tick));
		assertEquals(50_000, all.size());
	}

	@Test
	void isOnlyHeldInItsThread() {
		assertFalse(Chance.isHeld());
		try (Chance.Held _ = Chance.hold()) {
			assertTrue(Chance.isHeld());
			assertFalse(CompletableFuture.supplyAsync(Chance::isHeld).join());
		}
		assertFalse(Chance.isHeld());
	}
}
