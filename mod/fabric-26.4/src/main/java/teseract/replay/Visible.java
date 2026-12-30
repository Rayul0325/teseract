package teseract.replay;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * What a scene hides and shows by name, as the core keeps it in {@code visible}. Where two entries speak of the same thing the narrower one wins: a single one over its kind, its kind over all. It never
 * changes, so every thread may ask. It knows nothing of the game: kinds are names such as {@code minecraft:zombie}, and whoever asks often keeps the answer for each kind.
 */
public final class Visible {
	/** Everything is as usual. */
	public static final Visible USUAL = new Visible(Map.of());

	private final Map<String, Boolean> all;
	private final Map<UUID, Boolean> single = new HashMap<>(), names = new HashMap<>();
	/** Without the names of the kinds there is nothing to look up. */
	private final boolean blocks, creatures, particles;

	private Visible(Map<String, Boolean> all) {
		this.all = Map.copyOf(all);
		boolean blocks = false, creatures = false, particles = false;
		for (Map.Entry<String, Boolean> one : this.all.entrySet()) {
			String name = one.getKey();
			if (name.startsWith("nametag:")) names.put(UUID.fromString(name.substring(8)), one.getValue());
			else if (name.equals("blocks") || name.startsWith("block:")) blocks = true;
			else if (name.equals("particles") || name.startsWith("particle:")) particles = true;
			else if (name.equals("entities") || name.equals("players") || name.startsWith("entity:")) creatures = true;
			else if (!name.equals("beacon_beams") && name.length() == 36) {
				single.put(UUID.fromString(name), one.getValue());
				creatures = true;
			}
		}
		this.blocks = blocks;
		this.creatures = creatures;
		this.particles = particles;
	}

	/** Null or empty for as usual. */
	public static Visible of(@Nullable Map<String, Boolean> all) {
		return all == null || all.isEmpty() ? USUAL : new Visible(all);
	}

	/** The names of all entries, as the core has them. */
	public Collection<String> entries() {
		return all.keySet();
	}

	/** Whether anything is said about blocks. If not, {@link #block} is always true. */
	public boolean saysBlocks() {
		return blocks;
	}

	/** The same for {@link #entity}. */
	public boolean saysEntities() {
		return creatures;
	}

	/** The same for {@link #particle}. */
	public boolean saysParticles() {
		return particles;
	}

	/** Whether this kind of block is seen. */
	public boolean block(String kind) {
		return !blocks || kind("block:", kind, "blocks");
	}

	/** Whether this kind of particle is seen. */
	public boolean particle(String kind) {
		return !particles || kind("particle:", kind, "particles");
	}

	/** Whether this creature, player or thing is seen. */
	public boolean entity(UUID id, String kind, boolean player) {
		if (!creatures) return true;
		Boolean own = single.get(id);
		if (own != null) return own;
		return player ? all.getOrDefault("players", true) : kind("entity:", kind, "entities");
	}

	public boolean beaconBeams() {
		return all.getOrDefault("beacon_beams", true);
	}

	/** Whether the name of this one is seen, or null if it is like all names. */
	public @Nullable Boolean name(UUID id) {
		return names.get(id);
	}

	private boolean kind(String start, String kind, String whole) {
		Boolean own = all.get(start + kind);
		return own != null ? own : all.getOrDefault(whole, true);
	}

	@Override
	public boolean equals(Object other) {
		return other instanceof Visible one && all.equals(one.all);
	}

	@Override
	public int hashCode() {
		return all.hashCode();
	}

	@Override
	public String toString() {
		return all.toString();
	}
}
