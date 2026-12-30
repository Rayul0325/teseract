package teseract.replay;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** Flying by hand goes by real time, whatever the frames are. */
class FlightTest {
	@Test
	void goesWhereItLooksAtItsSpeed() {
		Flight flight = new Flight();
		flight.put(0, 64, 0, 0, 60);
		// South, and not into the ground.
		for (int i = 0; i < 100; i++) flight.fly(1, 0, 0, 0.01);
		assertEquals(0, flight.x(), 1e-9);
		assertEquals(64, flight.y(), 1e-9);
		assertEquals(flight.speed(), flight.z(), 1e-9);
		flight.put(0, 64, 0, 90, 0);
		flight.fly(1, 0, 0, 1);
		assertEquals(-flight.speed(), flight.x(), 1e-6);
		// Left of south is east.
		flight.put(0, 64, 0, 0, 0);
		flight.fly(0, 1, 0, 1);
		assertEquals(flight.speed(), flight.x(), 1e-6);
		// Three ways at once are not faster.
		flight.put(0, 0, 0, 30, 0);
		flight.fly(1, 1, 1, 1);
		assertEquals(flight.speed(), Math.sqrt(flight.x() * flight.x() + flight.y() * flight.y() + flight.z() * flight.z()), 1e-6);
	}

	@Test
	void staysInsideItsLimits() {
		Flight flight = new Flight();
		flight.turn(370, 500);
		assertEquals(10, flight.yaw(), 1e-4);
		assertEquals(90, flight.pitch());
		flight.faster(1000);
		assertEquals(200, flight.speed());
		flight.faster(-1000);
		assertEquals(0.5, flight.speed());
	}
}
