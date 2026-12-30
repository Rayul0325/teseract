package teseract.editor;

import static teseract.editor.Say.say;
import static teseract.editor.ui.Theme.*;

import imgui.ImDrawList;
import imgui.ImGui;
import java.util.List;
import org.jspecify.annotations.Nullable;
import teseract.editor.model.Field;
import teseract.editor.model.Graph;
import teseract.editor.model.Graph.Side;
import teseract.editor.model.Graph.Stretch;
import teseract.editor.model.Grip;
import teseract.editor.model.Kind;
import teseract.editor.model.Picks;
import teseract.editor.model.Scene.Key;
import teseract.editor.model.Scene.Track;
import teseract.editor.model.Times;
import teseract.editor.ui.Ui;
import teseract.editor.ui.Ui.Font;

/**
 * How the picked keyframes are joined: ready-made shapes, and a graph with handles to pull. The graph shows the speed of a camera along its path, or one value, and says which.
 *
 * <p>Every curve and every number of it comes from the core, also while a handle is dragged: then the core is asked how it would be. Here only the mouse is turned into a slope, a speed or
 * a length.
 */
final class CurveView {
	/** In how many parts the core cuts each stretch. */
	private static final int STEPS = 72;
	/** Where there is a path: whether its speed is shown, or a number of the value. */
	private boolean speeds = true;
	/** Which number of the value. */
	private int number;
	private final Grip grip = new Grip();
	private final Handles handles = new Handles();
	private final GraphAsker asker = new GraphAsker();
	private double low, high;

	/** Draws everything about the way between keyframes and answers where it ends. */
	float draw(Ui ui, Studio studio, List<Picks.Picked> picked, float x, float y, float w) {
		Track track = picked.getFirst().track();
		if (track.kind() == Kind.TIMELAPSE) return y;
		List<Key> run = run(track, picked);
		if (run.size() < 2) return y;
		boolean path = Handles.hasPath(track.kind());
		List<Field> fields = track.kind().fields;
		number = Math.min(number, fields.size() - 1);
		if (!grip.goesOn(ImGui.getFrameCount(), track.id(), run.stream().map(Key::id).toList(), path && speeds, number, picked.size())) handles.forget();
		// Also the stretches beside it: a handle at the end of what is shown goes on in line on the other side.
		List<Key> all = track.keys();
		int first = all.indexOf(run.getFirst()), last = all.indexOf(run.getLast());
		Graph whole = asker.ask(studio, track, all.subList(Math.max(0, first - 1), Math.min(all.size(), last + 2)), picked.stream().filter(one -> one.track() == track).map(one -> one.key().id()).toList(), handles.changes(), STEPS);
		Graph now = whole == null ? null : whole.between(run.getFirst().id(), run.getLast().id());

		ui.text(Font.SMALL, x, y + ui.p(12), DETAIL, say(path ? "shape.path" : "shape"));
		y = handles.shapes(ui, studio, picked, now, x, y + ui.p(26), w, 2) + ui.p(6);
		if (path) {
			handles.oneSpeed(ui, studio, picked, x, y, w);
			y += ui.p(34);
		}
		y += ui.p(6);
		if (path) {
			int clicked = ui.segments("curve", x, y, w, ui.p(28), speeds ? 0 : 1, new String[] {say("curve.speed"), say("curve.value")}, new String[] {say("curve.speed.tip"), say("curve.value.tip")}, true);
			if (clicked >= 0) speeds = clicked == 0;
			y += ui.p(34);
		}
		boolean speed = path && speeds;
		if (!speed && fields.size() > 1) {
			int clicked = ui.segments("curvefield", x, y, w, ui.p(26), number, fields.stream().map(one -> Say.field(track.kind(), one, Handles.turns(track))).toArray(String[]::new));
			if (clicked >= 0) number = clicked;
			y += ui.p(32);
		}
		y = graph(ui, studio, track, run, own(run, picked), whole, now, speed ? null : fields.get(number), x, y, w);
		handles.show(studio, track);
		return y;
	}

	/** The picked keyframes that follow each other from the first one on. A single one is shown between its neighbours: how the camera arrives at it and how it leaves. */
	private static List<Key> run(Track track, List<Picks.Picked> picked) {
		List<Key> all = track.keys();
		int first = all.indexOf(picked.getFirst().key()), last = first;
		for (int i = 1; i < picked.size() && last + 1 < all.size() && picked.get(i).key() == all.get(last + 1); i++) last++;
		if (first < 0) return List.of();
		return first < last ? all.subList(first, last + 1) : all.subList(Math.max(0, first - 1), Math.min(all.size(), last + 2));
	}

	/** Where in the run the only picked keyframe is, or -1 if there are more. */
	private static int own(List<Key> run, List<Picks.Picked> picked) {
		return picked.size() > 1 && run.contains(picked.get(1).key()) ? -1 : run.indexOf(picked.getFirst().key());
	}

	// ---- the graph

	/** {@code own} is the place of the only picked keyframe, or -1. {@code field} is null for the speed along the path. */
	private float graph(Ui ui, Studio studio, Track track, List<Key> run, int own, @Nullable Graph whole, @Nullable Graph now, @Nullable Field field, float x, float y, float w) {
		boolean speed = field == null, world = track.kind() == Kind.SPEED;
		int number = field == null ? -1 : track.kind().fields.indexOf(field);
		boolean degrees = now != null && now.stretches().stream().filter(Stretch::hasSpeed).findFirst().map(Stretch::degrees).orElse(false);
		String unit = speed ? say(degrees ? "unit.degrees_per_second" : "unit.blocks_per_second") : Handles.unit(field), name = field == null ? "" : Say.field(track.kind(), field, Handles.turns(track));
		String title = speed ? say("curve.title.speed", unit) : world ? say("curve.title.world") : unit.isEmpty() ? say("curve.title.value", name) : say("curve.title.value.unit", name, unit);
		ui.text(Font.SMALL, x, y + ui.p(8), TEXT, ui.fit(Font.SMALL, title, w));
		y = ui.paragraph(Font.SMALL, x, y + ui.p(18), w, DETAIL, say(speed ? "curve.about.speed" : world ? "curve.about.world" : Handles.hasPath(track.kind()) ? "curve.about.path" : "curve.about.value")) + ui.p(6);

		float h = ui.p(150), pad = ui.p(12), x0 = x + pad, wide = w - 2 * pad, top = y + ui.p(22), tall = h - ui.p(36);
		ui.rect(x, y, w, h, GRAY_25, RADIUS);
		ui.frame(x, y, w, h, GRAY_300, RADIUS);
		boolean still = now != null && speed && now.stretches().stream().noneMatch(Stretch::hasSpeed);
		if (whole == null || now == null || still) {
			ui.textCentered(Font.SMALL, x, w, y + h / 2, DETAIL, ui.fit(Font.SMALL, say(still ? "curve.still" : "curve.wait"), w - pad));
			return y + h + ui.p(8);
		}
		List<Stretch> all = now.stretches();
		double begins = all.getFirst().begins(), seconds = all.getLast().begins() + all.getLast().seconds() - begins;
		// While a handle is held the view stays, or it would run away from the mouse.
		if (!handles.isHeld()) scale(all, field, number);
		Handles.Scale scale = new Handles.Scale(low, high, top, tall);
		ImDrawList d = ui.list();
		d.pushClipRect(x + 1, y + 1, x + w - 1, y + h - 1, true);
				if (low <= 0 && high >= 0) ui.across(x, Math.round(scale.y(0)), w, GRAY_200);
		if (world) ui.across(x, Math.round(scale.y(1)), w, GRAY_100);
		for (Stretch one : all.subList(1, all.size())) ui.down((float) (x0 + (one.begins() - begins) / seconds * wide), y, h, GRAY_100);
		double t = studio.clock().time();
		if (t >= begins && t <= begins + seconds) ui.down((float) (x0 + (t - begins) / seconds * wide), y, h, alpha(BLUE_900, 150));
		int color = rgb(track.color());
		// What else the camera does, each in its own scale: pulled sideways, a handle changes when all of it happens.
		if (!speed && Handles.hasPath(track.kind())) for (int other = 0; other < track.kind().fields.size(); other++) if (other != number) faint(d, all, other, x0, wide, top, tall, begins, seconds, handles.isSideways() ? GRAY_600 : GRAY_400, ui.p(1));
		for (Stretch one : all) {
			if (speed && !one.hasSpeed()) continue;
			d.pathClear();
			for (Graph.Point point : one.points()) d.pathLineTo((float) (x0 + (point.t() - begins) / seconds * wide), scale.y(speed ? point.speed() : point.values()[number]));
			d.pathStroke(color, 0, ui.p(2));
		}
		d.popClipRect();
		String most = Handles.shown(high, field), least = Handles.shown(low, field);
		ui.text(Font.SMALL, x + ui.p(6), y + ui.p(10), DETAIL, most);
		if (least.equals(most)) least = "";
		ui.text(Font.SMALL, x + ui.p(6), y + h - ui.p(8), DETAIL, least);

		for (int i = 0; i < all.size(); i++) {
			Stretch one = all.get(i);
			float from = (float) (x0 + (one.begins() - begins) / seconds * wide), length = (float) (one.seconds() / seconds * wide);
			if (one.leaves() == null || one.arrives() == null || speed && !one.hasSpeed()) continue;
			for (boolean leaves : new boolean[] {true, false}) handles.draw(ui, studio, track, run, whole, one, new Handles.Handle(i, leaves), name(i, leaves, own), field, number, from, length, scale);
		}
		for (int i = 0; i < run.size(); i++) {
			Stretch one = all.get(Math.min(i, all.size() - 1));
			Graph.Point point = i < all.size() ? one.points().getFirst() : one.points().getLast();
			if (speed && !one.hasSpeed()) continue;
			Shapes.key(d, run.get(i).way(), (float) (x0 + (point.t() - begins) / seconds * wide), scale.y(speed ? point.speed() : point.values()[number]), ui.p(i == own ? 5.5 : 4.5), i == own ? WHITE : own < 0 ? GRAY_800 : GRAY_700, 0);
		}
		y += h;
		// The time, so that nobody has to guess what goes to the right.
		ui.text(Font.SMALL, x, y + ui.p(10), DETAIL, say("seconds", Times.number(begins, 2)));
		ui.textCentered(Font.SMALL, x, w, y + ui.p(10), DETAIL, say("curve.time"));
		ui.textRight(Font.SMALL, x + w, y + ui.p(10), DETAIL, say("seconds", Times.number(begins + seconds, 2)));
		y += ui.p(24);
		// The same as numbers: of the picked keyframe, or of both ends of the move.
		Handles.Handle leaves = new Handles.Handle(own < 0 ? 0 : own, true), arrives = new Handles.Handle(own < 0 ? all.size() - 1 : own - 1, false);
		float half = (w - ui.p(8)) / 2;
		boolean any = false;
		for (Handles.Handle one : own < 0 ? List.of(leaves, arrives) : List.of(arrives, leaves)) {
			if (one.stretch() < 0 || one.stretch() >= all.size()) continue;
			Stretch its = all.get(one.stretch());
			if (its.leaves() == null || its.arrives() == null || speed && !its.hasSpeed()) continue;
			float at = one.leaves() == own < 0 ? x : x + half + ui.p(8);
			steep(ui, studio, track, whole, its, one, field, number, at, y, half);
			length(ui, studio, track, whole, its, one, at, y + ui.p(34), half);
			any = true;
		}
		return any ? y + ui.p(72) : y;
	}

	/** How a test finds a handle: 1 is the way out of the picked keyframe and 2 the way in, others count on. Of several keyframes they count from the left. */
	private static String name(int stretch, boolean leaves, int own) {
		if (own < 0) return "handle" + (2 * stretch + (leaves ? 1 : 2));
		if (leaves ? stretch == own : stretch == own - 1) return leaves ? "handle1" : "handle2";
		return leaves ? "handle3" : "handle4";
	}

	/** Another number of the same keyframes, thin and as high as the graph. */
	private static void faint(ImDrawList d, List<Stretch> all, int number, float x0, float wide, float top, float tall, double begins, double seconds, int color, float thick) {
		double least = Double.POSITIVE_INFINITY, most = Double.NEGATIVE_INFINITY;
		for (Stretch one : all) for (Graph.Point point : one.points()) {
			least = Math.min(least, point.values()[number]);
			most = Math.max(most, point.values()[number]);
		}
		if (most - least < 1e-3) return;
		d.pathClear();
		for (Stretch one : all) for (Graph.Point point : one.points()) d.pathLineTo((float) (x0 + (point.t() - begins) / seconds * wide), (float) (top + (most - point.values()[number]) / (most - least) * tall));
		d.pathStroke(color, 0, thick);
	}

	/** Everything fits, the handles too. A speed is measured from 0. */
	private void scale(List<Stretch> all, @Nullable Field field, int number) {
		low = field == null ? 0 : Double.POSITIVE_INFINITY;
		high = field == null ? 0 : Double.NEGATIVE_INFINITY;
		for (Stretch one : all) {
			for (Graph.Point point : one.points()) fits(field == null ? point.speed() : point.values()[number]);
			for (boolean leaves : new boolean[] {true, false}) {
				Side side = leaves ? one.leaves() : one.arrives();
				if (side != null) fits(Handles.at(one, side, leaves, field, number));
			}
			if (field == null) fits(one.average() * 1.5);
		}
		double least = field == null ? 0.1 : field.pull() * 20, spare = Math.max(high - low, least) * 0.08;
		if (high - low < least) {
			double middle = (low + high) / 2;
			low = field == null ? 0 : middle - least / 2;
			high = field == null ? least : middle + least / 2;
		}
		high += spare;
		if (field != null) low -= spare;
		// A speed of the world below 0 does not exist.
		if (field != null && field.shape() == Field.Shape.TIMES) low = 0;
	}

	private void fits(double value) {
		if (Double.isNaN(value)) return;
		low = Math.min(low, value);
		high = Math.max(high, value);
	}

	private void steep(Ui ui, Studio studio, Track track, Graph graph, Stretch one, Handles.Handle which, @Nullable Field field, int number, float x, float y, float w) {
		boolean leaves = which.leaves();
		Side side = leaves ? one.leaves() : one.arrives();
		if (side == null) return;
		double value = field == null ? side.pace() * one.average() : side.slopes()[number], pull = field == null ? Math.max(one.average() / 100, 1e-3) : field.pull();
		var change = ui.number("slope" + (leaves ? 1 : 2), x, y, w, ui.p(28), say(leaves ? "curve.leaves" : "curve.arrives"), value, Times.number(value, 2), (from, pixels) -> field == null ? Math.max(0, from + pixels * pull) : Handles.round(from + pixels * pull), Times::parseNumber);
		ui.tip(say(field == null ? "curve.pace.tip" : "curve.tip"));
		if (change == null) return;
		double steep = field == null ? Math.min(1000, Handles.round(Math.max(0, change.value()) / one.average())) : change.value();
		number(studio, track, change.phase(), handles.changed(track, graph, one, which, field, number, steep, null, ui.alt));
	}

	private void length(Ui ui, Studio studio, Track track, Graph graph, Stretch one, Handles.Handle which, float x, float y, float w) {
		boolean leaves = which.leaves();
		Side side = leaves ? one.leaves() : one.arrives();
		if (side == null) return;
		var change = ui.number("reach" + (leaves ? 1 : 2), x, y, w, ui.p(28), say("curve.length"), side.reach() * 100, Times.number(side.reach() * 100, 0) + "%", (from, pixels) -> Math.clamp(Math.rint(from + pixels / 2), 100 * Handles.SHORTEST, 100 * Handles.LONGEST),
				text -> Times.parseNumber(text.replace("%", "")));
		ui.tip(say("curve.length.tip"));
		if (change == null) return;
		double reach = Math.clamp(change.value() / 100, Handles.SHORTEST, Handles.LONGEST);
		// Any number of the value will do: only the length is another one.
		boolean path = Handles.hasPath(track.kind());
		number(studio, track, change.phase(), handles.changed(track, graph, one, which, path ? null : track.kind().fields.getFirst(), 0, null, reach, ui.alt));
	}

	private void number(Studio studio, Track track, Ui.Phase phase, List<Key> now) {
		switch (phase) {
			case DRAGS -> handles.changes(now);
			case DONE -> {
				handles.forget();
				Handles.put(studio, track, now);
			}
			case DROPPED -> handles.forget();
		}
	}

}
