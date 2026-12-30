package teseract.record;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

/**
 * Numbers that a recording may say. It can come from anybody. To compare two directions, the game goes from one to the other a full turn at a time, and with a direction
 * like 1e30 it never arrives.
 */
public final class Sane {
	private Sane() {}

	/** Degrees. The game never takes full turns off a player: whoever spins once a second has a million of them after 46 minutes. With this many its loops still end at once. */
	static final float MOST_TURNED = 1e7F;
	/** For any other number with a fraction. A full turn still makes a difference to it, so whatever the game counts down with it ends. */
	static final float MOST = 1e7F;
	/** Blocks that the game looks at when something moves so far in one tick. */
	private static final double MOST_BLOCKS = 1e7;

	public static boolean isAngle(double angle) {
		// Also false for what is no number.
		return Math.abs(angle) <= MOST_TURNED;
	}

	static float angle(float angle) {
		if (!isAngle(angle)) throw new IllegalArgumentException("nobody turns so far");
		return angle;
	}

	static double finite(double number) {
		if (!Double.isFinite(number)) throw new IllegalArgumentException("it is not a number");
		return number;
	}

	/** The number, or the nearest one that is allowed. Whoever limits something says both ends, because a recording can also say less than nothing. What is no number becomes the least. */
	public static double within(double number, double least, double most) {
		return number >= least ? Math.min(number, most) : least;
	}

	static float number(float number) {
		if (!(Math.abs(number) <= MOST)) throw new IllegalArgumentException("no number is so large");
		return number;
	}

	/** Blocks from the middle of the world. Nobody gets farther than 30 million, and where numbers become too large for the game, it looks for blocks without end. */
	private static final double FARTHEST = 4e7;

	public static boolean isPlace(double x, double y, double z) {
		// Also false for what is no number.
		return Math.abs(x) <= FARTHEST && Math.abs(y) <= FARTHEST && Math.abs(z) <= FARTHEST;
	}

	public static boolean isPlace(Vec3 at) {
		return isPlace(at.x, at.y, at.z);
	}

	private static double nearer(double one) {
		return Double.isNaN(one) ? 0 : Math.clamp(one, -FARTHEST, FARTHEST);
	}

	/** Whether the game would search half the world for something in the way. */
	public static boolean isTooFast(Vec3 movement) {
		return !((Math.abs(movement.x) + 1) * (Math.abs(movement.y) + 1) * (Math.abs(movement.z) + 1) <= MOST_BLOCKS);
	}

	/** Just before this ticks. Packets of a recording bring directions and movements, too, and those the game takes as they are. True if something was wrong with it. */
	public static boolean tame(Entity one) {
		boolean fine = isAngle(one.getYRot()) && isAngle(one.yRotO) && isAngle(one.xRotO) && !isTooFast(one.getDeltaMovement()) && isPlace(one.position());
		if (!isAngle(one.getYRot())) one.setYRot(0);
		if (!isAngle(one.yRotO)) one.yRotO = one.getYRot();
		if (!isAngle(one.xRotO)) one.xRotO = one.getXRot();
		if (one instanceof LivingEntity living) {
			if (!isAngle(living.yBodyRot)) living.yBodyRot = one.getYRot();
			if (!isAngle(living.yBodyRotO)) living.yBodyRotO = living.yBodyRot;
			if (!isAngle(living.yHeadRot)) living.yHeadRot = one.getYRot();
			if (!isAngle(living.yHeadRotO)) living.yHeadRotO = living.yHeadRot;
		}
		if (isTooFast(one.getDeltaMovement())) one.setDeltaMovement(Vec3.ZERO);
		if (!isPlace(one.position())) one.setPos(nearer(one.getX()), nearer(one.getY()), nearer(one.getZ()));
		return !fine;
	}
}
