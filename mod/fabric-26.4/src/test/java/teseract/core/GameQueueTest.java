package teseract.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The game forgets its own queue when a world closes. Ours must not. */
class GameQueueTest {
	private final List<Runnable> game = new ArrayList<>();
	private final List<String> done = new ArrayList<>();
	private final GameQueue queue = new GameQueue(game::add);

	@Test
	void nothingIsLostWhenTheGameForgets() {
		queue.execute(() -> done.add("one"));
		queue.execute(() -> done.add("two"));
		game.clear();
		queue.work();
		queue.execute(() -> done.add("three"));
		game.removeFirst().run();
		assertEquals(List.of("one", "two", "three"), done);
	}

	@Test
	void theNextOneWaitsForTheEndOfThisOne() {
		queue.execute(() -> {
			done.add("closes a world");
			// The game works through its queue meanwhile.
			List.copyOf(game).forEach(Runnable::run);
			done.add("closed");
		});
		queue.execute(() -> {
			throw new IllegalStateException("a test");
		});
		queue.execute(() -> done.add("next"));
		queue.work();
		assertEquals(List.of("closes a world", "closed", "next"), done);
	}
}
