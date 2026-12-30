package teseract.record;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.List;
import java.util.TreeSet;
import net.fabricmc.fabric.api.event.registry.RegistryAttribute;
import net.fabricmc.fabric.api.event.registry.RegistryAttributeHolder;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;

/**
 * The names behind the numbers. Packets name blocks, creatures, items and much else by number, and which number something has depends on the mods that are there. So a start state says at its end which numbers the things of other mods had. Of
 * the game's own things there is only a checksum for each registry: they have the same numbers in every game of a version. Nothing reads this yet; a recording that does not say it could never be read with other mods.
 *
 * @param states how many states all blocks have together. The land is packed with as many bits as that takes
 * @param mods whom the other things belong to, as far as that is known
 * @param kinds the registries whose numbers packets use, as far as Fabric knows them
 */
public record Numbers(int states, List<Mod> mods, List<Kind> kinds) {
	private static final int FORMAT = 1;
	private static final String GAME = "minecraft", BLOCKS = "minecraft:block";

	/** {@code id} is also how the names of its things begin. */
	public record Mod(String id, String name, String version) {}

	/** A registry by its name. {@code own} is the checksum of the game's own things in it, {@code things} are all others. */
	public record Kind(String registry, long own, List<Thing> things) {}

	/** {@code state} is the number of a block's first state, else 0. The others follow it: the last property changes from each to the next. {@code full} are those of them that are a whole cube nobody sees through. */
	public record Thing(int number, String name, int state, List<Trait> traits, BitSet full) {
		public Thing(int number, String name) {
			this(number, name, 0, List.of(), new BitSet());
		}

		String mod() {
			return name.substring(0, name.indexOf(':'));
		}

		public int states() {
			int all = 1;
			for (Trait one : traits) all *= one.values.size();
			return all;
		}
	}

	/** A property of a block and what it can be. */
	public record Trait(String name, List<String> values) {}

	// ---- of this game

	/** How it is now, as bytes for a recording. Empty if there is nothing of other mods, or if it cannot be said, because Fabric is another one or a mod breaks it: a recording is as good without, as long as the mods stay. */
	public static byte[] nowOrNone() {
		try {
			Numbers now = now();
			return now.isPlain() ? new byte[0] : now.write();
		} catch (RuntimeException | LinkageError | StackOverflowError e) {
			Failures.tell("the names behind the numbers", e);
			return new byte[0];
		}
	}

	/** How it is now. On the game's thread, because joining a server can change it. */
	public static Numbers now() {
		TreeSet<String> names = new TreeSet<>();
		List<Kind> kinds = new ArrayList<>();
		for (Registry<?> registry : BuiltInRegistries.REGISTRY.stream().sorted(Comparator.comparing(one -> one.key().identifier().toString())).toList()) {
			if (!RegistryAttributeHolder.get(registry).hasAttribute(RegistryAttribute.SYNCED)) continue;
			List<Thing> things = new ArrayList<>();
			long all = of(registry, things);
			things.sort(Comparator.comparingInt(Thing::number));
			things.forEach(one -> names.add(one.mod()));
			kinds.add(new Kind(registry.key().identifier().toString(), all, things));
		}
		List<Mod> mods = new ArrayList<>();
		for (String name : names) FabricLoader.getInstance().getModContainer(name).map(one -> one.getMetadata()).ifPresent(one -> mods.add(new Mod(name, one.getName(), one.getVersion().getFriendlyString())));
		return new Numbers(Block.BLOCK_STATE_REGISTRY.size(), mods, kinds);
	}

	private static BitSet full(Block block) {
		var states = block.getStateDefinition().getPossibleStates();
		BitSet full = new BitSet();
		for (int i = 0; i < states.size(); i++) if (states.get(i).isSolidRender()) full.set(i);
		return full;
	}

	/** Gives the checksum of the game's own things, and all others. */
	private static <T> long of(Registry<T> registry, List<Thing> things) {
		boolean blocks = registry.key().equals(Registries.BLOCK);
		long sum = 0;
		for (T one : registry) {
			Identifier name = registry.getKey(one);
			int number = registry.getId(one);
			Block block = blocks ? (Block) one : null;
			if (!name.getNamespace().equals(GAME)) {
				things.add(block == null ? new Thing(number, name.toString()) : new Thing(number, name.toString(), state(block), traits(block), full(block)));
				continue;
			}
			long hash = name.hashCode() * 31L + number;
			// With the number of the first state and how many there are, every state of the game's blocks has its place.
			if (block != null) hash = (hash * 31 + state(block)) * 31 + block.getStateDefinition().getPossibleStates().size();
			// Whatever order they come in.
			sum += hash * 0x9E3779B97F4A7C15L ^ hash >>> 29;
		}
		return sum;
	}

	private static int state(Block block) {
		return Block.BLOCK_STATE_REGISTRY.getId(block.getStateDefinition().getPossibleStates().getFirst());
	}

	private static List<Trait> traits(Block block) {
		return block.getStateDefinition().getProperties().stream().map(Numbers::trait).toList();
	}

	private static <V extends Comparable<V>> Trait trait(net.minecraft.world.level.block.state.properties.Property<V> property) {
		return new Trait(property.getName(), property.getPossibleValues().stream().map(property::getName).toList());
	}

	/** Whether there is nothing of other mods. */
	public boolean isPlain() {
		return kinds.stream().allMatch(one -> one.things.isEmpty());
	}

	// ---- as bytes

	public byte[] write() {
		Out out = new Out(1 << 10).one(FORMAT).small(states).small(mods.size());
		for (Mod one : mods) out.text(one.id).text(one.name).text(one.version);
		out.small(kinds.size());
		for (Kind kind : kinds) {
			boolean blocks = kind.registry.equals(BLOCKS);
			out.text(kind.registry).whole(kind.own).small(kind.things.size());
			for (Thing one : kind.things) {
				out.small(one.number).text(one.name);
				if (!blocks) continue;
				out.small(one.state).small(one.traits.size());
				for (Trait trait : one.traits) {
					out.text(trait.name).small(trait.values.size());
					trait.values.forEach(out::text);
				}
				// Nearly always all of them or none.
				boolean all = one.full.cardinality() == one.states();
				out.one(one.full.isEmpty() ? 0 : all ? 1 : 2);
				if (!all && !one.full.isEmpty()) out.bytes(one.full.toByteArray());
			}
		}
		return out.take();
	}
}
