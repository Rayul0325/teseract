package teseract.editor;

import static teseract.editor.Say.say;
import static teseract.editor.ui.Theme.*;

import imgui.ImDrawList;
import imgui.ImGui;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import teseract.editor.model.Bends;
import teseract.editor.model.Desk;
import teseract.editor.model.Graph;
import teseract.editor.model.Kind;
import teseract.editor.model.Picks;
import teseract.editor.model.Scene;
import teseract.editor.model.Scene.Key;
import teseract.editor.model.Scene.Track;
import teseract.editor.model.Times;
import teseract.editor.model.Value;
import teseract.editor.model.Way;
import teseract.editor.ui.Ui;
import teseract.editor.ui.Ui.Pointer;

/**
 * What a picked keyframe of the camera has around it in the picture: two handles that bend its path, and three arrows that move it along one axis. {@link Bends} knows what a pulled handle changes, the core where the path
 * goes then. One pull is one step of the history.
 */
final class Grips {
	/** What can be taken: {@code axis} is 0 to 2 for an arrow, or -1 for a handle, which is the one towards the next keyframe if it {@code leaves}. {@code place} is where it is in the world, x and y where it is drawn, {@code tx} and {@code ty} where that place really is on the screen. */
	private record Grip(int axis, boolean leaves, Vec3 place, float x, float y, float tx, float ty) {}

	/** What the mouse holds: how it was then. {@code start} is how far along its axis the mouse was, {@code dx} and {@code dy} how far beside a handle. */
	private record Held(Grip grip, Track track, Key key, @Nullable Graph graph, float x, float y, float dx, float dy, double start) {}

	private static final Vec3[] AXES = {new Vec3(1, 0, 0), new Vec3(0, 1, 0), new Vec3(0, 0, 1)};
	private static final String[] NAMES = {"x", "y", "z"};
	private static final int[] COLORS = {RED_1000, rgb(0x4CD89B), BLUE_1000};
	/** In units of the screen: how long an arrow is, where it begins, and how short it may look before nobody could pull it. */
	private static final double LONG = 66, FREE = 16, SHORT = 26;
	/** A handle nearer than this to its keyframe is drawn so far away instead, or nobody could take it. */
	private static final double NEAR = 12, ASIDE = 30;

	private final GraphAsker asker = new GraphAsker();
	private final List<Grip> grips = new ArrayList<>();
	private @Nullable Track track;
	private @Nullable Key key;
	private @Nullable Graph graph;
	private @Nullable Held held;
	private boolean moves;
	private List<Desk.Put> last = List.of();

	boolean holds() {
		return held != null;
	}

	/** Gives up what the mouse holds. */
	void let(Studio studio) {
		held = null;
		moves = false;
		last = List.of();
		if (studio.desk() != null) {
			studio.desk().drag(null);
			studio.desk().frame();
		}
	}

	void clear() {
		grips.clear();
	}

	/** Where a grip is on the screen, or null: "in" and "out" for the handles, "x", "y" and "z" for the arrows. For tests. */
	float @Nullable [] where(String name) {
		for (Grip one : grips) if (name.equals(one.axis < 0 ? one.leaves ? "out" : "in" : NAMES[one.axis])) return new float[] {one.x, one.y};
		return null;
	}

	/** Whether the only picked keyframe has no handle on a side because its path is straight there or waits. */
	boolean isStraight(UUID id) {
		if (track == null || key == null || !key.id().equals(id) || track.keys().size() < 2) return false;
		int at = track.keys().indexOf(key);
		return at >= 0 && (at + 1 < track.keys().size() && !bends(at) || at > 0 && !bends(at - 1));
	}

	private boolean bends(int from) {
		if (track == null || from + 1 >= track.keys().size()) return false;
		Way way = track.keys().get(from).way();
		return way == Way.SMOOTH || way == Way.HERMITE;
	}

	/** Once in every frame, after the path and before the keyframes, which lie on top. */
	void draw(Ui ui, Studio studio, Scene scene, Eye eye) {
		grips.clear();
		track = null;
		key = null;
		// What a handle was measured against is gone. Seen here as well, because this comes before the mouse.
		if (held != null && held.grip.axis < 0) {
			Track there = scene.trackOf(held.key.id());
			if (there == null || !isAsTaken(held, there)) let(studio);
		}
		List<Picks.Picked> picked = studio.picks().in(scene).stream().filter(one -> one.track().kind() == Kind.CAMERA && studio.rows().isSeen(one.track()) && !studio.rows().isLocked(one.track().id())).toList();
		if (picked.isEmpty()) return;
		track = picked.getFirst().track();
		key = picked.getFirst().key();
		Vec3 at = place(key.value());
		if (eye.see(at.x, at.y, at.z) == null) return;
		if (held == null || held.grip.axis >= 0) arrows(ui, eye, at);
		if (picked.size() == 1) handles(ui, studio, eye, at);
	}

	private static Vec3 place(Value value) {
		return new Vec3(value.get(0), value.get(1), value.get(2));
	}

	private void arrows(Ui ui, Eye eye, Vec3 at) {
		float[] from = eye.see(at.x, at.y, at.z);
		if (from == null) return;
		ImDrawList d = ui.list();
		double block = ui.p(LONG) / eye.pixels(eye.ahead(at.x, at.y, at.z));
		for (int i = 0; i < AXES.length; i++) {
			Vec3 end = at.add(AXES[i].scale(block));
			float[] to = eye.see(end.x, end.y, end.z);
			if (to == null) continue;
			double wide = Math.hypot(to[0] - from[0], to[1] - from[1]);
			if (wide < ui.p(SHORT)) continue;
			boolean on = held != null ? held.grip.axis == i : i == over;
			float ux = (float) ((to[0] - from[0]) / wide), uy = (float) ((to[1] - from[1]) / wide), thick = ui.p(on ? 3 : 2), size = ui.p(on ? 7 : 6);
			float bx = from[0] + ux * ui.p(FREE), by = from[1] + uy * ui.p(FREE);
			d.addLine(bx, by, to[0], to[1], alpha(GRAY_25, 130), thick + ui.p(2));
			d.addLine(bx, by, to[0], to[1], COLORS[i], thick);
			d.addTriangleFilled(to[0] + ux * size, to[1] + uy * size, to[0] - uy * size * 0.7F, to[1] + ux * size * 0.7F, to[0] + uy * size * 0.7F, to[1] - ux * size * 0.7F, COLORS[i]);
			grips.add(new Grip(i, false, at, to[0], to[1], to[0], to[1]));
		}
	}

	private void handles(Ui ui, Studio studio, Eye eye, Vec3 at) {
		if (held != null && held.grip.axis >= 0) return;
		if (track == null || key == null || track.keys().size() < 2) return;
		int own = track.keys().indexOf(key);
		if (own < 0) return;
		if (held == null) graph = asker.ask(studio, track, track.keys().subList(Math.max(0, own - 1), Math.min(track.keys().size(), own + 2)), List.of(), List.of(), 8);
		if (graph == null) return;
		for (boolean leaves : new boolean[] {false, true}) {
			int beside = leaves ? own + 1 : own - 1;
			if (beside < 0 || beside >= track.keys().size()) continue;
			double[] now = Bends.handle(track, graph, key.id(), leaves);
			if (now == null) continue;
			now = current(now, leaves, own);
			handle(ui, eye, at, new Vec3(now[0], now[1], now[2]), leaves, track.keys().get(beside));
		}
	}

	/**
	 * Where a handle is now. A slope that somebody has chosen stands in the keyframe itself, also while a handle is pulled and in the moment after, when the core has not told of the new curve yet. Only one that the core chooses
	 * comes from its answer.
	 */
	private double[] current(double[] known, boolean leaves, int own) {
		if (track == null || key == null) return known;
		List<Key> keys = track.keys();
		Key start = now(keys.get(leaves ? own : own - 1)), mine = now(key);
		Value slope = start.way() != Way.HERMITE ? null : leaves ? mine.out() : mine.in();
		if (slope == null) return known;
		double reach = (leaves ? keys.get(own + 1).t() - key.t() : keys.get(own - 1).t() - key.t()) / 3;
		return new double[] {key.value().get(0) + slope.get(0) * reach, key.value().get(1) + slope.get(1) * reach, key.value().get(2) + slope.get(2) * reach};
	}

	/** This keyframe as the pull makes it. */
	private Key now(Key one) {
		if (held != null) for (Desk.Put put : last) if (one.id().equals(put.id())) return new Key(one.id(), put.t(), put.value(), put.way() == null ? one.way() : put.way(), put.in(), put.out(), put.ease());
		return one;
	}

	private void handle(Ui ui, Eye eye, Vec3 at, Vec3 place, boolean leaves, Key beside) {
		float[] from = eye.see(at.x, at.y, at.z), to = eye.see(place.x, place.y, place.z);
		if (from == null || to == null) return;
		float[] true_ = to;
		// While it is pulled it is where it is, also on the keyframe.
		boolean hollow = held == null && Math.hypot(to[0] - from[0], to[1] - from[1]) < ui.p(NEAR);
		if (hollow) {
			// It lies on the keyframe, for example at the beginning, where the camera sets out slowly.
			float[] next = eye.see(beside.value().get(0), beside.value().get(1), beside.value().get(2));
			double x = next == null ? leaves ? 1 : -1 : next[0] - from[0], y = next == null ? 0 : next[1] - from[1], far = Math.hypot(x, y);
			if (far < 1) {
				x = leaves ? 1 : -1;
				y = 0;
				far = 1;
			}
			if (next != null && far < ui.p(ASIDE + 18)) {
				// The keyframe there is so near that this would lie on it. Beside the path nothing is.
				// The way out goes to the upper side and the way in to the lower one, so that both can be taken.
				double nx = -y, ny = x;
				boolean up = ny < 0 || ny == 0 && nx > 0;
				x = up == leaves ? nx : -nx;
				y = up == leaves ? ny : -ny;
			}
			to = new float[] {(float) (from[0] + x / far * ui.p(ASIDE)), (float) (from[1] + y / far * ui.p(ASIDE))};
		}
		boolean on = held != null ? held.grip.axis < 0 && held.grip.leaves == leaves : over == (leaves ? OUT : IN);
		ImDrawList d = ui.list();
		d.addLine(from[0], from[1], to[0], to[1], alpha(GRAY_25, 130), ui.p(3.5));
		d.addLine(from[0], from[1], to[0], to[1], BLUE_1000, ui.p(1.5));
		float r = ui.p(on ? 6 : 5);
		d.addCircleFilled(to[0], to[1], r + ui.p(1.5), GRAY_25);
		// Not like a keyframe: a ring, with a white point in it where the handle really is.
		d.addCircle(to[0], to[1], r, on ? WHITE : BLUE_1100, 0, ui.p(2));
		if (!hollow) d.addCircleFilled(to[0], to[1], ui.p(2), WHITE);
		grips.add(new Grip(-1, leaves, place, to[0], to[1], true_[0], true_[1]));
	}

	// ---- the mouse

	private static final int NONE = -1, IN = -2, OUT = -3;
	/** What is under the mouse: the number of an axis, or one of the above. */
	private int over = NONE;

	boolean isOver() {
		return over != NONE;
	}

	void leave() {
		over = NONE;
	}

	/** Whether a handle is under the mouse, and nearer to it than {@code key}, which is how far away the nearest keyframe is. The arrows come after both. */
	boolean overHandle(Ui ui, double key) {
		over = NONE;
		double least = Math.min(ui.p(10), key);
		for (Grip one : grips) {
			double far = Math.hypot(one.x - ui.mouseX(), one.y - ui.mouseY());
			if (one.axis >= 0 || far > least) continue;
			least = far;
			over = one.leaves ? OUT : IN;
		}
		if (over != NONE) ui.tip(say("path.handle.tip"));
		return over != NONE;
	}

	boolean overArrow(Ui ui, float @Nullable [] from) {
		if (from == null) return false;
		double least = ui.p(7);
		for (Grip one : grips) {
			if (one.axis < 0) continue;
			double dx = one.x - from[0], dy = one.y - from[1], wide = Math.hypot(dx, dy), along = ((ui.mouseX() - from[0]) * dx + (ui.mouseY() - from[1]) * dy) / wide, aside = Math.abs((ui.mouseX() - from[0]) * dy - (ui.mouseY() - from[1]) * dx) / wide;
			if (along < ui.p(FREE) || along > wide + ui.p(9) || aside > least) continue;
			least = aside;
			over = one.axis;
		}
		if (over >= 0) ui.tip(say("path.arrow.tip", NAMES[over]));
		return over >= 0;
	}

	@Nullable UUID key() {
		return key == null ? null : key.id();
	}

	/** Takes what is under the mouse. */
	void press(Ui ui, Eye eye) {
		if (track == null || key == null) return;
		for (Grip one : grips) {
			if (over != (one.axis >= 0 ? one.axis : one.leaves ? OUT : IN)) continue;
			// Until the core has told of the curve as it is now, a pull would begin from an old one.
			if (one.axis < 0 && !asker.isUpToDate()) return;
			double start = one.axis < 0 ? 0 : along(eye, one, ui.mouseX(), ui.mouseY());
			if (Double.isNaN(start)) return;
			held = new Held(one, track, key, graph, ui.mouseX(), ui.mouseY(), one.tx - ui.mouseX(), one.ty - ui.mouseY(), start);
			moves = false;
			last = List.of();
			return;
		}
	}

	/** Farther than so many times its distance from the eye nothing is moved by one pull. */
	private static final double FARTHEST = 6;

	/**
	 * How far along its axis from the keyframe the place is that lies nearest to what the mouse points at. NaN if there is none that anybody could mean: if one looks along the axis, or if the mouse is at or beyond the point where
	 * the axis vanishes in the distance. There a hair's breadth is a hundred blocks, and behind it all is turned round.
	 */
	private static double along(Eye eye, Grip grip, float x, float y) {
		Vec3 axis = AXES[grip.axis], way = eye.through(x, y), from = grip.place.subtract(eye.at());
		double both = axis.dot(way), rest = 1 - both * both;
		if (rest < 1e-4) return Double.NaN;
		double along = (both * way.dot(from) - axis.dot(from)) / rest, ahead = (way.dot(from) - both * axis.dot(from)) / rest;
		return ahead <= 0 || Math.abs(along) > FARTHEST * from.length() ? Double.NaN : along;
	}

	/** In every frame while something is held. */
	void pull(Ui ui, Studio studio, Eye eye) {
		Held now = held;
		Desk desk = studio.desk();
		if (now == null || desk == null || studio.view() != Studio.View.FREE) {
			let(studio);
			return;
		}
		boolean holds = ImGui.isMouseDown(0);
		ui.pointer(Pointer.HAND);
		if (!moves && Math.hypot(ui.mouseX() - now.x, ui.mouseY() - now.y) >= ui.p(3)) moves = true;
		if (moves) {
			desk.drag(null);
			Scene scene = desk.scene();
			Track there = scene == null ? null : scene.trackOf(now.key.id());
			if (there == null || !isAsTaken(now, there)) {
				let(studio);
				return;
			}
			if (now.grip.axis < 0) bend(ui, now, eye);
			else shift(ui, studio, scene, now, eye);
		}
		List<Desk.Put> all = last;
		if (!holds) {
			let(studio);
			if (!all.isEmpty()) desk.put(all).exceptionally(_ -> List.of());
			return;
		}
		if (all.isEmpty()) return;
		if (now.grip.axis < 0) desk.pull(all);
		else desk.hold(all);
	}

	/** Whether nobody else, such as an AI, has changed or removed it meanwhile. A handle also changes the keyframes beside it, and must not bring back old ones. */
	private static boolean isAsTaken(Held now, Track there) {
		return now.grip.axis < 0 ? around(there, now.key).equals(around(now.track, now.key)) : now.key.equals(there.key(now.key.id()));
	}

	/** A keyframe with those before and after it. */
	private static List<Key> around(Track track, Key key) {
		for (int i = 0; i < track.keys().size(); i++) if (track.keys().get(i).id().equals(key.id())) return track.keys().subList(Math.max(0, i - 1), Math.min(track.keys().size(), i + 2));
		return List.of();
	}

	private void bend(Ui ui, Held now, Eye eye) {
		Vec3 to = eye.beside(ui.mouseX() + now.dx, ui.mouseY() + now.dy, now.grip.place);
		if (to == null || now.graph == null) return;
		// Measured against how it was when it was taken, not against what the pull has made of it.
		last = Bends.pulled(now.track, now.graph, now.key.id(), now.grip.leaves, to.x, to.y, to.z, ui.alt).stream().filter(one -> !one.equals(now.track.key(one.id()))).map(one -> Desk.Put.change(now.track, one)).toList();
	}

	private void shift(Ui ui, Studio studio, Scene scene, Held now, Eye eye) {
		double far = along(eye, now.grip, ui.mouseX(), ui.mouseY()) - now.start;
		if (Double.isNaN(far)) return;
		last = PictureView.moved(studio, scene, AXES[now.grip.axis].scale(far));
		PictureView.label(ui, ui.mouseX() + ui.p(16), ui.mouseY() - ui.p(16), NAMES[now.grip.axis] + " " + (far < 0 ? "−" : "+") + Times.number(Math.abs(far), 2));
	}
}
