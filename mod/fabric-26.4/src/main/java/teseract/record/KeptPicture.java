package teseract.record;

import org.jspecify.annotations.Nullable;
import teseract.core.Corner;

/** A screenshot that the player takes shows the game without the texts in the corner. For that it waits for the next frame. */
public final class KeptPicture {
	private KeptPicture() {}

	private static @Nullable Runnable waiting;

	public static void take(Runnable grab) {
		if (Corner.texts().isEmpty() || waiting != null) {
			grab.run();
			return;
		}
		Corner.Hidden hidden = Corner.hide();
		waiting = () -> {
			try {
				grab.run();
			} finally {
				hidden.close();
			}
		};
	}

	/** After every frame. */
	public static void drawn() {
		if (waiting == null) return;
		Runnable now = waiting;
		waiting = null;
		now.run();
	}
}
