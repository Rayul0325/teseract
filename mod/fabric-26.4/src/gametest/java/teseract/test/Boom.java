package teseract.test;

import org.jspecify.annotations.Nullable;

/** Mistakes that a test puts into a recording, as another mod or a full memory would make them. Each happens once. */
public final class Boom {
	private Boom() {}

	/** While the world is copied, on the game's thread. */
	public static volatile @Nullable Error world;
	/** While a tick is written, on the writer's thread. */
	public static volatile @Nullable Error tick;
	/** While one chunk is written, on the writer's thread. */
	public static volatile @Nullable Error chunk;
	/** While a packet of this class is written. */
	public static volatile @Nullable Error packet;
	public static volatile @Nullable Class<?> packetClass;

	/** As long as this is set, no copy of these creatures and of what is in these blocks can be made, only in the game of the player. */
	public static volatile net.minecraft.world.entity.@Nullable EntityType<?> creature;
	public static volatile net.minecraft.world.level.block.entity.@Nullable BlockEntityType<?> block;

	/** While this is set, a start state is not written: a slow computer with a very large world. */
	public static volatile boolean slow;

	/** Milliseconds more for each tick that is written: a slow computer. */
	public static volatile int ticks;

	/** While one of these is set, no tick is written, or no start state is even begun. */
	public static volatile boolean held, heldWorld;

	/** What happens on the game's thread right before and right after the recorder lets go of a world, because the player leaves it or goes to another server. */
	public static volatile @Nullable Runnable before, after;

	public static void away(@Nullable Runnable what) {
		if (what != null) what.run();
	}

	public static void at(@Nullable Error mistake) {
		if (mistake == null) return;
		if (mistake == world) world = null;
		if (mistake == tick) tick = null;
		if (mistake == chunk) chunk = null;
		if (mistake == packet) packet = null;
		throw mistake;
	}
}
