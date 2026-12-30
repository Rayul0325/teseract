package teseract.record;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import teseract.replay.Replays;
import teseract.replay.Unsaid;

/**
 * Another mod may have a creature or a block that cannot be written down. Then a recording goes on without that one thing. Such a mistake is
 * often an {@code Error}: a method that is not there, or code that calls itself for ever.
 */
final class Failures {
	private Failures() {}

	private static final Logger LOG = LoggerFactory.getLogger("teseract");
	private static final Set<String> told = ConcurrentHashMap.newKeySet();
	private static final ThreadLocal<long[]> count = ThreadLocal.withInitial(() -> new long[1]);

	/** How many things were left out until now on this thread. Whoever asks before and after some work knows what that work left out, and nothing of what fails elsewhere. */
	static long count() {
		return count.get()[0];
	}

	/** Says it once for each kind of mistake. If it is a world of a recording that is copied, for a restart point, what the game says of it may be private. A full memory is not about one thing, so it is thrown on. */
	static void tell(Object what, Throwable why) {
		if (why instanceof VirtualMachineError all && !(why instanceof StackOverflowError)) throw all;
		count.get()[0]++;
		String name;
		try {
			name = what.toString();
		} catch (RuntimeException | StackOverflowError | LinkageError e) {
			name = what.getClass().getName();
		}
		if (told.size() < 100 && told.add(name + why)) LOG.warn("Left out of the recording: {}", name, Replays.isOn() ? Unsaid.of(why) : why);
	}

	/** The bytes, or null if they cannot be made. */
	static byte @Nullable [] orNull(TickCopy.Later later) {
		try {
			return later.bytes();
		} catch (Throwable e) {
			tell("a packet", e);
			return null;
		}
	}
}
