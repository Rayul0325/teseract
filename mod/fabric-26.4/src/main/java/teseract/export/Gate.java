package teseract.export;

import java.util.UUID;

/** Stands before every video in the user's game. Whoever has something open there says when the game may be taken away for it. */
public interface Gate {
	/** Both come on the game's thread, maybe much later than the question. */
	interface Answer {
		/** It can begin. The screen that is there now comes back afterwards. */
		void yes();

		/** The user does not want it now. Say it before the core hears of it, so that nobody takes the end of the order for a cancellation, and run {@link #over} when the core has heard. */
		void later();

		/** The order is given back. */
		void over();
	}

	/** A video of this recording is to begin. Run the result if nobody waits for an answer any more. */
	Runnable ask(UUID job, UUID recording, Answer then);
}
