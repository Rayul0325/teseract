package teseract.hide;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.function.Supplier;
import net.minecraft.client.particle.ItemPickupParticle;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleGroup;
import net.minecraft.client.particle.TerrainParticle;
import net.minecraft.core.Registry;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;
import teseract.hide.HideMixins.Part;
import teseract.hide.mixin.GroupAccess;
import teseract.hide.mixin.PickupAccess;
import teseract.land.Land;
import teseract.replay.Replays;
import teseract.replay.Shows;
import teseract.replay.Visible;

/** What a scene says about creatures, particles, names and parts of the screen, for the mixins of this package. It is about pictures only: whatever is hidden lives on, is heard, and uses up as much chance as before. */
public final class Hide {
	private Hide() {}

	/** Which of our places in the game are there, once somebody has asked. */
	private static final Map<Part, Boolean> there = new EnumMap<>(Part.class);
	/** The creature, or the state of the block, that is at work now. Particles that come up meanwhile are from this one. */
	private static @Nullable Object maker;
	/** What {@link Visible#particle} said about each kind, as long as the scene wants the same. */
	private static final Map<ParticleType<?>, Boolean> kinds = new IdentityHashMap<>();
	private static Visible kindsOf = Visible.USUAL;

	private static boolean isThere(Part part) {
		return there.computeIfAbsent(part, HideMixins::areIn);
	}

	private static Visible visible() {
		return Replays.isOn() ? Replays.shown().viewer().shows().visible() : Visible.USUAL;
	}

	/** The names of all that this asks for and that this game cannot do. */
	public static List<String> without(Shows shows) {
		List<String> all = new ArrayList<>();
		for (Shows.Part one : Shows.Part.values()) if (shows.has(one) && !isThere(Part.SCREEN)) all.add(one.key());
		for (String one : shows.visible().entries()) {
			boolean can;
			if (one.equals("blocks") || one.startsWith("block:") || one.equals("beacon_beams")) continue;
			else if (one.startsWith("nametag:")) can = isThere(Part.NAMES);
			else if (one.equals("particles")) can = isThere(Part.PARTICLES);
			else if (one.startsWith("particle:")) can = isThere(Part.PARTICLES) && knows(BuiltInRegistries.PARTICLE_TYPE, one);
			else can = isThere(Part.CREATURES) && (!one.startsWith("entity:") || knows(BuiltInRegistries.ENTITY_TYPE, one));
			if (!can) all.add(one);
		}
		return all;
	}

	private static boolean knows(Registry<?> kinds, String entry) {
		Identifier id = Identifier.tryParse(entry.substring(entry.indexOf(':') + 1));
		return id != null && kinds.containsKey(id);
	}

	// ---- creatures, players and things

	/** Whether this one is not on the picture, with all that belongs to it: its fire, its shadow, what it holds. Who rides it, or is ridden, stays. A line in the water goes with the one who holds the rod. */
	public static boolean hides(Entity who) {
		// A block that falls is a thing of its own, but looks like the block.
		if (who instanceof FallingBlockEntity block && Land.hides(block.getBlockState()) && isThere(Part.CREATURES)) return true;
		Visible visible = visible();
		if (!visible.saysEntities() || !isThere(Part.CREATURES)) return false;
		return hides(visible, who) || who instanceof FishingHook hook && hook.getPlayerOwner() instanceof Player owner && hides(visible, owner);
	}

	private static boolean hides(Visible visible, Entity who) {
		return !visible.entity(who.getUUID(), BuiltInRegistries.ENTITY_TYPE.getKey(who.getType()).toString(), who instanceof Player);
	}

	// ---- particles

	/** Everything that comes up while this runs is from {@code who}, also when somebody else is at work in between. */
	public static void by(@Nullable Object who, Runnable work) {
		Object before = maker;
		maker = who;
		try {
			work.run();
		} finally {
			maker = before;
		}
	}

	/** Writes on a new particle who made it and, if that is known, its kind. Always, in a replay: a scene may want to hide what is in the air already. */
	public static void made(Particle one, @Nullable ParticleType<?> kind) {
		if (!Replays.isOn() || !(one instanceof Made made)) return;
		if (kind != null) made.teseract$kind(kind);
		if (made.teseract$maker() == null) made.teseract$maker(maker);
	}

	/** The same for one that is only now in the air. Bits of broken blocks have not been made in the usual way. */
	public static void added(Particle one) {
		made(one, one instanceof TerrainParticle && one instanceof Made made && made.teseract$kind() == null ? ParticleTypes.BLOCK : null);
	}

	/** Lets the game look at only those of this group that are on the picture. All of them stay in the air. */
	public static <T> T drawn(ParticleGroup<?> group, Supplier<T> look) {
		Visible visible = visible();
		if (!visible.saysParticles() && !visible.saysEntities() && !visible.saysBlocks() || !isThere(Part.PARTICLES)) return look.get();
		if (!visible.equals(kindsOf)) {
			kindsOf = visible;
			kinds.clear();
		}
		GroupAccess of = (GroupAccess) group;
		Queue<Particle> all = of.teseract$queue(), shown = new ArrayDeque<>(all.size());
		for (Particle one : all) if (isShown(visible, one)) shown.add(one);
		if (shown.size() == all.size()) return look.get();
		of.teseract$queue(shown);
		try {
			return look.get();
		} finally {
			of.teseract$queue(all);
		}
	}

	private static boolean isShown(Visible visible, Particle one) {
		Made made = (Made) one;
		// The flame of a hidden torch, the smoke of a hidden campfire.
		if (made.teseract$maker() instanceof Entity who && hides(who) || made.teseract$maker() instanceof BlockState block && Land.hides(block)) return false;
		// A thing that flies to whoever takes it is a particle only for the game.
		if (one instanceof ItemPickupParticle) return !hides(((PickupAccess) one).teseract$taker());
		ParticleType<?> kind = made.teseract$kind();
		return kind == null ? visible.particle("") : kinds.computeIfAbsent(kind, _ -> visible.particle(String.valueOf(BuiltInRegistries.PARTICLE_TYPE.getKey(kind))));
	}

	// ---- names

	/** Whether the name above this one is on the picture, if the game would show it. */
	public static boolean showsName(Entity who) {
		return !Replays.isOn() || Replays.shown().viewer().showsName(who);
	}
}
