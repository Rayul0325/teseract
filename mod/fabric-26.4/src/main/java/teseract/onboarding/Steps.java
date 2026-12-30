package teseract.onboarding;

import java.util.Locale;
import teseract.editor.model.Kind;
import teseract.editor.model.Scene;

/** Where somebody is on the way to the first video. It goes on by itself when a step is done, and it never goes back. */
final class Steps {
	enum Step {
		FLY, CAMERA, MORE, VIDEO;

		String id() {
			return name().toLowerCase(Locale.ROOT);
		}
	}

	/** So many keyframes make a movement worth watching. */
	static final int KEYS = 3;

	private Step now = Step.FLY;
	private boolean over;
	/** Whether it was asked for once more. Then what was there before does not count, or all of it would be over at once. */
	private final boolean again;
	/** Keyframes that were there before, or -1 as long as nobody has looked. */
	private int before = -1;
	private int keys;

	Steps(boolean again) {
		this.again = again;
	}

	/** How many keyframes of the camera the user has put down. Those of an AI teach nobody anything. */
	static int own(Scene scene) {
		int most = 0;
		for (Scene.Track one : scene.tracks()) if (one.kind() == Kind.CAMERA) most = Math.max(most, (int) one.keys().stream().filter(key -> !scene.byAi().contains(key.id())).count());
		return most;
	}

	/** Keyframes that count for the step {@link Step#MORE}. */
	int keys() {
		return Math.min(keys, KEYS);
	}

	Step now() {
		return now;
	}

	boolean isOver() {
		return over;
	}

	/** Somebody has seen enough of this one. */
	void next() {
		if (now == Step.VIDEO) over = true;
		else now = Step.values()[now.ordinal() + 1];
	}

	void skip() {
		over = true;
	}

	/** What there is now: whether the camera was flown, how many keyframes it has, and whether a video was asked for. */
	void look(boolean flown, int there, boolean video) {
		if (over) return;
		if (before < 0) before = again ? there : 0;
		keys = Math.max(0, there - before);
		// Whoever knows it already is not held up.
		if (video) over = true;
		if (now == Step.FLY && (flown || keys > 0)) now = Step.CAMERA;
		if (now == Step.CAMERA && keys > 0) now = Step.MORE;
		if (now == Step.MORE && keys >= KEYS) now = Step.VIDEO;
	}
}
