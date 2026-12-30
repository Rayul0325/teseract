package teseract.test;

/** Lets the other threads that look for land and build it take their time, as on a busy computer. */
public final class Slow {
	private Slow() {}

	/** Milliseconds for each search, and at most so many for each piece of land. */
	public static volatile int search, build;
	/** Milliseconds for each piece of land, one after the other, however many threads build. So all of it takes long on every computer, and yet something is ready all the time. */
	public static volatile int inTurn;
	private static final Object TURN = new Object();
	/** Milliseconds for each piece of water, after it knows where the camera is. */
	public static volatile int sort;
	/** So many of the next pieces of land take {@link #FIRST} milliseconds each, as the first ones of a game that has just started. */
	public static final java.util.concurrent.atomic.AtomicInteger first = new java.util.concurrent.atomic.AtomicInteger();
	private static final int FIRST = 600;
	/** So many of them are not ready yet. */
	public static final java.util.concurrent.atomic.AtomicInteger waiting = new java.util.concurrent.atomic.AtomicInteger();
	/** Every search for land ends with an error. */
	public static volatile boolean fails;
	/** As if another mod had taken the place where pictures begin their search. */
	public static volatile boolean unhooked;
	/** Threads that had to be let go, because no frame came while they were held. */
	public static final java.util.concurrent.atomic.AtomicInteger stuck = new java.util.concurrent.atomic.AtomicInteger();
	/** One piece of land comes from the server in each tick, the nearest first, as if it had to be made. {@code -Dteseract.test.slow-land=true} for a whole run. */
	public static volatile boolean land = Boolean.getBoolean("teseract.test.slow-land");
	private static volatile long frames;

	public static void sorting() {
		sleep(sort);
	}

	/** After each frame. */
	public static void frameEnded() {
		frames++;
	}

	/**
	 * Holds all threads that search and build until some frames have passed. Builders do that when their buffer is full: only the render thread empties it. If that one waits for them, too, nothing goes on any more, so they are
	 * let go after some seconds.
	 */
	public static void hold() {
		long until = frames + 4;
		for (int i = 0; i < Runtime.getRuntime().availableProcessors() * 2; i++) {
			net.minecraft.util.Util.backgroundExecutor().execute(() -> {
				long since = System.nanoTime();
				while (frames < until) {
					if (System.nanoTime() - since > 10_000_000_000L) {
						stuck.incrementAndGet();
						return;
					}
					sleep(1);
				}
			});
		}
	}

	public static void searching() {
		if (teseract.worker.Worker.isActive()) {
			// Only where the replay itself searches: what is thrown on the other thread, nobody hears.
			if (net.minecraft.client.Minecraft.getInstance().isSameThread() && FrameWatch.takes(FrameWatch.SEARCH_EMPTY)) throw new OutOfMemoryError("a test wants it so");
			if (FrameWatch.finds(FrameWatch.SEARCH_FAILS)) throw new IllegalStateException("the search fails, says the test");
		}
		if (fails) throw new IllegalStateException("the search fails, says the test");
		sleep(search);
	}

	/** Not all the same, so that they are ready in another order than they were asked for. */
	public static void building() {
		if (first.get() > 0 && first.getAndDecrement() > 0) {
			waiting.incrementAndGet();
			sleep(FIRST);
			waiting.decrementAndGet();
		}
		if (inTurn > 0) {
			synchronized (TURN) {
				sleep(inTurn);
			}
		}
		if (build > 0) sleep(java.util.concurrent.ThreadLocalRandom.current().nextInt(build + 1));
	}

	private static void sleep(int millis) {
		if (millis <= 0) return;
		try {
			Thread.sleep(millis);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}
}
