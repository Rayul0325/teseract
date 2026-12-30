package teseract.editor.model;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class LensTest {
	private static void at(double[] place, double x, double y, double z) {
		assertArrayEquals(new double[] {x, y, z}, place, 1e-9);
	}

	@Test
	void itOpensAsWideAsTheCameraSees() {
		// Level to the south, where the west is on the right. 90 degrees high and twice as wide: 1 ahead is 1 up and 2 aside.
		double[][] all = new Lens(10, 70, 5, 0, 0, 0, 90).corners(2, Math.sqrt(6));
		at(all[0], 12, 71, 6);
		at(all[1], 8, 71, 6);
		at(all[2], 8, 69, 6);
		at(all[3], 12, 69, 6);
		assertEquals(10, all[5][0], 1e-9);
		assertTrue(all[5][1] > all[4][1] && all[4][1] > 71, "the mark stands on top");
	}

	@Test
	void whoeverStandsBeforeItIsFaced() {
		Lens south = new Lens(0, 70, 0, 0, 0, 30, 70);
		double[][] all = south.corners(1.8, 1);
		assertTrue(south.faces(all, 0, 70, 9));
		assertTrue(south.faces(all, 3, 72, 9), "a little aside");
		assertFalse(south.faces(all, 0, 70, -9), "behind it");
		assertFalse(south.faces(all, 9, 70, 0), "beside it");
	}

	@Test
	void itTurnsAsTheGameDoes() {
		double[][] east = new Lens(0, 0, 0, -90, 0, 0, 90).corners(1, Math.sqrt(3)), down = new Lens(0, 0, 0, 0, 90, 0, 90).corners(1, Math.sqrt(3));
		at(east[1], 1, 1, 1);
		for (int i = 0; i < 4; i++) assertEquals(-1, down[i][1], 1e-9, "it looks at the ground");
	}

	@Test
	void itLeansClockwise() {
		// By a quarter: what was up is now on its right, to the south that is the west.
		double[] tip = new Lens(0, 0, 0, 0, 0, 90, 90).corners(1, Math.sqrt(3))[5];
		assertTrue(tip[0] < -1 && Math.abs(tip[1]) < 1e-9, tip[0] + " " + tip[1]);
	}
}
