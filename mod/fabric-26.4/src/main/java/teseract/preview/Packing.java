package teseract.preview;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Works on the pictures of one request, one after the other and not on the game's thread. A picture comes some frames after it was asked for, when the request may have
 * failed already. Whatever happens, every picture is closed.
 */
final class Packing {
	private final ExecutorService one = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("teseract-preview").factory());
	private volatile boolean over;

	/** On the game's thread, as {@link #stop}. */
	<T extends AutoCloseable> void add(T picture, Consumer<T> work) {
		if (over) close(picture);
		else one.execute(() -> {
			try {
				if (!over) work.accept(picture);
			} finally {
				close(picture);
			}
		});
	}

	boolean isOver() {
		return over;
	}

	/** What waits is not worked on any more. */
	void stop() {
		over = true;
		one.shutdown();
	}

	private static void close(AutoCloseable picture) {
		try {
			picture.close();
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}
}
