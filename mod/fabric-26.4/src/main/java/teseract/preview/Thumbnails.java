package teseract.preview;

import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import teseract.core.Core;
import teseract.link.Actor;
import teseract.link.ToGame;

/** The last preview that an AI got of each scene, small, for the list of scenes in the editor. Only in the user's game, on its thread. */
public final class Thumbnails {
	private Thumbnails() {}

	/**
	 * {@code by} is there if it was made while this game was running, and {@code at}, when it was made, if the core knows it. {@code came} is when it came here, by {@link System#nanoTime}: nobody
	 * sets that clock back.
	 */
	public record Thumbnail(UUID scene, byte[] png, @Nullable Actor by, @Nullable Instant at, long came) {
		public boolean isLive() {
			return by != null;
		}
	}

	/** One has some 300 KB. Those of scenes that nobody looked at for the longest time go first; {@link #load} brings them back. */
	private static final int MOST = 100;
	private static final Map<UUID, Thumbnail> all = new LinkedHashMap<>(16, 0.75F, true) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<UUID, Thumbnail> eldest) {
			return size() > MOST;
		}
	};
	private static final List<Consumer<Thumbnail>> listeners = new CopyOnWriteArrayList<>();

	static void begin() {
		Core.client().onWithBody(ToGame.Thumbnail.class, (message, png) -> {
			Thumbnail one = new Thumbnail(message.sceneId(), png, message.by(), message.at(), System.nanoTime()), there = all.get(one.scene);
			// The core tells once more of one that we have seen coming.
			if (!one.isLive() && there != null && there.isLive() && Arrays.equals(there.png, png)) return;
			all.put(one.scene, one);
			listeners.forEach(listener -> listener.accept(one));
		});
	}

	/** Asks the core for those of a recording. The result is how many there are; they are here by then. New ones come by themselves. */
	public static CompletableFuture<Integer> load(UUID recording) {
		return Core.client().thumbnails(recording);
	}

	public static @Nullable Thumbnail of(UUID scene) {
		return all.get(scene);
	}

	/** Hears of each one that comes. */
	public static void listen(Consumer<Thumbnail> listener) {
		listeners.add(listener);
	}

	public static void unlisten(Consumer<Thumbnail> listener) {
		listeners.remove(listener);
	}
}
