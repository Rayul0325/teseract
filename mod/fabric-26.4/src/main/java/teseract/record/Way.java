package teseract.record;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.List;
import net.minecraft.core.PositionAndRotation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.InterpolationHandler;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * The way something still has to go. A server names a new place only now and then, and the game takes a few ticks to get there and to turn. What comes
 * next counts from the end of that way: a step that says nothing about turning leaves the turn that is going on. So somebody who begins to look in the
 * middle needs to know the way, not only the place.
 *
 * <p>The end still counts when it was reached long ago: if a message has several steps at once, a creature turns on them from where the last message had left
 * it, and not from where it looks. So whoever stands still has something to tell, too.
 */
final class Way {
	private Way() {}

	/** The game has two kinds: straight to the end, or along a list of steps. The last is the end of such a list that nothing is left of. */
	private static final int STRAIGHT = 1, STEPS = 2, ARRIVED = 3;
	/** Numbers of a place with its two angles. */
	private static final int PLACE = 5;

	/** The insides of these classes, found once. */
	private record Fields(Field entity, Field last, Field straight, Field ticksLeft, Field steps, Field list, Field here, Field stepTicksLeft, Field weights, Field weight, Constructor<?> step) {
		static final Fields ALL = find();

		private static Fields find() {
			try {
				String of = "net.minecraft.world.entity.";
				Class<?> both = Class.forName(of + "AbstractInterpolationHandler"), straight = Class.forName(of + "LinearInterpolationHandler"), steps = Class.forName(of + "SteppedInterpolationHandler");
				Class<?> straightData = Class.forName(straight.getName() + "$InterpolationData"), stepsData = Class.forName(steps.getName() + "$InterpolationData"), step = Class.forName(steps.getName() + "$Step");
				Constructor<?> make = step.getDeclaredConstructor(Vec3.class, float.class, float.class, int.class);
				make.setAccessible(true);
				return new Fields(open(both, "entity"), open(both, "lastPositionAndRotation"), open(straight, "interpolationData"), open(straightData, "remainingSteps"), open(steps, "interpolationData"),
						open(stepsData, "remainingSteps"), open(stepsData, "currentStepPosRot"), open(stepsData, "remainingTicks"), open(stepsData, "totalWeight"), open(step, "weight"), make);
			} catch (ReflectiveOperationException e) {
				throw new IllegalStateException("the game moves things in another way", e);
			}
		}

		private static Field open(Class<?> type, String name) throws NoSuchFieldException {
			Field field = type.getDeclaredField(name);
			field.setAccessible(true);
			return field;
		}
	}

	/** Null if there is no way to go and none that still counts. */
	static double @Nullable [] of(@Nullable InterpolationHandler handler) throws IllegalAccessException {
		// Many things never have a way, and need no fields to say so.
		if (handler == null || handler == InterpolationHandler.NO_OP) return null;
		Fields all = Fields.ALL;
		if (!handler.hasActiveInterpolation()) {
			if (handler.getClass() != all.steps.getDeclaringClass()) return null;
			double[] way = new double[1 + PLACE];
			way[0] = ARRIVED;
			put(way, 1, all.steps.get(handler));
			return way;
		}
		if (handler.getClass() == all.straight.getDeclaringClass()) {
			Object data = all.straight.get(handler);
			double[] way = new double[2 + 2 * PLACE];
			way[0] = STRAIGHT;
			way[1] = all.ticksLeft.getInt(data);
			put(way, 2, all.last.get(handler));
			put(way, 2 + PLACE, data);
			return way;
		}
		if (handler.getClass() != all.steps.getDeclaringClass()) return null;
		Object data = all.steps.get(handler);
		List<?> steps = (List<?>) all.list.get(data);
		int first = 3 + 3 * PLACE;
		double[] way = new double[first + steps.size() * (PLACE + 1)];
		way[0] = STEPS;
		way[1] = all.stepTicksLeft.getFloat(data);
		way[2] = all.weights.getFloat(data);
		put(way, 3, all.last.get(handler));
		put(way, 3 + PLACE, data);
		put(way, 3 + 2 * PLACE, all.here.get(data));
		for (int i = 0; i < steps.size(); i++) {
			put(way, first + i * (PLACE + 1), steps.get(i));
			way[first + i * (PLACE + 1) + PLACE] = all.weight.getFloat(steps.get(i));
		}
		return way;
	}

	/** For tests: rounded, and how much of the way each step is. Without a wire in between, the game counts the same steps in another measure. */
	static String look(double[] way) {
		double[] all = way.clone();
		if (all[0] == STEPS) {
			for (int at = 3 + 3 * PLACE + PLACE; at < all.length; at += PLACE + 1) all[at] /= way[2];
			all[2] = 1;
		}
		StringBuilder text = new StringBuilder();
		for (double one : all) text.append(Math.round(one * 100) / 100.0).append(' ');
		return text.toString();
	}

	private static void put(double[] way, int at, Object place) {
		PositionAndRotation from = (PositionAndRotation) place;
		Vec3 position = from.position() == null ? Vec3.ZERO : from.position();
		way[at] = position.x;
		way[at + 1] = position.y;
		way[at + 2] = position.z;
		way[at + 3] = from.yRot();
		way[at + 4] = from.xRot();
	}

	/** Throws if a direction in it is none. */
	private static void check(double[] way) {
		for (double one : way) Sane.finite(one);
		int first = way[0] == STRAIGHT ? 2 : way[0] == STEPS ? 3 : 1, steps = 3 + 3 * PLACE;
		for (int at = first; at + PLACE <= way.length; at += way[0] == STEPS && at >= steps ? PLACE + 1 : PLACE) {
			Sane.angle((float) way[at + 3]);
			Sane.angle((float) way[at + 4]);
		}
	}

	/** Goes on with a way. The thing has to be where it was then. A way of another kind is passed over. */
	static void set(@Nullable InterpolationHandler handler, double @Nullable [] way) throws ReflectiveOperationException {
		if (handler == null) return;
		handler.cancel();
		if (handler == InterpolationHandler.NO_OP) return;
		Fields all = Fields.ALL;
		// The first recordings do not say where a way had ended, and damaged ones say nonsense. Mostly it is where the thing is now.
		if (handler.getClass() == all.steps.getDeclaringClass()) {
			PositionAndRotation here = ((Entity) all.entity.get(handler)).storePositionAndRotation();
			((PositionAndRotation.Mutable) all.steps.get(handler)).set(here.position(), here.yRot(), here.xRot());
		}
		if (way == null || way.length == 0) return;
		check(way);
		if (way[0] == ARRIVED && way.length == 1 + PLACE && handler.getClass() == all.steps.getDeclaringClass()) {
			set(all.steps.get(handler), way, 1);
		} else if (way[0] == STRAIGHT && way.length == 2 + 2 * PLACE && handler.getClass() == all.straight.getDeclaringClass()) {
			Object data = all.straight.get(handler);
			set(all.last.get(handler), way, 2);
			set(data, way, 2 + PLACE);
			all.ticksLeft.setInt(data, (int) way[1]);
		} else if (way[0] == STEPS && way.length >= 3 + 3 * PLACE && (way.length - 3 - 3 * PLACE) % (PLACE + 1) == 0 && handler.getClass() == all.steps.getDeclaringClass()) {
			Object data = all.steps.get(handler);
			set(all.last.get(handler), way, 3);
			set(data, way, 3 + PLACE);
			set(all.here.get(data), way, 3 + 2 * PLACE);
			@SuppressWarnings("unchecked") List<Object> steps = (List<Object>) all.list.get(data);
			steps.clear();
			for (int at = 3 + 3 * PLACE; at < way.length; at += PLACE + 1) {
				Object step = all.step.newInstance(new Vec3(way[at], way[at + 1], way[at + 2]), (float) way[at + 3], (float) way[at + 4], 1);
				all.weight.setFloat(step, (float) way[at + PLACE]);
				steps.add(step);
			}
			all.stepTicksLeft.setFloat(data, (float) way[1]);
			all.weights.setFloat(data, (float) way[2]);
		}
	}

	private static void set(Object place, double[] way, int at) {
		((PositionAndRotation.Mutable) place).set(new Vec3(way[at], way[at + 1], way[at + 2]), (float) way[at + 3], (float) way[at + 4]);
	}
}
