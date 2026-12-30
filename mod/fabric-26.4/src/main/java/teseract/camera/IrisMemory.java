package teseract.camera;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Pictures that are gone, for Iris on Vulkan. Iris tells the graphics card through three tables in turn which pictures the shader pack reads, one table for each frame, and it leaves out what a table says already. It
 * knows a picture by its handle. But a handle is only an address on a Mac, and the next picture can get the one of a picture that is gone. If the size changes twice within a few frames, as between two videos, a
 * table that was not used in between still has the old picture, Iris takes it for the new one, and every frame with this table is drawn from memory that belongs to nobody: black, or with the shadows of another frame.
 *
 * <p>So each table forgets the pictures that are gone before it is used again. Everything here belongs to the thread that draws.
 */
public final class IrisMemory {
	private IrisMemory() {}

	/** What one table has to forget. */
	public static final class Gone {
		private final LongSet handles = new LongOpenHashSet();

		/** Whether anything is to be forgotten. */
		public boolean isEmpty() {
			return handles.isEmpty();
		}

		public boolean has(long handle) {
			return handles.contains(handle);
		}

		public void clear() {
			handles.clear();
		}
	}

	/** Of all tables that are still in use. */
	private static final Set<Gone> all = Collections.newSetFromMap(new WeakHashMap<>());

	/** For a new table. */
	public static Gone table() {
		Gone gone = new Gone();
		all.add(gone);
		return gone;
	}

	/** This picture is gone. From now on the same handle can mean another one. */
	public static void gone(long handle) {
		if (handle != 0) for (Gone one : all) one.handles.add(handle);
	}
}
