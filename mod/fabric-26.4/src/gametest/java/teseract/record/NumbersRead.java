package teseract.record;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.TreeSet;
import net.fabricmc.fabric.api.event.registry.RegistryAttribute;
import net.fabricmc.fabric.api.event.registry.RegistryAttributeHolder;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

/**
 * Reads what a start state says about numbers as {@code docs/file-format.md} describes it, and the same out of the game's own lists, without a line of {@link Numbers}. Both become text, one line for each thing and for each state of a block. A mistake in what
 * is written would be in every recording for good.
 */
public final class NumbersRead {
	private NumbersRead() {}

	/** What a start state or a restart point says. Empty if it says nothing. */
	public static List<String> of(byte[] start) {
		byte[] bytes = StartState.read(start).numbers();
		List<String> all = new ArrayList<>();
		if (bytes.length == 0) return all;
		In in = new In(bytes);
		int format = in.one();
		if (format != 1) throw new AssertionError("format " + format);
		all.add("states " + in.small());
		for (int left = in.small(); left > 0; left--) all.add("mod " + in.text() + " | " + in.text() + " | " + in.text());
		for (int left = in.small(); left > 0; left--) {
			String registry = in.text();
			all.add("registry " + registry + " " + in.whole());
			int last = -1;
			for (int more = in.small(); more > 0; more--) {
				int number = in.small();
				String name = in.text();
				if (number <= last) throw new AssertionError(name + " has number " + number + " after " + last);
				last = number;
				all.add(registry + " " + number + " " + name);
				if (registry.equals("minecraft:block")) block(in, name, all);
			}
		}
		if (in.hasMore()) throw new AssertionError("there is more behind the end");
		return all;
	}

	private static void block(In in, String name, List<String> all) {
		int first = in.small(), count = 1;
		List<String> names = new ArrayList<>();
		List<List<String>> values = new ArrayList<>();
		for (int left = in.small(); left > 0; left--) {
			names.add(in.text());
			List<String> of = new ArrayList<>();
			for (int more = in.small(); more > 0; more--) of.add(in.text());
			values.add(of);
			count *= of.size();
		}
		int kind = in.one();
		byte[] bits = kind == 2 ? in.bytes() : new byte[0];
		for (int i = 0; i < count; i++) {
			TreeMap<String, String> properties = new TreeMap<>();
			// The value of the last property changes first.
			for (int at = names.size() - 1, rest = i; at >= 0; rest /= values.get(at).size(), at--) properties.put(names.get(at), values.get(at).get(rest % values.get(at).size()));
			boolean full = kind == 1 || i / 8 < bits.length && (bits[i / 8] >> i % 8 & 1) != 0;
			all.add("state " + (first + i) + " " + name + " " + properties + (full ? " full" : ""));
		}
	}

	/** How it is in this game at this moment. */
	public static List<String> game() {
		List<String> things = new ArrayList<>();
		TreeSet<String> mods = new TreeSet<>();
		TreeMap<String, Registry<?>> registries = new TreeMap<>();
		for (Registry<?> one : BuiltInRegistries.REGISTRY) if (RegistryAttributeHolder.get(one).hasAttribute(RegistryAttribute.SYNCED)) registries.put(one.key().identifier().toString(), one);
		registries.forEach((name, one) -> registry(name, one, things, mods));
		List<String> all = new ArrayList<>(List.of("states " + Block.BLOCK_STATE_REGISTRY.size()));
		for (String mod : mods) FabricLoader.getInstance().getModContainer(mod).ifPresent(one -> all.add("mod " + mod + " | " + one.getMetadata().getName() + " | " + one.getMetadata().getVersion().getFriendlyString()));
		all.addAll(things);
		return all;
	}

	private static <T> void registry(String registry, Registry<T> of, List<String> all, TreeSet<String> mods) {
		long sum = 0;
		TreeMap<Integer, Identifier> others = new TreeMap<>();
		for (Identifier name : of.keySet()) {
			T one = of.getValue(name);
			int number = of.getId(one);
			if (!name.getNamespace().equals("minecraft")) {
				others.put(number, name);
				mods.add(name.getNamespace());
				continue;
			}
			long hash = ("minecraft".hashCode() * 31 + name.getPath().hashCode()) * 31L + number;
			if (one instanceof Block block) hash = (hash * 31 + first(block)) * 31 + block.getStateDefinition().getPossibleStates().size();
			sum += (hash * 0x9E3779B97F4A7C15L) ^ (hash >>> 29);
		}
		all.add("registry " + registry + " " + sum);
		others.forEach((number, name) -> {
			all.add(registry + " " + number + " " + name);
			if (of.getValue(name) instanceof Block block) for (int i = 0, first = first(block); i < block.getStateDefinition().getPossibleStates().size(); i++) all.add(state(first + i, name));
		});
	}

	/** The smallest number that any state of the block has. */
	private static int first(Block block) {
		int first = Integer.MAX_VALUE;
		for (BlockState one : block.getStateDefinition().getPossibleStates()) first = Math.min(first, Block.BLOCK_STATE_REGISTRY.getId(one));
		return first;
	}

	private static String state(int number, Identifier block) {
		BlockState state = Block.BLOCK_STATE_REGISTRY.byId(number);
		if (state == null) return "state " + number + " is nothing";
		TreeMap<String, String> properties = new TreeMap<>();
		for (Property<?> one : state.getProperties()) properties.put(one.getName(), value(state, one));
		return "state " + number + " " + BuiltInRegistries.BLOCK.getKey(state.getBlock()) + " " + properties + (state.isSolidRender() ? " full" : "");
	}

	private static <V extends Comparable<V>> String value(BlockState state, Property<V> property) {
		return property.getName(state.getValue(property));
	}

	/** Null if both are the same. */
	public static @org.jspecify.annotations.Nullable String difference(List<String> said, List<String> game) {
		for (int i = 0; i < Math.max(said.size(), game.size()); i++) {
			String one = i < said.size() ? said.get(i) : "nothing", other = i < game.size() ? game.get(i) : "nothing";
			if (!one.equals(other)) return "line " + i + " says \"" + one + "\", and in the game it is \"" + other + "\"";
		}
		return null;
	}
}
