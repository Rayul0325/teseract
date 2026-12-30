package teseract.replay;

import net.minecraft.world.level.levelgen.RandomSupport;
import org.jspecify.annotations.Nullable;

/**
 * Chance that falls the same way every time. The game throws dice for particles, for blinking and for the pitch of sounds. While a tick of a
 * recording runs, every new source of chance gets its seed from here, and the seed follows from the tick and the thing it is about. So the same moment
 * looks the same, wherever playing began. Only on the game's thread, and only inside of {@link #hold}.
 */
public final class Chance {
	private Chance() {}

	/** Who holds it. The game asks for seeds on other threads too, and those stay as they are. */
	private static volatile @Nullable Thread holder;
	private static long base, count;

	interface Held extends AutoCloseable {
		@Override
		void close();
	}

	static Held hold() {
		holder = Thread.currentThread();
		return () -> holder = null;
	}

	public static boolean isHeld() {
		return holder == Thread.currentThread();
	}

	/** From here on it is about this. */
	static void about(long what, long tick) {
		base = seed(what, tick);
		count = 0;
	}

	static long seed(long what, long tick) {
		return RandomSupport.mixStafford13(RandomSupport.mixStafford13(what) + tick * RandomSupport.GOLDEN_RATIO_64);
	}

	/** The next seed. */
	public static long next() {
		return RandomSupport.mixStafford13(base + ++count * RandomSupport.SILVER_RATIO_64);
	}
}
