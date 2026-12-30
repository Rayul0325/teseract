package teseract.replay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.LongPredicate;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;

/** Which land came late, and whether a camera sees that. */
class LateLandTest {
	/** All that a server sends which sends so far. */
	private static Set<Long> around(int x, int z, int far) {
		Set<Long> all = new HashSet<>();
		for (int i = -far - 2; i <= far + 2; i++) for (int j = -far - 2; j <= far + 2; j++) if (LateLand.distance(x, z, LateLand.pack(x + i, z + j)) <= far) all.add(LateLand.pack(x + i, z + j));
		return all;
	}

	private static Set<Long> without(Set<Long> all, LongPredicate which) {
		Set<Long> left = new HashSet<>(all);
		left.removeIf(which::test);
		return left;
	}

	@Test
	void countsAsTheServerDoes() {
		// A game with 5 chunks of view has 157 of them.
		assertEquals(157, around(-10, 7, 5).size());
		for (int[] one : new int[][] {{0, 0}, {-1, 5}, {7, -3}, {-2_000_000, 1_999_999}}) {
			assertEquals(one[0], LateLand.x(LateLand.pack(one[0], one[1])));
			assertEquals(one[1], LateLand.z(LateLand.pack(one[0], one[1])));
		}
	}

	@Test
	void whatComesLaterIsMissingWithItsNeighbors() {
		Set<Long> all = around(0, 0, 5);
		assertTrue(new LateLand(all, 0, 0, 5).isWhole());
		LateLand late = new LateLand(without(all, one -> one == LateLand.pack(2, 1)), 0, 0, 5);
		assertFalse(late.isWhole());
		assertEquals(Map.of(), late.holes(), "nothing is said about land that never comes");
		late.comes(12, LateLand.pack(2, 1));
		late.comes(40, LateLand.pack(2, 1));
		assertEquals(9, late.holes().size());
		assertTrue(late.holes().values().stream().allMatch(tick -> tick == 12));
	}

	/** At the edge of what the server sends, land is there that is never drawn, because it has no neighbors. That is no hole. */
	@Test
	void theOutermostRowIsNoHole() {
		LateLand late = new LateLand(without(around(0, 0, 5), one -> LateLand.x(one) >= 5), 0, 0, 5);
		around(0, 0, 5).stream().filter(one -> LateLand.x(one) >= 5).forEach(one -> late.comes(3, one));
		assertTrue(late.holes().keySet().stream().allMatch(one -> LateLand.x(one) == 4 || LateLand.x(one) == 5));
		assertFalse(late.holes().containsKey(LateLand.pack(6, 0)));
	}

	/** The server could send 10 chunks far, but the player wants 5. What comes as the player walks was not late. */
	@Test
	void whatComesBecauseThePlayerWalksIsNotLate() {
		LateLand late = new LateLand(around(0, 0, 5), 0, 0, 10);
		assertFalse(late.isWhole());
		for (int step = 1; step < 5; step++) {
			late.goes(step, 0);
			for (long one : around(step, 0, 5)) if (!around(step - 1, 0, 5).contains(one)) late.comes(step * 80, one);
		}
		assertEquals(Map.of(), late.holes());
	}

	// ---- what is seen of it

	/** Flat ground up to height 64, with the land of 5 chunks around 0, and a wall in the row z = 1 if wanted. */
	private static long seen(Map<Long, Long> holes, double x, double y, double z, double yaw, double pitch, boolean wall) {
		Set<Long> all = around(0, 0, 5);
		return Sight.holes(x, y, z, new Quaternionf().rotationYXZ((float) Math.toRadians(180 - yaw), (float) Math.toRadians(-pitch), 0), 70, 16 / 9.0, 5, -64, 319, holes, new Sight.Ground() {
			@Override
			public boolean isDrawn(long chunk) {
				return all.contains(chunk);
			}

			@Override
			public boolean isSolid(int bx, int by, int bz) {
				return by < 64 || wall && bz >> 4 == 1 && by < 200;
			}
		});
	}

	@Test
	void onlyWhatIsSeenCounts() {
		Map<Long, Long> south = new java.util.HashMap<>();
		for (int i = -4; i <= 4; i++) for (int j = 2; j <= 4; j++) south.put(LateLand.pack(i, j), 7L + j);
		// Yaw 0 looks to the south, where z grows.
		assertEquals(10, seen(south, 8, 80, 8, 0, 20, false), "the last row does not count");
		assertEquals(-1, seen(south, 8, 80, 8, 180, 20, false), "it is behind the camera");
		assertEquals(-1, seen(south, 8, 80, 8, 0, -40, false), "the camera looks at the sky");
		assertEquals(-1, seen(south, 8, 66, 8, 0, 10, true), "a wall is before it");
		assertEquals(-1, seen(south, 8, 40, 8, 0, 10, false), "the camera is in the ground");
		assertEquals(-1, seen(Map.of(), 8, 80, 8, 0, 20, false));
		// From beside the land, as the picture that began all this, and from so far that the game draws nothing.
		assertEquals(11, seen(south, 8, 100, 100, 180, 25, false));
		assertEquals(-1, seen(south, 8, 100, 400, 180, 25, false));
	}

	/** In every flight the last row comes some ticks late. From the player's eyes that is a line at the end of what is drawn. */
	@Test
	void aRowAtTheFarEdgeIsNotWorthAWord() {
		Map<Long, Long> edge = new java.util.HashMap<>();
		for (int i = -3; i <= 3; i++) edge.put(LateLand.pack(i, 4), 5L);
		assertEquals(-1, seen(edge, 8, 65.6, 8, 0, 5, false));
		assertEquals(-1, seen(edge, 8, 84, -4, 0, 10, false));
	}
}
