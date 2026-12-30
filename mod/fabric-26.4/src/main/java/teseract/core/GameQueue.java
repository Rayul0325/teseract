package teseract.core;

import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import teseract.TeseractClient;

/**
 * Work for the game's thread that must not get lost. The game has such a queue itself, but it throws away everything in it whenever a world is closed. Here, everything is done
 * in its order: as soon as the game gets to it, or with its next tick.
 */
final class GameQueue implements Executor {
	private final Queue<Runnable> waiting = new ConcurrentLinkedQueue<>();
	private final Executor game;
	/** Only on the game's thread. */
	private boolean works;

	GameQueue(Executor game) {
		this.game = game;
	}

	@Override
	public void execute(Runnable task) {
		waiting.add(task);
		game.execute(this::work);
	}

	/** Does all that waits. On the game's thread. */
	void work() {
		// One of them may close a world, and the game then works through its own queue in the middle of it. The next one still waits for its end.
		if (works) return;
		works = true;
		try {
			for (Runnable next; (next = waiting.poll()) != null;) {
				try {
					next.run();
				} catch (RuntimeException e) {
					TeseractClient.LOG.error("A message of the core could not be handled", e);
				}
			}
		} finally {
			works = false;
		}
	}
}
