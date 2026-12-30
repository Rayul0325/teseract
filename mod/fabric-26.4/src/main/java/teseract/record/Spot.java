package teseract.record;

import java.util.ArrayList;
import java.util.List;

/**
 * Where something is when a tick has ended, and which way it faces, and nothing more: how it turns its head and its body, how its legs go and how old it is stays with the
 * game. For recordings that come from somewhere else. {@link Place} says all of it.
 */
public record Spot(int id, double x, double y, double z, float yaw, float pitch, boolean onGround) {
	private static final int LEAST = 34;

	public static byte[] write(List<Spot> all) {
		Out out = new Out(8 + all.size() * 38);
		out.small(all.size());
		for (Spot one : all) out.small(one.id).exact(one.x).exact(one.y).exact(one.z).rough(one.yaw).rough(one.pitch).one(one.onGround ? 1 : 0);
		return out.take();
	}

	boolean isSane() {
		return Sane.isPlace(x, y, z) && Sane.isAngle(yaw) && Sane.isAngle(pitch);
	}

	/** Without those that make no sense. */
	public static List<Spot> read(byte[] bytes) {
		In in = new In(bytes);
		int count = in.count(LEAST);
		List<Spot> all = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			Spot one = new Spot(in.small(), in.exact(), in.exact(), in.exact(), in.rough(), in.rough(), in.one() != 0);
			if (one.isSane()) all.add(one);
		}
		return all;
	}
}
