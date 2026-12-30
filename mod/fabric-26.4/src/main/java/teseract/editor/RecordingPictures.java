package teseract.editor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import org.jspecify.annotations.Nullable;
import teseract.core.DataFolder;
import teseract.editor.ui.Picture;
import teseract.record.Recording;
import teseract.replay.Replays;
import teseract.worker.Worker;

/**
 * One picture of every recording, for the list of them. While somebody records it is taken a few times, and the one with the most to see stays; an older recording gets it when it is opened for the
 * first time. It lies in the folder of Teseract and nowhere else, and the core removes it together with the recording.
 */
final class RecordingPictures {
	private RecordingPictures() {}

	/** Large enough for the one beside the list, also on a screen with double as many pixels. */
	private static final int WIDTH = 640;
	/** Seconds after the beginning at which one is taken. */
	private static final int[] AT = {2, 8, 20, 45, 90, 180, 360};

	private static @Nullable UUID about;
	private static long begun;
	private static int taken;
	private static boolean ready;
	/** For the one that only makes everything ready, and is never kept. */
	private static final UUID NONE = new UUID(0, 0);
	/** How long each of them held up the game, for tests: first the drawing, then the asking for its bytes. */
	static final java.util.List<Long> spent = new java.util.ArrayList<>();
	/** How much there was to see on the best one so far. Set where the files are written. */
	private static final Map<UUID, Double> best = new java.util.concurrent.ConcurrentHashMap<>();

	static Path file(UUID recording) {
		return DataFolder.find().resolve("pictures").resolve("recordings").resolve(recording + ".png");
	}

	/** Comes in every frame, before the menus. */
	static void warm(Minecraft game) {
		if (!ready && game.gui.overlay() == null && !Worker.isActive()) {
			// The first one of all takes long, because the graphics card has to get to know how. That happens before the first world, where nobody plays yet.
			ready = true;
			keep(NONE, Picture.small(game.gameRenderer.mainRenderTarget(), WIDTH), false);
		}
	}

	/** The world was drawn and nothing lies over it yet, not even the hand. Comes in every frame, and nearly always there is nothing to do. */
	static void drawn(Minecraft game) {
		UUID now = Recording.id();
		if (now == null) {
			about = null;
			return;
		}
		if (!now.equals(about)) {
			about = now;
			begun = System.nanoTime();
			taken = 0;
		}
		if (broken || taken >= AT.length || System.nanoTime() - begun < AT[taken] * 1_000_000_000L || game.level == null || Replays.isOn() || game.gui.screen() != null || game.gui.overlay() != null) return;
		// After a long time in a menu several are due. One is enough: they would come right after each other.
		while (taken < AT.length && System.nanoTime() - begun >= AT[taken] * 1_000_000_000L) taken++;
		long before = System.nanoTime();
		Picture small = Picture.small(game.gameRenderer.mainRenderTarget(), WIDTH);
		spent.add(System.nanoTime() - before);
		before = System.nanoTime();
		keep(now, small, false);
		spent.add(System.nanoTime() - before);
	}

	/** The one that is open, and whether it has a picture. */
	private static @Nullable UUID open;
	private static boolean settled;
	private static Tries tries = new Tries();
	/** Nothing can be written there. Then nobody tries again in this game. */
	private static boolean broken;

	/** One that was opened, and has none yet, or a damaged one. {@code moment} is what is seen now. */
	static void opened(UUID recording, Picture whole, double moment) {
		if (!recording.equals(open)) {
			open = recording;
			settled = false;
			tries = new Tries();
		}
		if (settled || broken || !tries.isWorth(moment, System.nanoTime())) return;
		keep(recording, whole.small(WIDTH), true);
	}

	/** It was closed. The next time it is looked at again. */
	static void closed() {
		open = null;
	}

	/** {@code first}: only if there is none yet. */
	private static void keep(UUID recording, @Nullable Picture picture, boolean first) {
		if (picture == null) return;
		Path file = file(recording);
		boolean[] there = new boolean[1];
		picture.save(file, rich -> {
			there[0] = first && Picture.isWhole(file);
			if (there[0] || recording.equals(NONE) || rich <= Picture.PLAIN || rich <= best.getOrDefault(recording, 0.0) && !first) return false;
			best.put(recording, rich);
			return true;
		}, came -> Minecraft.getInstance().execute(() -> {
			if (came == Picture.Saved.KEPT) changes++;
			if (came == Picture.Saved.FAILED) broken = true;
			if ((came == Picture.Saved.KEPT || there[0]) && recording.equals(open)) settled = true;
		}));
		picture.close();
	}

	private static int changes;

	/** Those that a screen shows. */
	static final class Shown implements AutoCloseable {
		private final Map<UUID, Picture> pictures = new HashMap<>();
		private final Set<UUID> asked = new HashSet<>();
		private int seen = changes, round;

		/** Null as long as there is none. {@code width} is how wide it has to be at least, in pixels. */
		@Nullable Picture of(UUID recording, int width) {
			if (seen != changes) {
				seen = changes;
				asked.clear();
			}
			if (asked.add(recording)) {
				int now = round;
				Picture.read(file(recording), width, read -> {
					if (read == null) return;
					Picture before = now == round ? pictures.put(recording, read) : read;
					if (before != null) before.close();
				});
			}
			return pictures.get(recording);
		}

		@Override
		public void close() {
			round++;
			pictures.values().forEach(Picture::close);
			pictures.clear();
			asked.clear();
		}
	}
}
