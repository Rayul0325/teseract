package teseract.editor;

import static teseract.editor.Say.say;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.locale.Language;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.jspecify.annotations.Nullable;

/** What a scene can hide, by the names that people know. Several blocks can have one name, such as a torch on the ground and one on a wall: for people they are one thing, and so they are here. */
final class Things {
	private Things() {}

	enum Sort {
		BLOCK("block:"), ENTITY("entity:"), PARTICLE("particle:");

		final String start;

		Sort(String start) {
			this.start = start;
		}

		String id() {
			return name().toLowerCase(Locale.ROOT);
		}
	}

	/** One line. {@code entries} are the names in the core, {@code picture} the block to draw, {@code here} whether it is in the recording. */
	record Thing(String name, List<String> entries, @Nullable BlockState picture, boolean here) {}

	/** All of a sort, by name, those that are here first. */
	static List<Thing> all(Studio studio, Sort sort) {
		return switch (sort) {
			case BLOCK -> all(sort, BuiltInRegistries.BLOCK, blocksHere());
			case ENTITY -> all(sort, BuiltInRegistries.ENTITY_TYPE, studio.typesSeen());
			case PARTICLE -> all(sort, BuiltInRegistries.PARTICLE_TYPE, Set.of());
		};
	}

	private static List<Thing> all(Sort sort, Registry<?> from, Set<String> here) {
		Map<String, Thing> all = new LinkedHashMap<>();
		for (Identifier id : from.keySet()) {
			String one = id.toString();
			if (isNothing(sort, one)) continue;
			String entry = sort.start + one, name = name(entry);
			BlockState picture = sort == Sort.BLOCK ? BuiltInRegistries.BLOCK.getValue(id).defaultBlockState() : null;
			all.merge(name, new Thing(name, List.of(entry), picture, here.contains(one)), Things::both);
		}
		List<Thing> sorted = new ArrayList<>(all.values());
		java.text.Collator order = java.text.Collator.getInstance(Locale.forLanguageTag(Minecraft.getInstance().getLanguageManager().getSelected().replace('_', '-')));
		sorted.sort(java.util.Comparator.comparing((Thing one) -> !one.here).thenComparing(Thing::name, order));
		return sorted;
	}

	private static Thing both(Thing a, Thing b) {
		List<String> entries = new ArrayList<>(a.entries);
		entries.addAll(b.entries);
		return new Thing(a.name, entries, a.picture, a.here || b.here);
	}

	/** What nobody can see anyway, and players, who have a switch of their own. */
	private static boolean isNothing(Sort sort, String id) {
		return switch (sort) {
			case BLOCK -> Set.of("minecraft:air", "minecraft:cave_air", "minecraft:void_air", "minecraft:moving_piston").contains(id);
			case ENTITY -> Set.of("minecraft:player", "minecraft:marker", "minecraft:interaction").contains(id);
			case PARTICLE -> false;
		};
	}

	/** The blocks in all land that is there at this moment. Each piece of land has a list of its blocks, so this is quick, but it can name one that is just gone. */
	private static Set<String> blocksHere() {
		ClientLevel level = Minecraft.getInstance().level;
		if (level == null) return Set.of();
		Set<Block> found = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
		ChunkPos middle = ChunkPos.containing(Minecraft.getInstance().gameRenderer.mainCamera().blockPosition());
		int far = Minecraft.getInstance().options.getEffectiveRenderDistance();
		for (int x = middle.x() - far; x <= middle.x() + far; x++) for (int z = middle.z() - far; z <= middle.z() + far; z++) {
			LevelChunk chunk = level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false);
			if (chunk == null) continue;
			for (LevelChunkSection one : chunk.getSections()) if (!one.hasOnlyAir()) one.getStates().forEachInPalette(state -> {
				found.add(state.getBlock());
				if (!state.getFluidState().isEmpty()) found.add(state.getFluidState().createLegacyBlock().getBlock());
			});
		}
		found.remove(Blocks.AIR);
		Set<String> all = new java.util.HashSet<>();
		for (Block one : found) all.add(BuiltInRegistries.BLOCK.getKey(one).toString());
		return all;
	}

	/** The thing that has this block, with all others of its name. */
	static Thing of(BlockState state) {
		String name = state.getBlock().getName().getString();
		List<String> entries = new ArrayList<>();
		for (Block one : BuiltInRegistries.BLOCK) if (one.getName().getString().equals(name)) entries.add(Sort.BLOCK.start + BuiltInRegistries.BLOCK.getKey(one));
		return new Thing(name, entries, state.getBlock().defaultBlockState(), true);
	}

	/** How people call what this entry is about, but for a single creature: see {@link #name(Studio, String)}. */
	private static String name(String entry) {
		String id = entry.substring(entry.indexOf(':') + 1), path = id.substring(id.indexOf(':') + 1);
		if (entry.startsWith("block:")) return BuiltInRegistries.BLOCK.getOptional(Identifier.parse(id)).map(one -> one.getName().getString()).orElse(path);
		if (entry.startsWith("entity:")) return Say.creature(id);
		// The game has no names for particles, so the usual ones have some here.
		String ours = "teseract.editor.particle." + path;
		return Language.getInstance().has(ours) ? Language.getInstance().getOrDefault(ours) : path.replace('_', ' ');
	}

	static String name(Studio studio, String entry) {
		if (entry.startsWith("nametag:")) return say("hidden.nametag", studio.name(UUID.fromString(entry.substring(8))));
		return entry.indexOf(':') < 0 ? studio.name(UUID.fromString(entry)) : name(entry);
	}

	/** These entries as people see them: one line for each name. */
	static Map<String, List<String>> byName(Studio studio, Collection<String> entries) {
		Map<String, List<String>> all = new java.util.TreeMap<>();
		// Two sorts can share a name, such as the block and the thing that lies there.
		Map<String, String> starts = new HashMap<>();
		for (String one : entries) {
			String name = name(studio, one), start = one.substring(0, Math.max(0, one.indexOf(':')));
			if (!starts.getOrDefault(name, start).equals(start) || one.indexOf(':') < 0 && all.containsKey(name)) name += " (" + (start.isEmpty() ? Say.brief(UUID.fromString(one)) : say("sort." + start)) + ")";
			starts.put(name, start);
			all.computeIfAbsent(name, _ -> new ArrayList<>()).add(one);
		}
		return all;
	}
}
