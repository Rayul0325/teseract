package teseract.editor.model;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Random;
import org.junit.jupiter.api.Test;

class AxisTest {
	private static Axis axis(double seconds) {
		Axis axis = new Axis();
		axis.place(300, 1900);
		axis.length(seconds);
		return axis;
	}

	@Test
	void everythingIsSeenAtFirstAndPlacesGoBothWays() {
		Axis axis = axis(24);
		assertTrue(axis.isWhole());
		assertTrue(axis.x(0) > 300 && axis.x(0) < 340);
		assertTrue(axis.x(24) < 1900 && axis.x(24) > 1700);
		for (double t : new double[] {0, 3.3, 24}) assertEquals(t, axis.at(axis.x(t)), 1e-3);
		axis.length(48);
		assertTrue(axis.isWhole(), "whoever saw everything still does");
	}

	@Test
	void zoomKeepsTheMomentUnderTheMouse() {
		Axis axis = axis(60);
		float x = axis.x(20);
		axis.zoom(4, 20);
		assertEquals(x, axis.x(20), 0.5);
		assertFalse(axis.isWhole());
		axis.zoom(1e-6, 20);
		assertTrue(axis.isWhole());
	}

	@Test
	void nobodyGetsLostBesideTheScene() {
		Random random = new Random(5);
		Axis axis = axis(60);
		for (int i = 0; i < 5000; i++) {
			if (random.nextBoolean()) axis.zoom(Math.exp(random.nextGaussian()), random.nextDouble() * 60);
			else axis.scroll(random.nextGaussian() * 40);
			assertTrue(axis.to() > 0 && axis.from() < 60, axis.from() + " to " + axis.to());
			assertTrue(axis.to() - axis.from() >= 0.249);
		}
	}

	@Test
	void theSliderGoesFromAllToTheLeast() {
		Axis axis = axis(120);
		assertEquals(0, axis.closeness(), 1e-9);
		for (double set : new double[] {0.3, 0.9, 1, 0.5, 0}) {
			axis.closeness(set, 40);
			assertEquals(set, axis.closeness(), 1e-6);
		}
	}

	@Test
	void marksHaveRoomForTheirNumbers() {
		for (double seconds : new double[] {1, 24, 600, 7200}) {
			Axis axis = axis(seconds);
			assertTrue(axis.x(axis.step(90)) - axis.x(0) >= 89.5, seconds + " seconds");
		}
	}

	@Test
	void framesAreThoseOfTheVideo() {
		assertEquals(0.5 + 3 / 24.0, Axis.frame(0.63, 0.5, 24), 1e-12);
		assertEquals(0, Axis.frame(-1, 0, 60), 1e-12);
		assertTrue(Axis.frame(0, 0.51, 24) >= 0);
	}
}
