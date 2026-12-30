package teseract.export;

/**
 * How loud a sound is in the left and in the right ear, by the direction it comes from. This is what the game's own sound does with two speakers. It was measured there, on 24 directions around the
 * head and some above and below; {@code SoundLikeTheGameTest} holds the two against each other.
 */
final class Panning {
	private Panning() {}

	/** What comes from the front is a little louder than what comes from behind. */
	private static final double FRONT = 0.0957;
	/** In front of the head, directions are spread: from 60 degrees on a sound is all on one side. */
	private static final double SPREAD = 1.5;

	/** {@code right}, {@code up} and {@code ahead} say where the sound is, seen from the head, at any distance. The result goes into {@code ears}. */
	static void ears(double right, double up, double ahead, double[] ears) {
		double flat = Math.hypot(right, ahead), far = Math.hypot(flat, up);
		// Right inside of the head it is as if it came from the front.
		double side = 0, front = far < 1e-6 ? 1 : 0;
		if (flat > 1e-9 && far >= 1e-6) {
			if (ahead > 0) {
				double angle = Math.clamp(Math.atan2(right, ahead) * SPREAD, -Math.PI / 2, Math.PI / 2);
				side = Math.sin(angle);
				front = Math.cos(angle);
			} else {
				side = right / flat;
				front = ahead / flat;
			}
			side *= flat / far;
			front *= flat / far;
		}
		ears[0] = 0.5 - side / 2 + FRONT * front;
		ears[1] = 0.5 + side / 2 + FRONT * front;
	}
}
