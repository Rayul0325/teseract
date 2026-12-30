package teseract.export;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import teseract.link.Cameras;
import teseract.link.Cameras.Camera;
import teseract.link.Facts;

class CutsTest {
	private static Camera at(double x, double yaw, double time) {
		return new Camera(x, 70, 0, yaw, 10, 0, 70, 0, time, null, false, null);
	}

	private static boolean cut(double... x) {
		return Cuts.isCut(at(x[0], 0, 0), at(x[1], 0, 0), at(x[2], 0, 0), at(x[3], 0, 0));
	}

	@Test
	void aCameraThatHoldsAndLeapsIsCut() {
		assertTrue(cut(0, 0, 5, 5));
		assertTrue(cut(0, 0.2, 9, 9.2));
		assertTrue(Cuts.isCut(at(0, 0, 0), at(0, 0, 0), at(0, 60, 0), at(0, 60, 0)));
		assertTrue(Cuts.isCut(null, at(0, 0, 0), at(3, 0, 0), null));
		// The light is another one.
		assertTrue(Cuts.isCut(at(0, 0, 6000), at(0, 0, 6000), at(0, 0, 18_000), at(0, 0, 18_000)));
	}

	private static Camera seen(double fog, double red, double rain) {
		return new Camera(0, 70, 0, 0, 10, 0, 70, 0, 0, null, false, new Cameras.Look(new Cameras.Fog(fog / 2, fog), null, new Cameras.Color(red, 0, 0), new Cameras.Weather(rain, 0, Facts.Falls.BY_BIOME), null));
	}

	@Test
	void anotherSkyIsACut() {
		Camera a = seen(60, 0, 0);
		assertFalse(Cuts.isCut(a, a, a, a));
		assertTrue(Cuts.isCut(a, a, seen(10, 0, 0), seen(10, 0, 0)));
		assertTrue(Cuts.isCut(a, a, seen(60, 200, 0), seen(60, 200, 0)));
		assertTrue(Cuts.isCut(a, a, seen(60, 0, 1), seen(60, 0, 1)));
		// It comes slowly, or quickly but evenly.
		assertFalse(Cuts.isCut(a, a, seen(59, 3, 0.02), seen(58, 6, 0.04)));
		assertFalse(Cuts.isCut(seen(60, 0, 0), seen(60, 60, 0.3), seen(60, 120, 0.6), seen(60, 180, 0.9)));
		// Far away nobody sees it.
		assertFalse(Cuts.isCut(seen(1000, 0, 0), seen(1000, 0, 0), seen(1100, 0, 0), seen(1100, 0, 0)));
		// A scene without a look has none to cut.
		assertFalse(Cuts.isCut(a, a, at(0, 0, 0), at(0, 0, 0)));
	}

	@Test
	void aCameraThatMovesIsNot() {
		assertFalse(cut(0, 0, 0, 0));
		assertFalse(cut(0, 6, 12, 18));
		// It starts, and it stops.
		assertFalse(cut(0, 0, 0.9, 1.8));
		assertFalse(cut(0, 6, 11, 11.5));
		// Once around, and over midnight.
		assertFalse(Cuts.isCut(at(0, 358, 0), at(0, 359.5, 0), at(0, 1, 0), at(0, 2.5, 0)));
		assertFalse(Cuts.isCut(at(0, 0, 23_600), at(0, 0, 23_900), at(0, 0, 200), at(0, 0, 500)));
	}
}
