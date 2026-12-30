package teseract.record;

import net.minecraft.world.entity.Pose;
import net.minecraft.world.phys.Vec3;

/**
 * The recorded player when a tick has ended. No packet tells it, because the player's own game decides it. See
 * {@link Putting} for when to use it.
 *
 * @param yaw not wrapped: it may be more than a full turn
 * @param dx how it moves
 * @param walked how far it has walked and {@code bob} how strongly the view swings; together they are the swinging of the view
 * @param legs how far through its steps it is, and {@code legSpeed} how fast; others see it
 * @param pose the number of the {@code Pose}
 * @param flags see the constants
 * @param useTicksLeft how long an item goes on being used
 */
public record Self(double x, double y, double z, float yaw, float pitch, float headYaw, float bodyYaw, float dx, float dy, float dz, float walked,
		float bob, float legs, float legSpeed, int pose, int flags, int useTicksLeft) {
	public static final int ON_GROUND = 1, SNEAKS = 2, SPRINTS = 4, SWIMS = 8, GLIDES = 16, USES_ITEM = 32, USES_OFF_HAND = 64, FLIES = 128, BURNS = 256;

	public boolean is(int flag) {
		return (flags & flag) != 0;
	}

	public byte[] write() {
		return new Out(90).exact(x).exact(y).exact(z).rough(yaw).rough(pitch).rough(headYaw).rough(bodyYaw).rough(dx).rough(dy).rough(dz).rough(walked)
				.rough(bob).rough(legs).rough(legSpeed).one(pose).small(flags).small(useTicksLeft).take();
	}

	/** One that makes no sense is an {@link IllegalArgumentException}. */
	public static Self read(byte[] bytes) {
		In in = new In(bytes);
		Self self = new Self(in.exact(), in.exact(), in.exact(), in.rough(), in.rough(), in.rough(), in.rough(), in.rough(), in.rough(), in.rough(), in.rough(),
				in.rough(), in.rough(), in.rough(), in.one(), in.small(), in.small());
		for (float angle : new float[] {self.yaw, self.pitch, self.headYaw, self.bodyYaw}) Sane.angle(angle);
		Sane.finite(self.x + self.y + self.z + self.walked + self.bob + self.legs + self.legSpeed);
		if (!Sane.isPlace(self.x, self.y, self.z)) throw new IllegalArgumentException("nobody is so far away");
		if (Sane.isTooFast(new Vec3(self.dx, self.dy, self.dz))) throw new IllegalArgumentException("nobody is so fast");
		if (self.pose >= Pose.values().length) throw new IllegalArgumentException("there is no pose " + self.pose);
		return self;
	}
}
