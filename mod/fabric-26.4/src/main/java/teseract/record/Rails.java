package teseract.record;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.entity.vehicle.minecart.MinecartBehavior;
import net.minecraft.world.entity.vehicle.minecart.NewMinecartBehavior;
import net.minecraft.world.entity.vehicle.minecart.OldMinecartBehavior;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * What a minecart knows besides its {@link Way}. The usual one remembers the movement that the server named last and takes it up again with every step. In worlds
 * that try the new minecarts, it has a list of steps of its own, and those that have arrived wait until the ones before are done.
 */
final class Rails {
	private Rails() {}

	private static final int USUAL = 1, NEW = 2;
	/** Numbers of one step: place, movement, two angles, weight. */
	private static final int STEP = 9;
	/** Of the new kind, before the steps: which kind, how many ticks are left, how many of the steps are under way. */
	private static final int FIRST = 3;

	private record Fields(Field movement, Field ticksLeft, Field worked) {
		static final Fields ALL = find();

		private static Fields find() {
			try {
				// The last one is a result that the game keeps for the same moment.
				return new Fields(open(OldMinecartBehavior.class, "targetDeltaMovement"), open(NewMinecartBehavior.class, "lerpDelay"), open(NewMinecartBehavior.class, "cacheIndexAlpha"));
			} catch (ReflectiveOperationException e) {
				throw new IllegalStateException("the game moves minecarts in another way", e);
			}
		}

		private static Field open(Class<?> type, String name) throws NoSuchFieldException {
			Field field = type.getDeclaredField(name);
			field.setAccessible(true);
			return field;
		}
	}

	/** Null if there is nothing to know. */
	static double @Nullable [] of(@Nullable MinecartBehavior cart) throws IllegalAccessException {
		if (cart instanceof NewMinecartBehavior rails) {
			int now = rails.currentLerpSteps.size(), all = now + rails.lerpSteps.size();
			if (all == 0) return null;
			double[] way = new double[FIRST + (1 + all) * STEP];
			way[0] = NEW;
			way[1] = Fields.ALL.ticksLeft.getInt(rails);
			way[2] = now;
			put(way, 0, rails.oldLerp);
			for (int i = 0; i < all; i++) put(way, 1 + i, i < now ? rails.currentLerpSteps.get(i) : rails.lerpSteps.get(i - now));
			return way;
		}
		if (!(cart instanceof OldMinecartBehavior) || !(Fields.ALL.movement.get(cart) instanceof Vec3 movement) || movement.equals(Vec3.ZERO)) return null;
		return new double[] {USUAL, movement.x, movement.y, movement.z};
	}

	private static void put(double[] way, int step, NewMinecartBehavior.MinecartStep from) {
		int at = FIRST + step * STEP;
		way[at] = from.position().x;
		way[at + 1] = from.position().y;
		way[at + 2] = from.position().z;
		way[at + 3] = from.movement().x;
		way[at + 4] = from.movement().y;
		way[at + 5] = from.movement().z;
		way[at + 6] = from.yRot();
		way[at + 7] = from.xRot();
		way[at + 8] = from.weight();
	}

	/** Goes on with it. What belongs to a minecart of the other kind is passed over. */
	static void set(@Nullable MinecartBehavior cart, double @Nullable [] way) throws IllegalAccessException {
		if (way != null) for (double one : way) Sane.finite(one);
		if (cart instanceof OldMinecartBehavior) {
			if (way == null) Fields.ALL.movement.set(cart, Vec3.ZERO);
			else if (way.length == 4 && way[0] == USUAL) Fields.ALL.movement.set(cart, movement(way, 1));
		} else if (cart instanceof NewMinecartBehavior rails) {
			rails.lerpSteps.clear();
			rails.currentLerpSteps.clear();
			Fields.ALL.worked.set(rails, null);
			if (way == null || way.length < FIRST + STEP || way[0] != NEW || (way.length - FIRST) % STEP != 0) return;
			// All of them are read before anything is changed.
			List<NewMinecartBehavior.MinecartStep> steps = new ArrayList<>();
			for (int i = 0; i < (way.length - FIRST) / STEP; i++) steps.add(step(way, i));
			Fields.ALL.ticksLeft.setInt(rails, (int) way[1]);
			rails.oldLerp = steps.getFirst();
			double weights = 0;
			for (int i = 1; i < steps.size(); i++) {
				(i <= way[2] ? rails.currentLerpSteps : rails.lerpSteps).add(steps.get(i));
				if (i <= way[2]) weights += steps.get(i).weight();
			}
			rails.currentLerpStepsTotalWeight = weights;
		}
	}

	static NewMinecartBehavior.MinecartStep step(double[] way, int step) {
		int at = FIRST + step * STEP;
		if (!Sane.isPlace(way[at], way[at + 1], way[at + 2])) throw new IllegalArgumentException("no minecart is there");
		return new NewMinecartBehavior.MinecartStep(new Vec3(way[at], way[at + 1], way[at + 2]), movement(way, at + 3), Sane.angle((float) way[at + 6]), Sane.angle((float) way[at + 7]), (float) way[at + 8]);
	}

	private static Vec3 movement(double[] way, int at) {
		Vec3 movement = new Vec3(way[at], way[at + 1], way[at + 2]);
		if (Sane.isTooFast(movement)) throw new IllegalArgumentException("no minecart is so fast");
		return movement;
	}
}
