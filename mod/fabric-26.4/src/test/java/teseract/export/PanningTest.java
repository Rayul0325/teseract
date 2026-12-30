package teseract.export;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

import org.junit.jupiter.api.Test;

/** The numbers are what OpenAL Soft 1.25.2 gives for the format of the game, measured with a loopback device. */
final class PanningTest {
	private static void check(double azimuth, double height, double left, double right) {
		double a = Math.toRadians(azimuth), h = Math.toRadians(height);
		double[] ears = new double[2];
		Panning.ears(5 * Math.sin(a) * Math.cos(h), 5 * Math.sin(h), 5 * Math.cos(a) * Math.cos(h), ears);
		assertArrayEquals(new double[] {left, right}, new double[] {Math.abs(ears[0]), Math.abs(ears[1])}, 0.002, azimuth + " / " + height);
	}

	@Test
	void soundsComeFromWhereTheGameHasThem() {
		double[][] flat = {{0, 0.5958, 0.5958}, {15, 0.3971, 0.7799}, {30, 0.2141, 0.9214}, {45, 0.0747, 0.9988}, {60, 0, 1.0003}, {90, 0, 1.0003}, {105, 0.0077, 0.9585}, {135, 0.0788, 0.7861}, {165, 0.2783, 0.5371}, {180, 0.4044, 0.4044}, {225, 0.7861, 0.0788},
				{270, 1.0003, 0}, {330, 0.9214, 0.2141}};
		for (double[] one : flat) check(one[0], 0, one[1], one[2]);
		check(0, 90, 0.5001, 0.5001);
		check(45, 60, 0.2874, 0.7495);
		check(45, -30, 0.1317, 0.9320);
		check(180, 30, 0.4173, 0.4173);
		double[] ears = new double[2];
		Panning.ears(0, 0, 0, ears);
		assertArrayEquals(new double[] {0.5957, 0.5957}, ears, 0.0002);
	}
}
