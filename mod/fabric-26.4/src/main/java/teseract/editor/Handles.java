package teseract.editor;

import static teseract.editor.Say.say;
import static teseract.editor.ui.Theme.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import teseract.editor.model.Bends;
import teseract.editor.model.Desk;
import teseract.editor.model.Ease;
import teseract.editor.model.Field;
import teseract.editor.model.Graph;
import teseract.editor.model.Graph.Side;
import teseract.editor.model.Graph.Stretch;
import teseract.editor.model.Kind;
import teseract.editor.model.Picks;
import teseract.editor.model.Scene.Key;
import teseract.editor.model.Scene.Track;
import teseract.editor.model.Times;
import teseract.editor.model.Way;
import teseract.editor.ui.Ui;
import teseract.editor.ui.Ui.Font;
import teseract.editor.ui.Ui.Look;

/**
 * What the small and the large graph have in common: the handles that shape a curve, what pulling one of them means, and the ready-made shapes. Nothing is calculated here but where the mouse is, as a
 * slope, a speed or a length. What becomes of it is asked of the core.
 */
final class Handles {
	/** As far as handles can be pulled here. Two that both go all the way would make one moment endlessly fast. */
	static final double SHORTEST = 0.02, LONGEST = 0.95;

	/** One handle: which stretch, and which end of it. */
	record Handle(int stretch, boolean leaves) {}

	/** The values that are seen, and where the highest is and how far below it the lowest, in pixels. */
	record Scale(double low, double high, float top, float tall) {
		float y(double value) {
			return (float) (top + (high - value) / (high - low) * tall);
		}

		double at(float y) {
			return high - (y - top) / tall * (high - low);
		}
	}

	private @Nullable Handle held;
	/** Where it was taken, and whether the mouse has gone sideways or up and down since. */
	private float heldX, heldY;
	private boolean sideways, upright;
	/** The keyframes as they would be. */
	private List<Key> changes = List.of();
	/** The curves as they were before anything was pulled. */
	private @Nullable Graph base;

	boolean isHeld() {
		return held != null;
	}

	/** Whether the one that is held goes sideways, so that the time of everything changes. */
	boolean isSideways() {
		return held != null && sideways;
	}

	/** The keyframes as they would be if the mouse let go now. */
	List<Key> changes() {
		return changes;
	}

	void changes(List<Key> now) {
		changes = now;
	}

	void forget() {
		base = null;
		held = null;
		changes = List.of();
	}


	/** Draws one handle and lets it be pulled. {@code from} is where its stretch begins on the screen, and {@code length} how long it is there. */
	void draw(Ui ui, Studio studio, Track track, List<Key> run, Graph graph, Stretch one, Handle which, String name, @Nullable Field field, int number, float from, float length, Scale scale) {
		boolean leaves = which.leaves;
		float kx = leaves ? from : from + length, top = scale.top, tall = scale.tall;
		Side side = leaves ? one.leaves() : one.arrives();
		if (side == null) return;
		float r = ui.p(5), hitting = ui.p(9);
		double value = (leaves ? one.points().getFirst() : one.points().getLast()).values()[Math.max(0, number)];
		float ky = scale.y(field == null ? side.pace() * one.average() : value);
		float hx = kx + (float) (side.reach() * length) * (leaves ? 1 : -1), hy = scale.y(at(one, side, leaves, field, number));
		boolean mine = which.equals(held);
		if (mine) {
			// The handle is where the mouse is, and the curve follows as soon as the core has answered.
			if (sideways) hx = Math.clamp(ui.mouseX(), from + (float) (leaves ? SHORTEST : 1 - LONGEST) * length, from + (float) (leaves ? LONGEST : 1 - SHORTEST) * length);
			if (upright) hy = ui.mouseY();
		}
		hy = Math.clamp(hy, top - ui.p(12), top + tall + ui.p(6));
		boolean chosen = chosen(run, which, field);
		ui.list().addLine(kx, field == null ? hy : ky, hx, hy, GRAY_600, Math.max(1, ui.p(1)));
		if (chosen || mine) ui.list().addCircleFilled(hx, hy, r, mine ? WHITE : BLUE_900);
		else {
			ui.list().addCircleFilled(hx, hy, r, GRAY_25);
			ui.list().addCircle(hx, hy, r, GRAY_700, 0, Math.max(1, ui.p(1.5)));
		}
		ui.hit(name, hx - hitting, hy - hitting, 2 * hitting, 2 * hitting);
		if (ui.hovered || ui.held) ui.pointer(Ui.Pointer.HAND);
		if (ui.grabbed()) {
			if (!mine) {
				held = which;
				heldX = ui.mouseX();
				heldY = ui.mouseY();
				sideways = upright = false;
			}
			sideways |= Math.abs(ui.mouseX() - heldX) > ui.p(3);
			upright |= Math.abs(ui.mouseY() - heldY) > ui.p(3);
			if (!sideways && !upright) return;
			double reach = sideways ? round(Math.clamp((ui.mouseX() - kx) / length * (leaves ? 1 : -1), SHORTEST, LONGEST)) : side.reach();
			double height = scale.at(ui.mouseY());
			Double steep = null;
			if (field == null) {
				// Close to a standstill or to an even speed means just that.
				double near = ui.p(4) / tall * (scale.high - scale.low);
				if (upright) steep = Math.abs(height) < near || height < 0 ? 0 : Math.abs(height - one.average()) < near ? 1 : round(height / one.average());
			} else if (upright || sideways && !hasPath(track.kind())) {
				double further = upright ? (height - value) * (leaves ? 1 : -1) : side.slopes()[number] * side.reach() * one.seconds();
				steep = ui.shift || upright && Math.abs(ui.mouseY() - ky) < ui.p(4) ? 0 : round(further / (reach * one.seconds()));
			}
			// Pulled only sideways, the slope stays, and with it the other side.
			changes = changed(track, graph, one, which, field, number, steep, sideways ? reach : null, ui.alt || !upright);
		} else if (mine) {
			List<Key> done = changes;
			boolean dropped = ui.isDropped();
			forget();
			if (!dropped) put(studio, track, done);
		}
	}

	/** The height of the end of a handle. */
	static double at(Stretch one, Side side, boolean leaves, @Nullable Field field, int number) {
		if (field == null) return side.pace() * one.average();
		double value = (leaves ? one.points().getFirst() : one.points().getLast()).values()[number], further = side.slopes()[number] * side.reach() * one.seconds();
		return leaves ? value + further : value - further;
	}

	/** Whether somebody has chosen how this end is, so that the handle is drawn full. */
	static boolean chosen(List<Key> run, Handle which, @Nullable Field field) {
		Key from = run.get(which.stretch), to = run.get(which.stretch + 1);
		Ease ease = which.leaves ? from.ease() : to.ease();
		if (field == null) return (which.leaves ? ease.paceOut() : ease.paceIn()) != null || (which.leaves ? ease.reachOut() : ease.reachIn()) != null;
		return from.way() == Way.HERMITE && (which.leaves ? from.out() : to.in()) != null;
	}

	static double round(double number) {
		return Math.rint(number * 1000) / 1000;
	}

	/**
	 * The keyframes with another slope or speed ({@code steep}) or another reach at one end of a stretch. A slope is the same on both sides of the keyframe, unless {@code alone}. {@code graph} has to
	 * reach to the keyframes beside. It is kept as it was before the first change, until {@link #forget}: the answers after that are already bent.
	 */
	List<Key> changed(Track track, Graph graph, Stretch one, Handle which, @Nullable Field field, int number, @Nullable Double steep, @Nullable Double reach, boolean alone) {
		if (base == null) base = graph;
		boolean leaves = which.leaves;
		UUID own = leaves ? one.from() : one.to();
		Map<UUID, Key> keys = new LinkedHashMap<>();
		for (UUID id : List.of(one.from(), one.to())) keys.put(id, java.util.Objects.requireNonNull(track.key(id)));
		// Along a path a reach is no bend.
		if (field != null && (steep != null || !hasPath(track.kind()))) {
			double[] slopes = new double[java.util.Objects.requireNonNull(leaves ? one.leaves() : one.arrives()).slopes().length];
			java.util.Arrays.fill(slopes, Double.NaN);
			if (steep != null) slopes[number] = steep;
			for (Key key : Bends.bent(track, base, own, leaves, slopes, alone || steep == null)) keys.put(key.id(), key);
		}
		Key key = keys.get(own);
		if (field == null && steep != null) key = key.with(key.ease().pace(leaves, steep));
		if (reach != null) key = key.with(key.ease().reach(leaves, reach));
		keys.put(own, key);
		return List.copyOf(keys.values());
	}

	static void put(Studio studio, Track track, List<Key> changed) {
		List<Desk.Put> all = puts(track, changed);
		if (studio.desk() != null && !all.isEmpty()) studio.desk().put(all).exceptionally(_ -> List.of());
	}

	/** The picture goes along with what is pulled, also before the mouse lets go. */
	void show(Studio studio, Track track) {
		if (studio.desk() != null && !changes.isEmpty()) studio.desk().pull(puts(track, changes));
	}

	private static List<Desk.Put> puts(Track track, List<Key> changed) {
		return changed.stream().filter(one -> !one.equals(track.key(one.id()))).map(one -> Desk.Put.change(track, one)).toList();
	}

	// ---- what a graph is about

	static boolean hasPath(Kind kind) {
		return kind == Kind.CAMERA || kind == Kind.TRACK_ENTITY;
	}

	static boolean turns(Track track) {
		return track.settings().get("follow_rotation") == null || track.settings().get("follow_rotation").getAsBoolean();
	}

	static String unit(Field field) {
		return switch (field.name()) {
			case "x", "y", "z", "offset_right", "offset_up", "offset_forward", "radius", "height", "fog_start", "fog_end" -> say("curve.blocks");
			default -> field.shape() == Field.Shape.DEGREES ? "°" : "";
		};
	}

	static String shown(double value, @Nullable Field field) {
		return field == null ? Times.number(value, 1) : field.show(value);
	}

	// ---- ready-made shapes

	/** Buttons for the shapes, as many beside each other as {@code columns}. {@code picked} can be empty: then none can be used. Answers where they end. */
	float shapes(Ui ui, Studio studio, List<Picks.Picked> picked, @Nullable Graph now, float x, float y, float w, int columns) {
		float each = (w - ui.p(4)) / columns, row = ui.p(30);
		Ease.Shape[] all = Ease.Shape.values();
		int rows = (all.length + columns - 1) / columns;
		ui.rect(x, y, w, rows * row + ui.p(4), GRAY_25, RADIUS);
		ui.frame(x, y, w, rows * row + ui.p(4), GRAY_200, RADIUS);
		// The core names one shape. A keyframe can be reached with Ease Out and hold from there on.
		boolean hold = Picks.hold(picked);
		for (Ease.Shape shape : all) {
			int at = shape.ordinal();
			float bx = x + ui.p(2) + at % columns * each, by = y + ui.p(2) + at / columns * row;
			boolean on = now != null && now.shape() == shape || hold && shape == Ease.Shape.SUDDEN, can = can(picked, shape);
			if (ui.button("shape" + shape, bx, by, each, row, "", on ? Look.PICKED : Look.FAINT, can) && !on && studio.desk() != null) {
				forget();
				studio.desk().ease(picked.stream().map(one -> one.key().id()).toList(), shape);
			}
			ui.tip(say("shape." + shape.key() + ".tip"));
			int ink = !can ? GRAY_500 : on ? INK : DETAIL;
			Shapes.ease(ui.list(), shape, bx + ui.p(10), by + row / 2 - ui.p(7), ui.p(18), ui.p(14), ink, ui.p(1.5));
			ui.text(Font.SMALL, bx + ui.p(35), by + row / 2, ink, ui.fit(Font.SMALL, say("shape." + shape.key()), each - ui.p(39)));
		}
		return y + rows * row + ui.p(4);
	}

	/** Nothing stops at the first keyframe of a track, and nothing starts at the last one. */
	private static boolean can(List<Picks.Picked> picked, Ease.Shape shape) {
		if (picked.size() != 1) return !picked.isEmpty();
		Picks.Picked only = picked.getFirst();
		return switch (shape) {
			case GENTLE_START -> only.track().after(only.key()) != null;
			case GENTLE_STOP -> only.track().before(only.key()) != null;
			default -> true;
		};
	}

	/** One speed for all of what is picked. It is a thing of its own, because keyframes move for it. */
	void oneSpeed(Ui ui, Studio studio, List<Picks.Picked> picked, float x, float y, float w) {
		Track track = picked.isEmpty() ? null : picked.getFirst().track();
		boolean can = track != null && hasPath(track.kind()) && picked.size() > 2 && picked.stream().allMatch(one -> one.track() == track) && track.keys().indexOf(picked.getLast().key()) - track.keys().indexOf(picked.getFirst().key()) == picked.size() - 1;
		if (ui.button("onespeed", x, y, w, ui.p(28), say("shape.one_speed"), Look.PLAIN, can) && studio.desk() != null) {
			forget();
			studio.desk().oneSpeed(picked.stream().map(one -> one.key().id()).toList());
		}
		ui.tip(say(can ? "shape.one_speed.tip" : "shape.one_speed.needs"));
	}
}
