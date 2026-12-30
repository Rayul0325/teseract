package teseract.editor.model;

import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * Asks for something again whenever it may have changed, but never twice at the same time. If it changes while an answer is on its way, that answer may be too old, so one more
 * question follows.
 */
final class Refresh {
	private final Supplier<CompletableFuture<?>> ask;
	private boolean asking, again;

	/** The future ends when the answer was dealt with, whether it was good or not. */
	Refresh(Supplier<CompletableFuture<?>> ask) {
		this.ask = ask;
	}

	void now() {
		if (asking) {
			again = true;
			return;
		}
		asking = true;
		ask.get().whenComplete((_, _) -> {
			asking = false;
			if (again) {
				again = false;
				now();
			}
		});
	}
}
