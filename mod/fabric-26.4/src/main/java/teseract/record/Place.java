package teseract.record;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.phys.Vec3;

/**
 * Exactly where something is when a tick has ended, where the packets alone would not say it: things on their way between two known places
 * when a start state was made, and what the player steers. See {@link Putting} for when to use it.
 *
 * @param age how many ticks it has lived; dropped items move by it
 */
public record Place(int id, double x, double y, double z, float yaw, float pitch, float headYaw, float bodyYaw, double dx, double dy, double dz, int age,
		boolean onGround) {
	public static byte[] write(List<Place> all) {
		Out out = new Out(8 + all.size() * 80);
		out.small(all.size());
		for (Place one : all) {
			out.small(one.id).exact(one.x).exact(one.y).exact(one.z).rough(one.yaw).rough(one.pitch).rough(one.headYaw).rough(one.bodyYaw)
					.exact(one.dx).exact(one.dy).exact(one.dz).small(one.age).one(one.onGround ? 1 : 0);
		}
		return out.take();
	}

	private boolean isSane() {
		return Sane.isPlace(x, y, z) && Sane.isAngle(yaw) && Sane.isAngle(pitch) && Sane.isAngle(headYaw) && Sane.isAngle(bodyYaw) && !Sane.isTooFast(new Vec3(dx, dy, dz));
	}

	/** Without those that make no sense. */
	public static List<Place> read(byte[] bytes) {
		In in = new In(bytes);
		int count = in.count(67);
		List<Place> all = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			Place one = new Place(in.small(), in.exact(), in.exact(), in.exact(), in.rough(), in.rough(), in.rough(), in.rough(), in.exact(), in.exact(), in.exact(),
					in.small(), in.one() != 0);
			if (one.isSane()) all.add(one);
		}
		return all;
	}
}
