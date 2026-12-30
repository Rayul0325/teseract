package teseract.replay;

import java.lang.reflect.AccessibleObject;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import org.jspecify.annotations.Nullable;
import org.slf4j.LoggerFactory;

/**
 * Sodium draws the land in its own way, and its own answer whether all of it is drawn is yes as soon as nothing waits to be built, also while the last pieces are being built, and before it has
 * looked what there is to build. So this looks at whether anything is still on its way, and wants that for some frames in a row. Sodium is not needed to build
 * Teseract, and another version of it may look different inside; then there is only the waiting for more frames and for some time.
 */
public final class SodiumLand {
	/** There is a frame between finding a piece of land, building it, and finding what lies behind it. */
	private static final int CALM = 8, CALM_UNKNOWN = 60;
	/** For so long, too, where nobody says whether land is being built: a fast game draws many frames of nothing in the time that one piece takes, and behind it another may wait. Not between pictures that are close to each other. */
	private static final long CALM_NANOS = 2_000_000_000L;
	/** The same for a picture that is close to the one before: what comes into view is one piece, not a whole land behind others. */
	private static final int CALM_CLOSE = 3;

	static final boolean IS_THERE = FabricLoader.getInstance().isModLoaded("sodium");

	/**
	 * Pieces of land that changed while Sodium was building them for the first time. It takes the change for a part of what it builds, but may have copied the land before, and then the change
	 * is never seen. That hardly happens to a player. A replay often leaps right after a world has appeared.
	 */
	private static final LongOpenHashSet missed = new LongOpenHashSet();

	private @Nullable Method renderer, count, section, isBuilt, pending, rebuild, outside, add, builder, busy;
	private @Nullable Field manager, looks, looking, built, found, renews, shown;
	private boolean known;
	private int calm, seen = -1;
	private long calmSince;
	/** It was calm for long enough once, and since then only little changes from picture to picture. */
	private boolean arrived;
	private int wanted = CALM;

	SodiumLand() {
		if (!IS_THERE) return;
		try {
			Class<?> of = Class.forName("net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer"), inside = Class.forName("net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager");
			renderer = open(of.getMethod("instanceNullable"));
			count = open(of.getMethod("getVisibleChunkCount"));
			manager = open(of.getDeclaredField("renderSectionManager"));
			outside = open(inside.getDeclaredMethod("isOutOfGraph", SectionPos.class));
			looks = open(inside.getDeclaredField("needsGraphUpdate"));
			looking = open(inside.getDeclaredField("pendingTask"));
			built = open(inside.getDeclaredField("buildResults"));
			found = open(inside.getDeclaredField("cullResults"));
			renews = open(inside.getDeclaredField("needsRenderListUpdate"));
			section = open(inside.getDeclaredMethod("getRenderSection", int.class, int.class, int.class));
			isBuilt = open(section.getReturnType().getMethod("isBuilt"));
			pending = open(section.getReturnType().getMethod("getPendingUpdate"));
			rebuild = open(inside.getMethod("scheduleRebuild", int.class, int.class, int.class, boolean.class));
			shown = open(inside.getDeclaredField("renderableSectionTree"));
			add = open(shown.getType().getMethod("add", section.getReturnType()));
			all = this;
			known = true;
			countsBuilders(inside);
		} catch (ReflectiveOperationException | RuntimeException e) {
			lost(e);
		}
	}

	/** Alone, because all else goes on without it. */
	private void countsBuilders(Class<?> inside) {
		try {
			builder = open(inside.getMethod("getBuilder"));
			busy = open(builder.getReturnType().getMethod("getBusyThreadCount"));
		} catch (ReflectiveOperationException | RuntimeException e) {
			busy = null;
			LoggerFactory.getLogger("teseract").warn("This Sodium does not say whether land is being built. Pictures wait some time longer: {}", e.toString());
		}
	}

	private static <T extends AccessibleObject> T open(T one) {
		one.setAccessible(true);
		return one;
	}

	private void lost(Exception why) {
		known = false;
		LoggerFactory.getLogger("teseract").warn("This Sodium looks different inside. Pictures wait some frames longer: {}", why.toString());
	}

	/** The one of the replay that is open. */
	private static @Nullable SodiumLand all;

	private static @Nullable Consumer<Boolean> atOnce;

	/**
	 * Sodium spreads the building of land over many frames, so that none of them takes long. For mods that need every frame whole it has a switch, and then builds all of it within the frame. For
	 * the length of a video. Does nothing without Sodium.
	 */
	@SuppressWarnings("unchecked")
	public static void atOnce(boolean on) {
		if (!IS_THERE) return;
		try {
			if (atOnce == null) atOnce = ((Function<String, Consumer<Boolean>>) Class.forName("net.caffeinemc.mods.sodium.client.util.FlawlessFrames").getMethod("getProvider").invoke(null)).apply("teseract");
			atOnce.accept(on);
		} catch (ReflectiveOperationException | RuntimeException e) {
			LoggerFactory.getLogger("teseract").warn("This Sodium cannot build all land at once: {}", e.toString());
		}
	}

	/** Sodium hears that this piece of land has changed. */
	public static void changed(Object manager, int x, int y, int z) {
		if (all != null && all.known) all.change(manager, x, y, z);
	}

	private void change(Object manager, int x, int y, int z) {
		try {
			Object one = section.invoke(manager, x, y, z);
			if (one == null) return;
			// Where there was only air, Sodium does not look when the camera is outside of the land, so nobody would see what is built there. It takes this out again if it is still air.
			if ((boolean) isBuilt.invoke(one)) add.invoke(shown.get(manager), one);
			// It was told to be built, and nothing has come of that yet.
			else if ((int) pending.invoke(one) == 0) missed.add(SectionPos.asLong(x, y, z));
		} catch (ReflectiveOperationException | RuntimeException e) {
			lost(e);
		}
	}

	/**
	 * The outermost land is there but never drawn, because it waits for what lies beside it. Seen from in there, Sodium takes it for solid, and most of the land behind it is missing.
	 */
	public static boolean isAtTheEnd(SectionPos at) {
		// Going through all land without being able to help with what Sodium misses there would leave holes that nobody notices.
		if (all == null || !all.known) return false;
		ClientLevel level = Minecraft.getInstance().level;
		if (level == null || level.isOutsideBuildHeight(at.minBlockY())) return false;
		for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) if (!level.getChunkSource().hasChunk(at.x() + x, at.z() + z)) return true;
		return false;
	}

	/** Before a frame: what was missed is built again, as soon as it was built. */
	void catchUp() {
		if (!known) return;
		try {
			Object all = renderer.invoke(null), inside = all == null ? null : manager.get(all);
			if (inside == null) return;
			if (isOutside(inside) && !isRenewed(inside)) {
				looks.setBoolean(inside, false);
				((Map<?, ?>) found.get(inside)).clear();
				renews.setBoolean(inside, true);
			}
			for (LongIterator each = missed.iterator(); each.hasNext(); ) {
				long at = each.nextLong();
				int x = SectionPos.x(at), y = SectionPos.y(at), z = SectionPos.z(at);
				Object one = section.invoke(inside, x, y, z);
				if (one != null && !(boolean) isBuilt.invoke(one)) continue;
				each.remove();
				if (one != null) rebuild.invoke(inside, x, y, z, false);
			}
		} catch (ReflectiveOperationException | RuntimeException e) {
			lost(e);
		}
	}

	void reset() {
		missed.clear();
		calm = 0;
		seen = -1;
		arrived = false;
		wanted = CALM;
	}

	/** Far from the picture before there is land that nobody has looked for yet. */
	void follows(boolean closely) {
		if (closely) return;
		calm = 0;
		arrived = false;
		wanted = CALM;
	}

	/** Once for each frame. {@code idle} is whether nobody builds land now. */
	boolean isCalm(boolean idle) {
		return isCalm(idle, System.nanoTime());
	}

	boolean isCalm(boolean idle, long now) {
		if (!idle || !rests()) {
			calm = 0;
			wanted = arrived ? CALM_CLOSE : CALM;
		} else if (calm++ == 0) calmSince = now;
		if (known && busy != null) {
			if (calm >= CALM) arrived = true;
			return calm >= wanted;
		}
		boolean enough = calm >= CALM_UNKNOWN && (arrived || now - calmSince >= CALM_NANOS);
		if (enough) arrived = true;
		return enough;
	}

	/**
	 * Whether the camera is where no land is drawn, as when it flies over the edge of what was recorded. Sodium then does not look for land from the camera on, but goes through all there is within the
	 * frame. But it does so only when the camera moves or something was built: that a block has changed, it only notes for a search that never comes. {@link #catchUp} does what that note asks for.
	 */
	private boolean isOutside(Object manager) throws ReflectiveOperationException {
		return (boolean) outside.invoke(manager, SectionPos.of(BlockPos.containing(Minecraft.getInstance().gameRenderer.mainCamera().position())));
	}

	/** What it shows outside is not older than the last change, and nothing that it has found from somewhere else. */
	private boolean isRenewed(Object manager) throws ReflectiveOperationException {
		return !looks.getBoolean(manager) && ((Map<?, ?>) found.get(manager)).isEmpty();
	}

	private boolean rests() {
		if (!known) return true;
		try {
			Object all = renderer.invoke(null), inside = all == null ? null : manager.get(all);
			if (inside == null) return false;
			int visible = (int) count.invoke(all);
			boolean same = visible == seen;
			seen = visible;
			return same && missed.isEmpty() && (isOutside(inside) ? isRenewed(inside) : !looks.getBoolean(inside)) && looking.get(inside) == null
					// The first pieces that a new game builds take longer than many frames without land. Who has built one hands it over before he counts as free, so this comes first.
					&& (busy == null || (int) busy.invoke(builder.invoke(inside)) == 0) && ((Collection<?>) built.get(inside)).isEmpty();
		} catch (ReflectiveOperationException | RuntimeException e) {
			lost(e);
			return true;
		}
	}
}
