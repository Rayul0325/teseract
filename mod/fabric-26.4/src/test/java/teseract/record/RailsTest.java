package teseract.record;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class RailsTest {
	private static double[] way(double... changed) {
		double[] way = {2, 0, 0, 10, 80, -10, 0.4, 0, 0, 90, 0, 1};
		way[(int) changed[0]] = changed[1];
		return way;
	}

	@Test
	void aStepThatNoMinecartGoesIsRefused() {
		assertEquals(80, Rails.step(way(3, 10), 0).position().y);
		for (int place = 3; place <= 5; place++) for (double bad : new double[] {1e300, -1e300, 5e7}) {
			double[] way = way(place, bad);
			assertThrows(IllegalArgumentException.class, () -> Rails.step(way, 0));
		}
		// Faster than anything, and turned too often.
		assertThrows(IllegalArgumentException.class, () -> Rails.step(way(6, -1e300), 0));
		assertThrows(IllegalArgumentException.class, () -> Rails.step(way(9, 1e30), 0));
	}
}
