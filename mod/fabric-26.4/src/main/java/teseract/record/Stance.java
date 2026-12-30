package teseract.record;

import java.util.ArrayList;
import java.util.List;

/**
 * What a creature's legs, body and head are in the middle of when a start state is made. The game works this out by itself from tick to tick, so somebody who
 * begins to look later would see it turn and step differently for a while.
 *
 * @param headTo where the head is turning to, in {@code headSteps} more ticks
 * @param steadyHead the direction of the head when it last turned far, {@code steadyTicks} ago; the body follows it after a while
 * @param walked how far through its steps it is, and {@code walkSpeed} how fast
 */
public record Stance(int id, double headTo, int headSteps, float steadyHead, int steadyTicks, float walked, float walkSpeed) {
	public static byte[] write(List<Stance> all) {
		Out out = new Out(8 + all.size() * 30);
		out.small(all.size());
		for (Stance one : all) out.small(one.id).exact(one.headTo).small(one.headSteps).rough(one.steadyHead).small(one.steadyTicks).rough(one.walked).rough(one.walkSpeed);
		return out.take();
	}

	/** Without those that make no sense. */
	public static List<Stance> read(byte[] bytes) {
		In in = new In(bytes);
		int count = in.count(23);
		List<Stance> all = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			Stance one = new Stance(in.small(), in.exact(), in.small(), in.rough(), in.small(), in.rough(), in.rough());
			if (Sane.isAngle(one.headTo) && Sane.isAngle(one.steadyHead) && Float.isFinite(one.walked + one.walkSpeed)) all.add(one);
		}
		return all;
	}
}
