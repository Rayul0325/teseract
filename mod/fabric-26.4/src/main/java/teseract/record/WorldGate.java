package teseract.record;

import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.jspecify.annotations.Nullable;

/**
 * Keeps whole worlds from filling the memory: with a far view, each takes 150 MB. There is never more than one between the game's thread and the
 * writers', however fast somebody pauses, goes on, stops and starts. The next one is copied when the last is written, or at once if the last is of no use.
 */
final class WorldGate<T> {
	/** One world on its way. */
	static final class Turn<T> {
		private final AtomicReference<@Nullable T> world;
		private final Object owner;
		private final long tick;
		private final BooleanSupplier nobodyWrites;
		private volatile boolean over;

		private Turn(T world, Object owner, long tick, BooleanSupplier nobodyWrites) {
			this.world = new AtomicReference<>(world);
			this.owner = owner;
			this.tick = tick;
			this.nobodyWrites = nobodyWrites;
		}

		/** On the writer's thread. Null if nobody needs it any more. {@link #done} has to follow. */
		@Nullable T take() {
			return world.getAndSet(null);
		}

		void done() {
			over = true;
		}
	}

	private @Nullable Turn<T> last;

	/**
	 * Whether this recording can copy a world of this tick now. A world of the same recording and tick has no ticks after it, so if nobody has begun
	 * to write it, it is dropped. So is one whose writer has ended without it.
	 */
	boolean isOpen(Object owner, long tick) {
		if (last == null) return true;
		if (last.over || last.nobodyWrites.getAsBoolean() || last.owner == owner && last.tick == tick && last.take() != null) last = null;
		return last == null;
	}

	/** {@code nobodyWrites} says that the thread which had to write it has ended. */
	Turn<T> put(T world, Object owner, long tick, BooleanSupplier nobodyWrites) {
		return last = new Turn<>(world, owner, tick, nobodyWrites);
	}
}
