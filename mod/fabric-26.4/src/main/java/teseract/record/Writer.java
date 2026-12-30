package teseract.record;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import teseract.link.RecordingEvent;

/**
 * The thread that turns copies into bytes and puts them into the outbox of the link. What waits for it is limited: if it cannot keep up, the
 * recording ends there and says so, instead of slowing the game down or filling the memory.
 */
final class Writer {
	private static final Logger LOG = LoggerFactory.getLogger("teseract");
	/** What may wait. A busy second takes about 1 MB. */
	static final long MEMORY = 64L << 20;

	/** One thing to do, on the writer's thread. False if nothing more can be taken. */
	interface Work {
		boolean run(Cutter to) throws Exception;
	}

	private record Item(Work work, long size) {}

	private final LinkedBlockingQueue<Item> waiting = new LinkedBlockingQueue<>();
	private final AtomicLong bytes = new AtomicLong();
	private final Cutter cutter;
	private final long memory;
	private final Consumer<Throwable> broken;
	private final Thread thread;
	/** Nothing may follow. Only the game's thread asks and sets it. */
	private boolean closed;
	private volatile @Nullable Item end;
	/** For measuring: how long this thread worked. */
	private volatile long busyNanos;

	/** {@code broken} is called on the writer's thread if something could not be written. The recording has ended then. */
	Writer(Cutter.Sink sink, long memory, Consumer<Throwable> broken) {
		cutter = new Cutter(sink);
		this.memory = memory;
		this.broken = broken;
		thread = Thread.ofPlatform().daemon().name("teseract-record").priority(Thread.NORM_PRIORITY - 1).unstarted(this::run);
	}

	Writer start() {
		thread.start();
		return this;
	}

	/** Hands something over and returns at once. False if too much waits already: then nothing was taken and {@link #end} has to follow. */
	boolean add(long size, Work work) {
		if (closed) return true;
		if (bytes.get() + size > memory) return false;
		put(size, work);
		return true;
	}

	/** About how many bytes wait for this thread. */
	long waits() {
		return bytes.get();
	}

	/** The same for small things that must not get lost, and for whole worlds, which {@link WorldGate} counts. */
	void must(Work work) {
		if (!closed) put(0, work);
	}

	private void put(long size, Work work) {
		bytes.addAndGet(size);
		waiting.add(new Item(work, size));
	}

	/** The last step. The thread ends after it. */
	void end(RecordingEvent last, long now) {
		if (closed) return;
		Item item = new Item(to -> to.step(last, now), 0);
		closed = true;
		end = item;
		waiting.add(item);
	}

	/** Waits until all that waits now is done, and nothing longer. False if there was not enough time. */
	boolean settle(long millis) {
		if (closed) return finish(millis);
		java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
		must(_ -> {
			done.countDown();
			return true;
		});
		long until = System.nanoTime() + millis * 1_000_000;
		try {
			while (!done.await(10, TimeUnit.MILLISECONDS)) if (isOver() || System.nanoTime() > until) return false;
			return true;
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return false;
		}
	}

	/** Waits until everything is in the outbox. */
	boolean finish(long millis) {
		try {
			return thread.join(java.time.Duration.ofMillis(millis));
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return false;
		}
	}

	boolean isOver() {
		return thread.getState() == Thread.State.TERMINATED;
	}

	long busyNanos() {
		return busyNanos;
	}

	private void run() {
		while (true) {
			Item item;
			try {
				item = waiting.poll(1, TimeUnit.HOURS);
			} catch (InterruptedException e) {
				return;
			}
			if (item == null) continue;
			long since = System.nanoTime();
			try {
				// The outbox has ended the recording itself if it is full, and tells the player.
				if (!item.work.run(cutter)) return;
			} catch (Throwable e) {
				// Also errors: if this thread ended without a word, the recording would seem to go on.
				waiting.clear();
				try {
					broken.accept(e);
				} catch (Throwable worse) {
					LOG.error("Nobody could be told that the recording broke", worse);
				}
				return;
			} finally {
				bytes.addAndGet(-item.size);
				busyNanos += System.nanoTime() - since;
			}
			if (item == end) return;
		}
	}
}
