package teseract.camera;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class SceneLightTest {
	@Test
	void theSceneSaysHowLateItIsAndTheRecordingWhichDay() {
		assertEquals(3 * 24_000 + 18_000, SceneLight.ticks(3 * 24_000 + 1_000, 18_000.7));
		assertEquals(3 * 24_000 + 1_000, SceneLight.ticks(3 * 24_000 + 1_000, 1_000));
		assertEquals(500, SceneLight.ticks(23_000, 500));
	}

	/** Between the last tick of a day and the first one of the next, the world has already done the later one. */
	@Test
	void midnightBelongsToTheDayBefore() {
		assertEquals(4 * 24_000 - 1, SceneLight.ticks(4 * 24_000, 23_999.5));
		assertEquals(4 * 24_000, SceneLight.ticks(4 * 24_000, 0));
	}

	@Test
	void anglesKeepTheirDigits() {
		assertEquals(-10F, Shots.angle(350));
		assertEquals(0.1F, Shots.angle(360_000.1), 1e-6F);
		assertEquals(90F, Shots.angle(90));
	}
}
