package teseract.editor.model;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import teseract.editor.model.Graph.Side;
import teseract.editor.model.Graph.Stretch;
import teseract.editor.model.Scene.Key;
import teseract.editor.model.Scene.Track;

/**
 * What pulling a handle of a keyframe changes, in a graph and on the path in the picture. How the curves are now comes from the core; here a pulled handle only becomes the slope that is sent to it.
 *
 * <p>The rules: a side that the core has chosen becomes one by hand, and looks the same where nobody pulls. Both sides of a keyframe stay in line, unless only one is wanted, or they were apart
 * already. A stretch that is straight or waits has no handles in the picture, and nothing here bends it because of its neighbour.
 *
 * <p>While somebody drags, {@code track} and {@code graph} are those from before the drag. The graph has to reach from the keyframe before to the one after.
 */
public final class Bends {
	/** The handle of a curve between two keyframes is as long as a third of the way that its slope would go in the time between them. */
	private static final double THIRD = 1 / 3.0;
	private static final double SAME = 1e-6;

	private Bends() {}

	/** Where the handle of a camera keyframe is in the world: the one towards the next keyframe if it {@code leaves}, or the one from the keyframe before. Null where there is none. */
	public static double @Nullable [] handle(Track track, Graph graph, UUID key, boolean leaves) {
		Key own = track.key(key);
		Stretch stretch = beside(graph, key, leaves);
		if (track.kind() != Kind.CAMERA || own == null || stretch == null || !bends(track, stretch)) return null;
		Side side = leaves ? stretch.leaves() : stretch.arrives();
		if (side == null) return null;
		double reach = stretch.seconds() * THIRD * (leaves ? 1 : -1);
		double[] place = new double[3];
		for (int i = 0; i < place.length; i++) place[i] = own.value().get(i) + side.slopes()[i] * reach;
		return place;
	}

	/** The keyframes as they are when that handle is pulled to a place in the world. The camera stays as fast at the keyframe as it was, measured by the average. {@code alone} leaves the other side of the keyframe as it is. Empty where there is no handle. */
	public static List<Key> pulled(Track track, Graph graph, UUID key, boolean leaves, double x, double y, double z, boolean alone) {
		Key own = track.key(key);
		Stretch stretch = beside(graph, key, leaves);
		if (own == null || stretch == null || handle(track, graph, key, leaves) == null) return List.of();
		double reach = stretch.seconds() * THIRD * (leaves ? 1 : -1);
		double[] place = {x, y, z}, slopes = new double[own.value().size()];
		Arrays.fill(slopes, Double.NaN);
		for (int i = 0; i < place.length; i++) slopes[i] = (place[i] - own.value().get(i)) / reach;
		return bent(track, graph, key, leaves, slopes, alone).stream().map(one -> one.id().equals(key) ? keepsPace(track, graph, one) : one).toList();
	}

	/**
	 * Who bends the way in the picture does not mean the speed, and the camera would rush where a handle got longer. So the keyframe takes along the pace that it had, on one side only: the other side
	 * follows it, and both far ends stay as fast as the stretches beside them, which nobody has touched. {@code docs/camera-math.md} says why not on all sides.
	 */
	private static Key keepsPace(Track track, Graph graph, Key key) {
		// Chosen by somebody, or kept by an earlier pull. Taken anew from the bent way it would creep.
		if (key.ease().paceIn() != null || key.ease().paceOut() != null) return key;
		Stretch before = beside(graph, key.id(), false), after = beside(graph, key.id(), true);
		// A pace reaches into the stretch on the other side. One that is straight has not been touched, and stays as it is.
		if (before != null && isStraight(track, before) || after != null && isStraight(track, after)) return key;
		boolean arrives = before != null && before.arrives() != null && before.hasSpeed();
		Side side = arrives ? before.arrives() : after == null || !after.hasSpeed() ? null : after.leaves();
		return side == null || Double.isNaN(side.pace()) ? key : key.with(key.ease().pace(!arrives, side.pace()));
	}

	private static boolean isStraight(Track track, Stretch stretch) {
		Key from = track.key(stretch.from());
		return from != null && from.way() == Way.LINEAR;
	}

	/** The keyframes as they are with other slopes on one side of a keyframe. A slope that is no number stays as it is. The two keyframes of the stretch are always among them. */
	public static List<Key> bent(Track track, Graph graph, UUID key, boolean leaves, double[] slopes, boolean alone) {
		Stretch stretch = beside(graph, key, leaves), other = beside(graph, key, !leaves);
		if (stretch == null) return List.of();
		Map<UUID, Key> keys = new LinkedHashMap<>();
		boolean line = !alone && other != null && bends(track, other) && inLine(stretch, other, leaves, slopes);
		bend(track, keys, stretch, leaves, slopes);
		if (line) bend(track, keys, other, !leaves, slopes);
		return List.copyOf(keys.values());
	}

	private static @Nullable Stretch beside(Graph graph, UUID key, boolean leaves) {
		for (Stretch one : graph.stretches()) if ((leaves ? one.from() : one.to()).equals(key)) return one;
		return null;
	}

	private static boolean bends(Track track, Stretch stretch) {
		Key from = track.key(stretch.from());
		return from != null && (from.way() == Way.SMOOTH || from.way() == Way.HERMITE);
	}

	/** Whether both sides of a keyframe go on in the same way, in the numbers that are pulled. */
	private static boolean inLine(Stretch pulled, Stretch other, boolean leaves, double[] slopes) {
		Side one = leaves ? pulled.leaves() : pulled.arrives(), two = leaves ? other.arrives() : other.leaves();
		if (one == null || two == null) return false;
		for (int i = 0; i < slopes.length; i++) if (!Double.isNaN(slopes[i]) && Math.abs(one.slopes()[i] - two.slopes()[i]) > SAME * Math.max(1, Math.abs(one.slopes()[i]))) return false;
		return true;
	}

	private static void bend(Track track, Map<UUID, Key> keys, Stretch stretch, boolean leaves, double[] slopes) {
		Key from = keys.getOrDefault(stretch.from(), track.key(stretch.from())), to = keys.getOrDefault(stretch.to(), track.key(stretch.to()));
		Side starts = stretch.leaves(), ends = stretch.arrives();
		if (from == null || to == null || starts == null || ends == null) return;
		boolean byHand = from.way() == Way.HERMITE;
		Value out = byHand && from.out() != null ? from.out() : new Value(starts.slopes()), in = byHand && to.in() != null ? to.in() : new Value(ends.slopes());
		for (int i = 0; i < slopes.length; i++) {
			if (Double.isNaN(slopes[i])) continue;
			if (leaves) out = out.with(i, slopes[i]);
			else in = in.with(i, slopes[i]);
		}
		// Along a path the reach of a handle is about time, and no bend.
		if (!byHand && track.kind() != Kind.CAMERA && track.kind() != Kind.TRACK_ENTITY) {
			// What is left from an earlier bend must not come back.
			if (from.ease().reachOut() != null) from = from.with(from.ease().reach(true, starts.reach()));
			if (to.ease().reachIn() != null) to = to.with(to.ease().reach(false, ends.reach()));
		}
		// The other end stays with the core if nobody has chosen it and it does not depend on the way.
		boolean keep = from.way() == Way.SMOOTH || byHand;
		from = from.with(Way.HERMITE).slopes(from.in(), leaves || !keep || from.out() != null ? out : null);
		to = to.slopes(!leaves || !keep || to.in() != null ? in : null, to.out());
		keys.put(from.id(), from);
		keys.put(to.id(), to);
	}
}
