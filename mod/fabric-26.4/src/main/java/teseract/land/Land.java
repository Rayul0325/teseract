package teseract.land;

import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.client.Minecraft;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BeaconBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.piston.PistonMovingBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.material.FogType;
import org.jspecify.annotations.Nullable;
import teseract.replay.Chance;
import teseract.replay.Replays;
import teseract.replay.Visible;

/** What a scene says about blocks, for the mixins of this package. The world keeps all of them: they are only left out of the copies from which the land is built. */
public final class Land {
	private Land() {}

	/** Whether all places in the game are ours, once somebody has asked. */
	private static @Nullable Boolean there;
	/** What the scene wants, as {@link #follow} heard it last. */
	private static Visible said = Visible.USUAL;
	/** The same for the threads that build land. */
	private static volatile Hidden now = Hidden.NOTHING;

	/** So many pieces of land were built since the game began. */
	private static final AtomicLong built = new AtomicLong();

	private static boolean isThere() {
		if (there == null) there = LandMixins.areIn();
		return there;
	}

	/** The names of all that this asks for and that this game cannot do. */
	public static List<String> without(Visible visible) {
		List<String> all = new ArrayList<>();
		for (String one : visible.entries()) {
			boolean kind = one.startsWith("block:");
			if (!kind && !one.equals("blocks") && !one.equals("beacon_beams")) continue;
			Identifier id = kind ? Identifier.tryParse(one.substring(6)) : null;
			if (!isThere() || kind && (id == null || !BuiltInRegistries.BLOCK.containsKey(id))) all.add(one);
		}
		return all;
	}

	// ---- the wish

	/**
	 * Before a frame: what the scene wants now. If that is something else than before, all land that looks different is built anew, and the answer is true. What is drawn stays until its new shape is there, so nobody sees a hole; pictures
	 * wait for it.
	 */
	public static boolean follow(Visible wanted, Iterable<LevelChunk> land) {
		if (wanted.equals(said)) return false;
		said = wanted;
		Hidden before = now, next = wanted.saysBlocks() && isThere() ? new Hidden(wanted) : Hidden.NOTHING;
		if (before.isNothing() && next.isNothing()) return false;
		now = next;
		LongOpenHashSet changed = new LongOpenHashSet();
		for (LevelChunk chunk : land) {
			LevelChunkSection[] sections = chunk.getSections();
			for (int i = 0; i < sections.length; i++) {
				if (sections[i].hasOnlyAir() || !sections[i].maybeHas(state -> !before.isAlike(next, state))) continue;
				// Faces, corners and light of the pieces around it follow, too.
				int y = chunk.getSectionYFromSectionIndex(i);
				for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) for (int dz = -1; dz <= 1; dz++) if (y + dy >= chunk.getMinSectionY() && y + dy <= chunk.getMaxSectionY()) changed.add(SectionPos.asLong(chunk.getPos().x() + dx, y + dy, chunk.getPos().z() + dz));
			}
		}
		var extractor = Minecraft.getInstance().levelExtractor;
		for (LongIterator each = changed.iterator(); each.hasNext(); ) {
			long at = each.nextLong();
			extractor.setSectionDirty(SectionPos.x(at), SectionPos.y(at), SectionPos.z(at));
		}
		return !changed.isEmpty();
	}

	/** On the game's thread. Outside of a replay nothing is hidden, whatever the last scene wanted. */
	private static Hidden now() {
		if (!Replays.isOn() && !said.equals(Visible.USUAL)) {
			said = Visible.USUAL;
			now = Hidden.NOTHING;
		}
		return now;
	}

	// ---- the land

	/** No light gets into this block. */
	static boolean isDark(BlockState state) {
		return state.getLightDampening() >= 15;
	}

	/** Takes what is hidden out of a copy of a piece of land that nobody else has yet. The answer is as for {@link Copied}. */
	public static @Nullable BitSet thin(PalettedContainer<BlockState> copy) {
		Hidden hidden = now();
		if (hidden.isNothing() || !copy.maybeHas(state -> hidden.instead(state) != state)) return null;
		BitSet emptied = new BitSet(4096);
		// Most blocks have the same kind beside them.
		BlockState last = null, lastInstead = null;
		for (int y = 0; y < 16; y++) {
			for (int z = 0; z < 16; z++) {
				for (int x = 0; x < 16; x++) {
					BlockState state = copy.get(x, y, z);
					if (state != last) {
						last = state;
						lastInstead = hidden.instead(state);
					}
					if (lastInstead == state) continue;
					copy.setUnchecked(x, y, z, lastInstead);
					if (isDark(state)) emptied.set(Glow.place(x, y, z));
				}
			}
		}
		return emptied.isEmpty() ? null : emptied;
	}

	/** A piece of land is built. Any thread. */
	public static void hasBuilt() {
		built.incrementAndGet();
	}

	/** Grows as long as land is being built. */
	public static long built() {
		return built.get();
	}

	/** Any thread. Hidden water leaves the fence that stands in it. */
	public static FluidState fluid(FluidState state) {
		return !state.isEmpty() && now.hides(state) ? Fluids.EMPTY.defaultFluidState() : state;
	}

	/** The light of a place can reach land that is not beside it. */
	public static boolean glows() {
		return now().hasSolid();
	}

	// ---- what is not part of the land

	public static boolean hides(BlockState state) {
		return now().hides(state);
	}

	/** What draws itself, such as chests, signs and what a piston moves. A beam goes with its beacon. */
	public static boolean hides(BlockEntity one) {
		Hidden hidden = now();
		if (one instanceof BeaconBlockEntity && !said.beaconBeams() && isThere()) return true;
		return hidden.hides(one.getBlockState()) || one instanceof PistonMovingBlockEntity moving && hidden.hides(moving.getMovedState());
	}

	/** What the camera is in. Through hidden water one sees as through air, but it sounds as before. */
	public static FogType around(FogType real) {
		// A camera that has not looked at anything yet is in nothing at all.
		if (now().isNothing() || real == FogType.NONE || Chance.isHeld()) return real;
		return switch (real) {
			case WATER -> hides(Blocks.WATER.defaultBlockState());
			case LAVA -> hides(Blocks.LAVA.defaultBlockState());
			case POWDER_SNOW -> hides(Blocks.POWDER_SNOW.defaultBlockState());
			default -> false;
		} ? FogType.NONE : real;
	}
}
