package teseract.camera;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

class VideoClockTest {
	private static VideoClock clock(double start, double fps, double end) {
		VideoClock clock = new VideoClock();
		clock.frames(start, fps);
		clock.end(end);
		return clock;
	}

	@Test
	void playsEvenlyAndStopsAtTheEnd() {
		VideoClock clock = clock(1, 60, 3);
		clock.pass(1);
		assertEquals(0, clock.time(), "it stands until it plays");
		clock.seek(1);
		clock.play();
		Random random = new Random(1);
		double real = 1;
		while (real < 2.5) {
			double seconds = random.nextDouble() * 0.03;
			real += seconds;
			clock.pass(seconds);
			assertEquals(real, clock.time(), 1e-9);
		}
		clock.pass(10);
		assertTrue(clock.isPlaying() && clock.time() < 2.8, "a long pause of the computer is no leap");
		clock.pass(0.25);
		clock.pass(0.25);
		assertEquals(3, clock.time());
		assertFalse(clock.isPlaying());
		clock.play();
		assertEquals(1, clock.time(), "again from the start");
	}

	@Test
	void restsOnFrames() {
		VideoClock clock = clock(0.5, 30, 100);
		clock.seek(2.01);
		clock.play();
		clock.pass(0.001);
		clock.pause();
		assertEquals(0.5 + 45 / 30.0, clock.time());
		assertEquals(45, clock.frame());
		clock.step(1);
		assertEquals(0.5 + 46 / 30.0, clock.time());
		clock.step(-3);
		assertEquals(0.5 + 43 / 30.0, clock.time());
		clock.seek(0.5 + 43.4 / 30);
		clock.step(1);
		assertEquals(0.5 + 44 / 30.0, clock.time(), "from between two frames to the next one");
		clock.seek(0.5 + 43.4 / 30);
		clock.step(-1);
		assertEquals(0.5 + 43 / 30.0, clock.time());
		clock.step(-1000);
		assertEquals(0, clock.time());
	}

	/** The same double as in the core: {@code start + i / fps}. One digit further and a cut may be seen a frame early or late. */
	@Test
	void stepsLeadToTheVeryMomentsOfAVideo() {
		for (double fps : new double[] {23.976, 24, 30, 59.94, 60, 144}) {
			VideoClock clock = clock(1.7, fps, Double.POSITIVE_INFINITY);
			clock.seek(1.7);
			for (int i = 1; i < 2000; i++) {
				clock.step(1);
				assertEquals(1.7 + i / fps, clock.time());
			}
		}
	}

	@Test
	void goesBackAsEvenlyAsOn() {
		VideoClock clock = clock(1, 60, 9);
		clock.seek(5);
		clock.run(-2);
		assertTrue(clock.isPlaying() && clock.isGoingBack());
		clock.pass(0.1);
		assertEquals(4.8, clock.time(), 1e-12);
		clock.pace(0.5);
		clock.pass(0.1);
		assertEquals(4.7, clock.time(), 1e-12, "a rate counts in times of the pace");
		clock.pause();
		assertEquals(1, clock.rate(), "whoever plays again plays on as usual");
		assertFalse(clock.isGoingBack());
		assertEquals(4.7, clock.time(), 1e-12);
		// It stops at the very beginning, also before the video begins.
		clock.pace(1);
		clock.run(-8);
		for (int i = 0; i < 3; i++) clock.pass(0.25);
		assertEquals(0, clock.time());
		assertFalse(clock.isPlaying());
		clock.run(-1);
		assertFalse(clock.isPlaying(), "there is nothing before the beginning");
		clock.seek(9);
		clock.run(-1);
		clock.pass(0.1);
		assertEquals(8.9, clock.time(), 1e-12, "from the end it goes back, and does not begin again");
		clock.run(4);
		clock.pass(0.25);
		assertEquals(9, clock.time());
		assertEquals(1, clock.rate());
		assertThrows(IllegalArgumentException.class, () -> clock.run(0));
	}

	@Test
	void nonsenseChangesNothing() {
		VideoClock clock = clock(0, 60, 10);
		clock.seek(4);
		clock.seek(Double.NaN);
		assertEquals(4, clock.time());
		clock.seek(-3);
		assertEquals(0, clock.time());
	}

	@Test
	void watchingFasterChangesNothingButTheWatching() {
		VideoClock clock = new VideoClock();
		clock.pace(4);
		clock.play();
		clock.pass(0.1);
		assertEquals(0.4, clock.time(), 1e-12);
		clock.pace(0.25);
		clock.pass(0.1);
		assertEquals(0.425, clock.time(), 1e-12);
		assertEquals(60, clock.fps());
		assertThrows(IllegalArgumentException.class, () -> clock.pace(0));
	}
}
