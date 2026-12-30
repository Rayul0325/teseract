package teseract.editor.model;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ShuttleTest {
	/** What the speed is after each letter: J and L, and j and l with Shift. */
	private static double[] after(String keys) {
		double[] all = new double[keys.length()];
		double now = 0;
		for (int i = 0; i < all.length; i++) all[i] = now = switch (keys.charAt(i)) {
			case 'L' -> Shuttle.press(now, true);
			case 'J' -> Shuttle.press(now, false);
			case 'l' -> Shuttle.slow(now, true);
			default -> Shuttle.slow(now, false);
		};
		return all;
	}

	@Test
	void fasterWithEachPressAndSlowerAgainstIt() {
		assertArrayEquals(new double[] {1, 2, 4, 8, 8}, after("LLLLL"));
		assertArrayEquals(new double[] {-1, -2, -4, -8, -8}, after("JJJJJ"));
		assertArrayEquals(new double[] {1, 2, 4, 2, 1, -1, -2}, after("LLLJJJJ"));
		assertArrayEquals(new double[] {-1, -2, -1, 1, 2}, after("JJLLL"));
	}

	@Test
	void slowlyIsAWayOfItsOwn() {
		assertArrayEquals(new double[] {0.25, 0.5, 0.25, 1, 2}, after("lllLL"));
		assertArrayEquals(new double[] {-0.25, -0.5, -1}, after("jjJ"));
		assertArrayEquals(new double[] {4, -0.25, 1}, new double[] {after("LLL")[2], after("LLLj")[3], after("LLLjL")[4]});
		assertEquals(0.25, after("Jl")[1]);
	}
}
