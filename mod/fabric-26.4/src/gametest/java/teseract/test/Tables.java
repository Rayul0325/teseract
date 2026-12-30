package teseract.test;

import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Watches the tables in which Iris tells the graphics card what a shader pack reads. Iris leaves out what a table has already, and knows a picture only by its handle. So a table that is used again must not have
 * anything in it that is gone: a new picture can have the same handle, and whether it does is chance. Only on the thread that draws.
 */
public final class Tables {
	private Tables() {}

	private record Known(long handle, long number) {}

	/** The handles of all pictures there are, and which picture that is. */
	private static final Map<Long, Long> numbers = new HashMap<>();
	private static final Map<Object, Map<Long, Known>> tables = new WeakHashMap<>();
	private static long count;
	/** Places in tables that got another picture, those that still had one that was gone, and those where Iris took that one for the new one. */
	static int changed, gone, wrong;

	public static void made(long handle) {
		numbers.put(handle, ++count);
	}

	public static void isGone(long handle) {
		numbers.remove(handle);
	}

	/** Iris wants this picture in this place of a table, and believes that {@code has} is there, or 0. {@code leaves}: it takes both for the same. */
	public static void wants(Object table, long place, long handle, long has, boolean leaves) {
		Known now = new Known(handle, numbers.getOrDefault(handle, 0L)), before = tables.computeIfAbsent(table, _ -> new HashMap<>()).put(place, now);
		if (before == null || before.number == now.number) return;
		changed++;
		if (has == before.handle && numbers.getOrDefault(has, 0L) != before.number) gone++;
		if (leaves) wrong++;
	}
}
