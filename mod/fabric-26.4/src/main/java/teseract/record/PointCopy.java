package teseract.record;

import com.mojang.logging.LogUtils;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntPredicate;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.chunk.LevelChunk;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * A restart point in the making while the game goes on: the state of the world before one tick, to jump to. Creatures and the screen are copied at once. The land takes much longer, so it follows
 * little by little in the ticks after that, and a chunk that is about to change before its turn is copied just before. Another thread turns it into bytes.
 *
 * <p>Only on the game's thread, and never more than one at a time. Nobody needs a restart point: whatever goes wrong, this one is dropped, and nothing else.
 */
public final class PointCopy {
	/** The other thread. It does one thing after the other. */
	public interface Behind {
		/** Whether it has so little to do that it can take more. */
		boolean hasRoom();

		/** Takes something of about this size. False if it cannot. */
		boolean add(long size, Runnable work);
	}

	/** On the other thread. */
	public interface Beginning {
		void write(WorldCopy world) throws Exception;
	}

	/** On the other thread. The body is whole. */
	public interface Ending {
		void take(byte[] body) throws Exception;
	}

	private static final Logger LOG = LogUtils.getLogger();
	private static @Nullable PointCopy now;

	private final long tick;
	private final ClientLevel level;
	private final WorldCopy world;
	private final List<Integer> moving = new ArrayList<>();
	private final List<List<Place>> places = new ArrayList<>();
	private final Behind behind;
	private final Ending ending;
	private final long numbers = ServerNumbers.changes();
	/** Also set by the other thread. */
	private volatile boolean dropped;

	/**
	 * Begins with the world as it is now, before {@code tick}. {@code beginning} has to call {@link WorldCopy#begin}. {@code nobody} says of the number of a creature that it does not count.
	 */
	public PointCopy(long tick, ClientLevel level, WorldCopy world, IntPredicate nobody, Behind behind, Beginning beginning, Ending ending) {
		if (!isPossible()) throw new IllegalStateException("another mod is in the way");
		if (now != null) now.drop();
		this.tick = tick;
		this.level = level;
		this.world = world;
		this.behind = behind;
		this.ending = ending;
		for (Entity one : level.entitiesForRendering()) if (one.isInterpolating() && !nobody.test(one.getId())) moving.add(one.getId());
		now = this;
		later(1 << 20, () -> beginning.write(world));
	}

	/** Whether the game tells of every change of its land. If another mod is in the way of that, a copy that takes its time would be of no moment at all. */
	public static boolean isPossible() {
		return PointMixins.areIn();
	}

	public long tick() {
		return tick;
	}

	private interface Work {
		void run() throws Exception;
	}

	private void later(long size, Work work) {
		boolean taken = behind.add(size, () -> {
			if (dropped) return;
			try {
				work.run();
			} catch (Throwable e) {
				// Also when the memory is full: letting go of this gives some back.
				failed(e);
			}
		});
		if (!taken) drop();
	}

	private void failed(Throwable why) {
		dropped = true;
		tell(why);
	}

	/** Says it once. Unlike other things that cannot be recorded, a full memory is no reason to end anything: what is let go of gives some back. */
	static void tell(Throwable why) {
		if (why instanceof VirtualMachineError && !(why instanceof StackOverflowError)) LOG.warn("There is no memory for a restart point: {}", why.getClass().getName());
		else Failures.tell("a restart point", why);
	}

	/** Whether nothing will come of it. */
	public boolean isDropped() {
		return dropped;
	}

	/** Called before the blocks of any chunk change, on whatever thread that happens. */
	public static void changing(LevelChunk chunk) {
		PointCopy one = now;
		// Those of a server in this program are of another world.
		if (one != null && chunk.getLevel() == one.level) one.world.before(chunk);
	}

	/**
	 * After every tick from {@link #tick} on. {@code shown} is the world that is there now. Works for about so many nanoseconds. True once nothing more of the world is needed, or it was dropped.
	 */
	public boolean ticked(@Nullable ClientLevel shown, long nanos) {
		if (dropped) {
			drop();
			return true;
		}
		try {
			if (shown != level) moving.clear();
			if (!moving.isEmpty() && places.size() < Settling.TICKS) {
				List<Place> all = new ArrayList<>();
				for (int id : moving) {
					Entity entity = level.getEntity(id);
					if (entity != null) all.add(WorldCopy.place(entity));
				}
				places.add(all);
			}
			if (!world.isCopied() && behind.hasRoom()) {
				List<ChunkCopy> some = world.copyLand(nanos);
				later(some.size() * 40_000L, () -> world.write(some));
			}
			if (dropped || !world.isCopied() || !moving.isEmpty() && places.size() < Settling.TICKS) return dropped;
			later(0, () -> {
				byte[] body = world.finish(places);
				// Then some of it can be about other blocks.
				if (dropped || numbers != ServerNumbers.changes()) dropped = true;
				else ending.take(body);
			});
		} catch (Throwable e) {
			failed(e);
		}
		if (now == this) now = null;
		return true;
	}

	/** Nobody wants it any more. */
	public void drop() {
		dropped = true;
		if (now == this) now = null;
	}
}
