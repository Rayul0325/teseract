package teseract.record;

import com.mojang.authlib.GameProfile;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.InterpolationHandler;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.PositionPath;
import net.minecraft.world.entity.PositionStep;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.entity.vehicle.minecart.NewMinecartBehavior;
import net.minecraft.world.phys.Vec3;

/**
 * A thing and its twin. The first one hears all messages of a server. The twin is made at some moment from what a start state says of the first, and hears only what
 * comes later. From then on both have to be the same, whatever moment that was: on the way, just arrived, or long at rest.
 */
public final class TwinCheck {
	private TwinCheck() {}

	private static final int LAST = 44;

	/** What a server may say before tick {@code tick}. The numbers are such that every step and every rest between them matters. */
	private static void hear(Entity one, int tick) {
		Vec3 from = new Vec3(100, 200, 100);
		switch (tick) {
			case 1 -> {
				one.lerpMotion(new Vec3(0.2, 0, 0.1));
				one.moveOrInterpolateTo(PositionPath.of(from.add(0.5, 0, 0)), 20, 5);
			}
			// It says nothing of the turn that is going on.
			case 3 -> one.moveOrInterpolateTo(PositionPath.of(from.add(0.7, 0, 0)));
			// After a rest, a way of several steps, and it turns meanwhile.
			case 14 -> one.moveOrInterpolateTo(steps(false, from.add(0.8, 0, 0.1), from.add(0.9, 0, 0.3), from.add(1, 0, 0.6)), -70, 10);
			case 15 -> one.moveOrInterpolateTo(PositionPath.stepped(List.of(new PositionStep(from.add(1.1, 0, 0.6), 1)), true), -135, 10);
			case 16 -> one.lerpMotion(new Vec3(-0.3, 0, 0.2));
			case 17 -> one.moveOrInterpolateTo(-100, -20);
			// Out and back again: it ends where it was.
			case 30 -> one.moveOrInterpolateTo(steps(false, from.add(1.4, 0, 0.6), from.add(1.4, 0, 0.2), from.add(1.1, 0, 0.6)), 60, 0);
			case 31 -> one.moveOrInterpolateTo(steps(false, from.add(1.2, 0, 0.6), from.add(1.3, 0, 0.7)), 90, 0);
			default -> {}
		}
		if (one instanceof AbstractMinecart cart && cart.getBehavior() instanceof NewMinecartBehavior rails) {
			if (tick == 1 || tick == 3 || tick == 14 || tick == 15 || tick == 30) {
				for (int i = 1; i <= 3; i++) rails.lerpSteps.add(new NewMinecartBehavior.MinecartStep(from.add(tick * 0.1 + i * 0.2, 0, i * 0.1), new Vec3(0.2, 0, i * 0.1), tick * 10 + i * 20, i, i));
			}
		}
	}

	private static PositionPath steps(boolean atOnce, Vec3... all) {
		List<PositionStep> steps = new ArrayList<>();
		for (Vec3 one : all) steps.add(new PositionStep(one, 1));
		return PositionPath.stepped(steps, atOnce);
	}

	private static void tick(Entity one) {
		one.commonTick();
		if (one instanceof AbstractMinecart cart) cart.getBehavior().tick();
		if (one instanceof RemotePlayer player) player.aiStep();
	}

	private static String look(Entity one) {
		return one.position() + " yaw " + one.getYRot() + " pitch " + one.getXRot() + " motion " + one.getDeltaMovement();
	}

	private static Entity onRails(Entity cart) {
		try {
			var field = AbstractMinecart.class.getDeclaredField("behavior");
			field.setAccessible(true);
			field.set(cart, new NewMinecartBehavior((AbstractMinecart) cart));
			return cart;
		} catch (ReflectiveOperationException e) {
			throw new AssertionError(e);
		}
	}

	/** One line for each kind. An error names every kind and moment that went wrong. */
	public static List<String> all(Minecraft game) {
		List<String> lines = new ArrayList<>(), wrong = new ArrayList<>();
		one(game, "cow", level -> EntityTypes.COW.create(level, EntitySpawnReason.LOAD), lines, wrong);
		one(game, "cow in a recording from before", level -> EntityTypes.COW.create(level, EntitySpawnReason.LOAD), lines, wrong);
		one(game, "player", level -> new RemotePlayer(level, new GameProfile(new UUID(3, 4), "twin")), lines, wrong);
		one(game, "boat", level -> EntityTypes.OAK_BOAT.create(level, EntitySpawnReason.LOAD), lines, wrong);
		one(game, "orb", level -> EntityTypes.EXPERIENCE_ORB.create(level, EntitySpawnReason.LOAD), lines, wrong);
		one(game, "minecart", level -> EntityTypes.MINECART.create(level, EntitySpawnReason.LOAD), lines, wrong);
		one(game, "minecart that moves in the new way", level -> onRails(EntityTypes.MINECART.create(level, EntitySpawnReason.LOAD)), lines, wrong);
		if (!wrong.isEmpty()) throw new AssertionError(wrong.size() + " twins go another way:\n" + String.join("\n", wrong));
		return lines;
	}

	private static void one(Minecraft game, String name, Function<ClientLevel, Entity> make, List<String> lines, List<String> wrong) {
		int apart = 0;
		String first = "";
		double turned = 0;
		for (int copied = 0; copied <= LAST; copied++) {
			Entity whole = make.apply(game.level), twin = make.apply(game.level);
			whole.setId(1);
			twin.setId(1);
			whole.snapTo(new Vec3(100, 200, 100), 0, 0);
			boolean same = true;
			for (int tick = 0; tick <= LAST; tick++) {
				if (tick == copied) copy(whole, twin, name.endsWith("before"));
				hear(whole, tick);
				if (tick >= copied) hear(twin, tick);
				float before = whole.getYRot();
				tick(whole);
				turned += Math.abs(whole.getYRot() - before);
				if (tick < copied) continue;
				tick(twin);
				if (!same || look(whole).equals(look(twin))) continue;
				same = false;
				if (apart++ == 0) first = "copied before tick " + copied + ", at " + tick + " " + look(whole) + ", its twin " + look(twin);
			}
		}
		if (turned == 0) wrong.add(name + ": it never turned");
		if (apart > 0) wrong.add(name + ": " + apart + " of " + (LAST + 1) + " moments, first " + first);
		else lines.add(name + ": the same after a copy at any of " + (LAST + 1) + " moments");
	}

	/** As a start state does it, see {@code Stage.build}. The first recordings say nothing of a way that is over ({@code old}). */
	private static void copy(Entity from, Entity to, boolean old) {
		Insides all = new Insides();
		try {
			all.add(1, from, true);
		} catch (IllegalAccessException e) {
			throw new AssertionError(e);
		}
		Putting.put(to, WorldCopy.place(from));
		if (from instanceof LivingEntity one && to instanceof LivingEntity other) Putting.put(other, WorldCopy.stance(one));
		Insides.put(all.write(), _ -> to);
		try {
			if (old && Way.of(way(from)) instanceof double[] way && way[0] == 3) {
				// As in a new world, where nobody has said anything yet.
				((net.minecraft.core.PositionAndRotation.Mutable) steps(way(to))).set(Vec3.ZERO, 0, 0);
				Way.set(way(to), null);
			}
		} catch (ReflectiveOperationException e) {
			throw new AssertionError(e);
		}
		to.setOldPosAndRot();
	}

	private static Object steps(InterpolationHandler handler) throws ReflectiveOperationException {
		var field = handler.getClass().getDeclaredField("interpolationData");
		field.setAccessible(true);
		return field.get(handler);
	}

	private static InterpolationHandler way(Entity one) throws ReflectiveOperationException {
		var field = Entity.class.getDeclaredField("interpolationHandler");
		field.setAccessible(true);
		return (InterpolationHandler) field.get(one);
	}

	/** How far up the item is in the hand of the viewer (1 is all the way), and how far the hand is behind the look. */
	public static double[] hand(Minecraft game) {
		try {
			var hands = game.player.firstPersonHandsAndItems();
			var field = hands.getClass().getDeclaredField("mainHandHeight");
			field.setAccessible(true);
			return new double[] {field.getFloat(hands), Math.abs(game.player.getXRot() - game.player.xBob) + Math.abs(game.player.getYRot() - game.player.yBob)};
		} catch (ReflectiveOperationException e) {
			throw new AssertionError(e);
		}
	}

	/** How many steps are left on the way of this creature, and how far it turns on them. */
	public static double[] stepsOf(Entity one) {
		try {
			double[] way = Way.of(way(one));
			// See Way: after three numbers and three places come the steps, each a place and a weight.
			if (way == null || way[0] != 2) return new double[] {0, 0};
			int steps = (way.length - 18) / 6;
			return new double[] {steps, steps == 0 ? 0 : Math.abs(way[18 + (steps - 1) * 6 + 3] - way[18 + 3])};
		} catch (ReflectiveOperationException e) {
			throw new AssertionError(e);
		}
	}
}
