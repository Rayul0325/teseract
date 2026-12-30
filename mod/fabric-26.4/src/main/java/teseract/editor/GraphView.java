package teseract.editor;

import static teseract.editor.Say.say;
import static teseract.editor.ui.Theme.*;

import imgui.ImDrawList;
import imgui.ImGui;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import teseract.editor.model.Axis;
import teseract.editor.model.Desk;
import teseract.editor.model.Field;
import teseract.editor.model.Graph;
import teseract.editor.model.Graph.Stretch;
import teseract.editor.model.Kind;
import teseract.editor.model.Picks;
import teseract.editor.model.Scene;
import teseract.editor.model.Scene.Key;
import teseract.editor.model.Scene.Track;
import teseract.editor.model.Times;
import teseract.editor.ui.Ui;
import teseract.editor.ui.Ui.Font;
import teseract.editor.ui.Ui.Look;
import teseract.editor.ui.Ui.Pointer;
import teseract.editor.ui.Ui.Sign;

/**
 * The large graph: one track in the place of the rows of the timeline, below the same ruler. All of its stretches stand in a row, with handles on every keyframe. It shows the speed of a camera along
 * its path, or its values, each in its own color and its own scale; one of them is worked on.
 *
 * <p>The timeline keeps the ruler, the playhead and the zoom. Everything here lies in the two boxes that it gives: {@code side} beside the ruler and {@code plot} below it.
 */
final class GraphView {
	private enum Drag { NONE, KEY, BOX }

	/** Room for the numbers of the graph, left of it. On the graph they would lie below the playhead and the first keyframe. */
	private static final int NUMBERS = 46;
	/** Of a very long track this many keyframes, or a multiple, are asked about at once. */
	private static final int BLOCK = 60;

	/** For the values of a track with several. Neither the blue of what is picked, nor the orange of an AI, nor the yellow that warns. */
	private static final int[] COLORS = {0xFF3377, 0x7A9300, 0x3F9BD8, 0xAD69E9, 0xA38454, 0x0A9A80};

	private final Handles handles = new Handles();
	private final GraphAsker asker = new GraphAsker();
	private boolean speeds = true;
	private int number;
	/** Values that are not drawn, by the name of their field. */
	private final Set<String> hidden = new HashSet<>();
	/** Whether what is shown is never below 0. */
	private boolean floor;
	private @Nullable UUID shown;
	/** Where the button in the row was that opened this, from the left edge. */
	private float opener;
	private double low, high;
	/** Whether somebody has chosen the height with the wheel. Until then it fits what is seen. */
	private boolean tuned;
	/** What the height is of: another track or value has its own again. */
	private String scaled = "";
	private Handles.@Nullable Scale drawn;
	private Layout.@Nullable Box numbers;

	private Drag drag = Drag.NONE;
	private @Nullable UUID pressed;
	private float pressX, pressY;
	private double pressTime;
	/** Whether a keyframe goes sideways, through time, or up and down, to another value. The first pixels decide, so that neither happens by accident. */
	private @Nullable Boolean sideways;
	private List<Desk.Put> last = List.of();
	private Set<UUID> before = Set.of();

	/** The way back covers the column of the button that was clicked, {@code x} from the left edge. */
	void openedAt(float x) {
		opener = x;
	}

	/** Gives up what is dragged. False if nothing was. */
	boolean escape(Studio studio) {
		boolean was = drag != Drag.NONE || handles.isHeld();
		if (drag == Drag.BOX) studio.picks().only(before);
		drop(studio);
		// A handle lets go by itself in the next frame, and knows that it was given up.
		return was;
	}

	private void drop(Studio studio) {
		drag = Drag.NONE;
		pressed = null;
		sideways = null;
		last = List.of();
		if (studio.desk() != null) studio.desk().drag(null);
	}

	/** The wheel over the numbers beside the graph: up and down, or with Control a closer look. True if the mouse is there. */
	boolean wheel(Ui ui, float down) {
		Handles.Scale scale = drawn;
		if (scale == null || numbers == null || !numbers.has(ui.mouseX(), ui.mouseY())) return false;
		if (down == 0 || handles.isHeld() || drag != Drag.NONE) return true;
		if (ui.control || ui.alt) {
			double at = scale.at(Math.clamp(ui.mouseY(), scale.top(), scale.top() + scale.tall())), by = Math.pow(1.2, -down), span = (high - low) * by;
			if (span < 1e-3 || span > 1e7) return true;
			low = at - (at - low) * by;
			high = low + span;
		} else {
			double by = down * (high - low) * 0.1;
			low += by;
			high += by;
		}
		if (floor && low < 0) {
			high -= low;
			low = 0;
		}
		tuned = true;
		return true;
	}

	/** True if somebody wants to go back to the timeline. */
	boolean draw(Ui ui, Studio studio, Scene scene, Track track, Layout.Box side, Layout.Box plot, Axis axis) {
		if (!track.id().equals(shown)) {
			shown = track.id();
			number = 0;
			drop(studio);
			handles.forget();
		}
		List<Field> fields = track.kind().fields;
		number = Math.min(number, fields.size() - 1);
		boolean path = Handles.hasPath(track.kind()), speed = path && speeds;
		List<Picks.Picked> picked = studio.picks().in(scene).stream().filter(one -> one.track() == track).toList();
		List<Key> run = run(track, axis);
		Graph now = run.size() < 2 ? null : asker.ask(studio, track, run, picked.stream().map(one -> one.key().id()).toList(), handles.changes(), steps(run, axis));
		plot(ui, studio, scene, track, run, now, speed ? null : fields.get(number), plot, axis);
		handles.show(studio, track);
		return side(ui, studio, scene, track, picked, now, side, path);
	}

	/** The keyframes that are asked about: all of them, or of a very long track those that are seen, in whole blocks, so that scrolling is not a new question each time. */
	private static List<Key> run(Track track, Axis axis) {
		List<Key> all = track.keys();
		if (all.size() <= 2 * BLOCK) return all;
		int first = 0, last = all.size();
		while (first + 1 < all.size() && all.get(first + 1).t() < axis.from()) first++;
		while (last > first + 2 && all.get(last - 2).t() > axis.to()) last--;
		return all.subList(Math.max(0, (first - 1) / BLOCK * BLOCK), Math.min(all.size(), (last / BLOCK + 1) * BLOCK + 1));
	}

	/** Enough parts for the longest stretch, in steps, so that a little zoom is no new question. Many stretches get fewer each. */
	private static int steps(List<Key> run, Axis axis) {
		double longest = 0;
		for (int i = 1; i < run.size(); i++) longest = Math.max(longest, axis.x(run.get(i).t()) - axis.x(run.get(i - 1).t()));
		int most = Math.max(16, 6000 / run.size()), steps = 16;
		while (steps < 512 && steps * 3 < longest && steps * 2 <= most) steps *= 2;
		return steps;
	}

	// ---- beside the graph

	private boolean side(Ui ui, Studio studio, Scene scene, Track track, List<Picks.Picked> picked, @Nullable Graph now, Layout.Box box, boolean path) {
		float x = box.x() + ui.p(16), w = box.w() - ui.p(16 + NUMBERS), y = box.y() + ui.p(8), h = ui.p(28), gap = ui.p(6);
		ui.list().pushClipRect(box.x(), box.y(), box.right(), box.bottom(), true);
		ui.across(box.x(), box.y(), box.w(), GRAY_100);
		// The eye and the lock of the row, or somebody would bend a track that is switched off, or wonder why nothing can be pulled.
		float ex = box.x() + ui.p(6), lx = ex + ui.p(28), bx = lx + ui.p(28);
		boolean locked = studio.rows().isLocked(track.id());
		if (ui.button("graphon", ex, y, ui.p(26), h, track.enabled() ? Sign.EYE : Sign.EYE_OFF, track.enabled() ? Look.FAINT : Look.PICKED, true) && studio.desk() != null) studio.desk().enable(track.id(), !track.enabled());
		ui.tip(say(track.enabled() ? "tip.row.off" : "tip.row.on"));
		if (ui.button("graphlock", lx, y, ui.p(26), h, locked ? Sign.LOCK : Sign.UNLOCKED, locked ? Look.PICKED : Look.FAINT, true)) studio.lock(track, !locked);
		ui.tip(say(locked ? "tip.row.unlock" : "tip.row.lock"));
		String back = say("graph.back");
		float bw = Math.max(ui.signedWidth(Font.SMALL, back), Math.min(box.x() + opener + ui.p(14), x + w - ui.p(100)) - bx);
		boolean goes = ui.button("graphback", bx, y, bw, h, Sign.LEFT, back, Look.PLAIN, true);
		ui.tip(say("graph.back.tip"));
		List<Track> all = scene.tracks().stream().filter(one -> has(one)).toList();
		int chosen = ui.choose("graphtrack", bx + bw + gap, y, x + w - bx - bw - gap, h, Say.track(track), all.stream().map(Say::track).toList());
		if (chosen >= 0) studio.openGraph(all.get(chosen));
		y += h + gap;
		if (path) {
			int clicked = ui.segments("graphkind", x, y, w, h, speeds ? 0 : 1, new String[] {say("graph.speed"), say("graph.value")}, new String[] {say("curve.speed.tip"), say("curve.value.tip")}, true);
			if (clicked >= 0) speeds = clicked == 0;
			y += h + gap;
		}
		if (track.kind().fields.size() > 1) {
			values(ui, track, x, y, w, path && speeds);
			y += ui.p(26) + gap;
		}
		y = handles.shapes(ui, studio, picked, now, x, y, w, w < ui.p(330) ? 2 : 3) + gap;
		if (path) handles.oneSpeed(ui, studio, picked, x, y, w);
		// The numbers lie over this box, and it is the only one that can be touched there.
		numbers = new Layout.Box(Math.round(box.right() - ui.p(NUMBERS - 6)), box.y(), Math.round(ui.p(NUMBERS - 6)), box.h());
		ui.hit("graphnumbers", numbers.x(), numbers.y(), numbers.w(), numbers.h());
		if (ui.hovered) {
			ui.pointer(Pointer.UPDOWN);
			if (ImGui.isMouseDoubleClicked(0)) tuned = false;
		}
		ui.tip(say("graph.height.tip"));
		ui.list().popClipRect();
		return goes;
	}

	/** Whether there is a graph of this track. A timelapse always runs evenly. */
	static boolean has(Track track) {
		return track.kind() != Kind.TIMELAPSE;
	}

	/** The values, with the color of each. A click on the name is to work on it, one on the color hides or shows it. */
	private void values(Ui ui, Track track, float x, float y, float w, boolean quiet) {
		List<Field> fields = track.kind().fields;
		float each = w / fields.size(), h = ui.p(26);
		for (int i = 0; i < fields.size(); i++) {
			Field field = fields.get(i);
			float left = Math.round(x + i * each), wide = Math.round(x + (i + 1) * each) - left - ui.p(2), spot = ui.p(18);
			boolean on = !quiet && i == number, seen = on || !hidden.contains(field.name());
			if (ui.button("graphvalue" + i, left + spot, y, wide - spot, h, "", on ? Look.PICKED : Look.FAINT, true)) {
				number = i;
				speeds = false;
				hidden.remove(field.name());
			}
			ui.tip(say("graph.value.pick"));
			ui.text(Font.SMALL, left + spot + ui.p(5), y + h / 2, quiet ? DETAIL : on ? INK : seen ? TEXT : GRAY_500, ui.fit(Font.SMALL, Say.field(track.kind(), field, Handles.turns(track)), wide - spot - ui.p(7)));
			if (ui.hit("graphseen" + i, left, y, spot, h) && !on && !hidden.remove(field.name())) hidden.add(field.name());
			ui.tip(say(seen ? "graph.value.hide" : "graph.value.show"));
			float r = ui.p(5), cx = left + ui.p(9), cy = y + h / 2;
			if (seen) ui.list().addCircleFilled(cx, cy, r, quiet ? GRAY_500 : color(track, i));
			else ui.list().addCircle(cx, cy, r, GRAY_500, 0, ui.p(1.5));
		}
	}

	private static int color(Track track, int number) {
		return rgb(track.kind().fields.size() > 1 ? COLORS[number % COLORS.length] : track.color());
	}

	// ---- the graph

	private void plot(Ui ui, Studio studio, Scene scene, Track track, List<Key> keys, @Nullable Graph now, @Nullable Field field, Layout.Box box, Axis axis) {
		ImDrawList d = ui.list();
		boolean speed = field == null, locked = studio.rows().isLocked(track.id());
		float left = box.x(), right = box.right(), top = box.y() + ui.p(30), tall = box.h() - ui.p(48);
		// Everything else here lies above it and is asked first.
		ui.hitBelow("graph", left, box.y(), box.w(), box.h());
		boolean hovered = ui.hovered, taken = ImGui.isItemActivated();
		if (hovered && locked) ui.tip(say("row.locked.tip"));
		d.pushClipRect(left, box.y(), right, box.bottom(), true);
		ui.rect(left, box.y(), box.w(), box.h(), GRAY_25, 0);
		double step = axis.step(ui.p(90));
		for (long n = Math.max(0, (long) Math.ceil(axis.from() / step)); n * step <= axis.to(); n++) ui.down(Math.round(axis.x(n * step)), box.y(), box.h(), GRAY_100);
		if (scene.seconds() > 0) {
			// What does not get into the video is darker, as in the rows.
			float from = Math.max(left, axis.x(scene.begins())), to = Math.min(right, axis.x(scene.ends()));
			if (from > left) ui.rect(left, box.y(), from - left, box.h(), alpha(GRAY_200, 60), 0);
			if (to < right) ui.rect(to, box.y(), right - to, box.h(), alpha(GRAY_200, 60), 0);
		}
		boolean still = now != null && speed && now.stretches().stream().noneMatch(Stretch::hasSpeed);
		title(ui, track, now, field, locked, left, box);
		if (now == null || still) {
			String text = say(track.keys().size() < 2 ? "graph.needs_two" : still ? "curve.still" : "curve.wait");
			ui.textCentered(Font.REGULAR, left, box.w(), box.y() + box.h() / 2F, DETAIL, ui.fit(Font.REGULAR, text, box.w() - ui.p(20)));
			d.popClipRect();
			return;
		}
		List<Stretch> all = now.stretches();
		String what = track.id() + (speed ? "" : field.name());
		if (!what.equals(scaled)) tuned = false;
		scaled = what;
		floor = speed || field.shape() == Field.Shape.TIMES;
		if (!tuned && !handles.isHeld() && drag != Drag.KEY) scale(all, field, number, axis);
		Handles.Scale scale = new Handles.Scale(low, high, top, tall);
		drawn = scale;
		lines(ui, scale, field, left, box);
		if (!speed) for (int i = 0; i < track.kind().fields.size(); i++) {
			// The others are thinner, each as high as the graph: where they rise and fall says more than how much.
			if (i == number || hidden.contains(track.kind().fields.get(i).name())) continue;
			Handles.Scale own = own(all, i, axis, top, tall);
			if (own != null) curve(ui, all, i, own, axis, alpha(color(track, i), handles.isSideways() ? 255 : 170), ui.p(1.3));
		}
		curve(ui, all, speed ? -1 : number, scale, axis, !track.enabled() ? GRAY_500 : speed ? rgb(track.color()) : color(track, number), ui.p(2.4));
		Set<UUID> ai = scene.byAi();
		int skipped = track.keys().indexOf(keys.getFirst());
		if (!locked && drag == Drag.NONE) for (int i = 0; i < all.size(); i++) {
			Stretch one = all.get(i);
			if (one.leaves() == null || one.arrives() == null || speed && !one.hasSpeed()) continue;
			float from = axis.x(one.begins()), length = axis.x(one.begins() + one.seconds()) - from;
			for (boolean leaves : new boolean[] {true, false}) {
				float at = leaves ? from : from + length;
				// Where they would lie on each other only those of what is picked are there.
				boolean mine = studio.picks().has(keys.get(leaves ? i : i + 1).id());
				if (at < left || at > right || length < ui.p(mine ? 14 : 44)) continue;
				// One that ends outside would lie under the buttons beside the graph.
				float end = at + (float) java.util.Objects.requireNonNull(leaves ? one.leaves() : one.arrives()).reach() * length * (leaves ? 1 : -1);
				if (!handles.isHeld() && (end < left + ui.p(9) || end > right - ui.p(9))) continue;
				// One above or below what is seen would lie at the edge, where it is not.
				float high = scale.y(Handles.at(one, java.util.Objects.requireNonNull(leaves ? one.leaves() : one.arrives()), leaves, field, number));
				if (!handles.isHeld() && (high < box.y() + ui.p(4) || high > box.bottom() - ui.p(4))) continue;
				handles.draw(ui, studio, track, keys, now, one, new Handles.Handle(i, leaves), "graph" + (leaves ? "out" : "in") + (skipped + (leaves ? i : i + 1)), field, number, from, length, scale);
			}
		}
		UUID over = null;
		for (int i = 0; i < keys.size(); i++) {
			Key key = keys.get(i);
			float x = axis.x(key.t()), y = y(all, i, speed ? -1 : number, scale), r = ui.p(9);
			if (x < left - r || x > right + r || Float.isNaN(y) || y < box.y() || y > box.bottom()) continue;
			boolean on = studio.picks().has(key.id());
			if (!locked) {
				ui.hit("graphkey" + (skipped + i), x - r, y - r, 2 * r, 2 * r);
				if (ui.hovered) over = key.id();
				if (ImGui.isItemActivated()) press(ui, studio, key);
			}
			if (on) d.addCircleFilled(x, y, ui.p(11), alpha(BLUE_900, 90));
			if (ai.contains(key.id())) d.addCircle(x, y, ui.p(9), ORANGE_1000, 0, ui.p(1.5));
			Shapes.key(d, key.way(), x, y, ui.p(on ? 6.5 : 5.5), on ? WHITE : GRAY_800, on ? BLUE_800 : GRAY_25);
		}
		if (over != null) ui.pointer(Pointer.HAND);
		if (taken && !locked && over == null && drag == Drag.NONE) {
			drag = Drag.BOX;
			pressX = ui.mouseX();
			pressY = ui.mouseY();
			before = ui.shift ? new LinkedHashSet<>(studio.picks().keys()) : Set.of();
			if (!ui.shift) studio.picks().clear();
		}
		if (drag == Drag.KEY) key(ui, studio, track, field, scale, axis, box);
		if (drag == Drag.BOX) box(ui, studio, keys, all, speed ? -1 : number, scale, axis, box);
		d.popClipRect();
	}

	/** What the graph shows, its unit, and how to use it. */
	private void title(Ui ui, Track track, @Nullable Graph now, @Nullable Field field, boolean locked, float left, Layout.Box box) {
		boolean speed = field == null, world = track.kind() == Kind.SPEED;
		boolean degrees = now != null && now.stretches().stream().filter(Stretch::hasSpeed).findFirst().map(Stretch::degrees).orElse(false);
		String unit = speed ? say(degrees ? "unit.degrees_per_second" : "unit.blocks_per_second") : Handles.unit(field), name = field == null ? "" : Say.field(track.kind(), field, Handles.turns(track));
		String title = speed ? say("curve.title.speed", unit) : world ? say("curve.title.world") : unit.isEmpty() ? say("curve.title.value", name) : say("curve.title.value.unit", name, unit);
		// Clear of the playhead, which stands at the beginning when a scene is opened.
		float x = left + ui.p(52), y = box.y() + ui.p(14), w = ui.width(Font.BOLD, title);
		ui.text(Font.BOLD, x, y, field == null || track.kind().fields.size() < 2 ? INK : color(track, number), title);
		boolean usual = track.enabled() && !locked;
		ui.text(Font.SMALL, x + w + ui.p(14), y, usual ? DETAIL : INK, ui.fit(Font.SMALL, say(locked ? "graph.locked" : !track.enabled() ? "graph.off" : speed ? "graph.about.speed" : Handles.hasPath(track.kind()) ? "graph.about.path" : "graph.about.value"), box.w() - w - ui.p(80)));
	}

	/** Lines at round numbers, with the numbers on them. */
	private void lines(Ui ui, Handles.Scale scale, @Nullable Field field, float left, Layout.Box box) {
		double span = high - low, rough = span / Math.max(2, scale.tall() / ui.p(44)), ten = Math.pow(10, Math.floor(Math.log10(rough))), step = rough / ten < 2 ? 2 * ten : rough / ten < 5 ? 5 * ten : 10 * ten;
		for (double at = Math.ceil(low / step) * step; at <= high + 1e-9; at += step) {
			float y = Math.round(scale.y(at));
			if (y < box.y() + ui.p(26) || y > box.bottom() - ui.p(4)) continue;
			ui.across(left, y, box.w(), Math.abs(at) < step / 1000 ? GRAY_400 : GRAY_100);
		}
		ui.list().popClipRect();
		for (double at = Math.ceil(low / step) * step; at <= high + 1e-9; at += step) {
			float y = Math.round(scale.y(at));
			if (y < box.y() + ui.p(26) || y > box.bottom() - ui.p(4)) continue;
			ui.textRight(Font.SMALL, left - ui.p(6), y, DETAIL, field == null ? Times.number(at, 2) : field.show(at));
		}
		ui.list().pushClipRect(left, box.y(), box.right(), box.bottom(), true);
	}

	/** {@code number} is -1 for the speed. */
	private static void curve(Ui ui, List<Stretch> all, int number, Handles.Scale scale, Axis axis, int color, float thick) {
		ImDrawList d = ui.list();
		for (Stretch one : all) {
			if (number < 0 && !one.hasSpeed() || axis.x(one.begins() + one.seconds()) < axis.left() - 50 || axis.x(one.begins()) > axis.right() + 50) continue;
			d.pathClear();
			for (Graph.Point point : one.points()) d.pathLineTo(axis.x(point.t()), scale.y(number < 0 ? point.speed() : point.values()[number]));
			d.pathStroke(color, 0, thick);
		}
	}

	/** Where a keyframe stands, or no number if the camera has no speed there. */
	private static float y(List<Stretch> all, int key, int number, Handles.Scale scale) {
		Stretch after = key < all.size() ? all.get(key) : null, prior = key > 0 ? all.get(key - 1) : null;
		if (number >= 0) return scale.y(after != null ? after.points().getFirst().values()[number] : all.getLast().points().getLast().values()[number]);
		if (after != null && after.hasSpeed()) return scale.y(after.points().getFirst().speed());
		return prior != null && prior.hasSpeed() ? scale.y(prior.points().getLast().speed()) : scale.y(0);
	}

	/** Everything that is seen fits, the handles too. A speed is measured from 0. */
	private void scale(List<Stretch> all, @Nullable Field field, int number, Axis axis) {
		double least = field == null ? 0 : Double.POSITIVE_INFINITY, most = field == null ? 0 : Double.NEGATIVE_INFINITY;
		for (Stretch one : all) {
			if (one.begins() + one.seconds() < axis.from() || one.begins() > axis.to() || field == null && !one.hasSpeed()) continue;
			double part = one.seconds() / (one.points().size() - 1);
			for (Graph.Point point : one.points()) {
				if (point.t() < axis.from() - part || point.t() > axis.to() + part) continue;
				double value = field == null ? point.speed() : point.values()[number];
				least = Math.min(least, value);
				most = Math.max(most, value);
			}
			for (boolean leaves : new boolean[] {true, false}) {
				Graph.Side side = leaves ? one.leaves() : one.arrives();
				if (side == null) continue;
				double end = leaves ? one.begins() + side.reach() * one.seconds() : one.begins() + (1 - side.reach()) * one.seconds();
				if (end < axis.from() || end > axis.to()) continue;
				double value = Handles.at(one, side, leaves, field, number);
				least = Math.min(least, value);
				most = Math.max(most, value);
			}
		}
		// Nothing of the track is seen: the old scale is as good as any.
		if (least > most && high > low) return;
		if (least > most) least = most = 0;
		double small = field == null ? 0.1 : field.pull() * 20;
		if (most - least < small) {
			double middle = (least + most) / 2;
			least = field == null ? 0 : middle - small / 2;
			most = field == null ? small : middle + small / 2;
		}
		double spare = (most - least) * 0.08;
		high = most + spare;
		low = field == null || field.shape() == Field.Shape.TIMES ? 0 : least - spare;
	}

	/** The scale of a value that is only looked at, or null if it does not change. */
	private static Handles.@Nullable Scale own(List<Stretch> all, int number, Axis axis, float top, float tall) {
		double least = Double.POSITIVE_INFINITY, most = Double.NEGATIVE_INFINITY;
		for (Stretch one : all) {
			if (one.begins() + one.seconds() < axis.from() || one.begins() > axis.to()) continue;
			for (Graph.Point point : one.points()) {
				least = Math.min(least, point.values()[number]);
				most = Math.max(most, point.values()[number]);
			}
		}
		return most - least < 1e-3 ? null : new Handles.Scale(least, most, top, tall);
	}

	// ---- keyframes under the mouse

	private void press(Ui ui, Studio studio, Key key) {
		Picks picks = studio.picks();
		if (ImGui.isMouseDoubleClicked(0)) {
			studio.clock().pause();
			studio.clock().seek(key.t());
		}
		if (ui.shift) picks.toggle(key.id());
		else if (!picks.has(key.id())) picks.only(List.of(key.id()));
		if (!picks.has(key.id())) return;
		drag = Drag.KEY;
		pressed = key.id();
		pressTime = key.t();
		pressX = ui.mouseX();
		pressY = ui.mouseY();
		sideways = null;
	}

	/** Moves what is picked through time, or changes the value that is worked on. It is shown at once and sent when the mouse lets go, as one step. */
	private void key(Ui ui, Studio studio, Track track, @Nullable Field field, Handles.Scale scale, Axis axis, Layout.Box box) {
		boolean holds = ImGui.isMouseDown(0);
		Desk desk = studio.desk();
		if (desk == null || pressed == null || track.key(pressed) == null) {
			drop(studio);
			return;
		}
		float dx = ui.mouseX() - pressX, dy = ui.mouseY() - pressY;
		if (sideways == null && Math.max(Math.abs(dx), Math.abs(dy)) >= ui.p(3)) sideways = field == null || Math.abs(dx) >= Math.abs(dy);
		if (sideways == null) {
			if (holds) return;
			// A click on one of many picks only that one.
			if (!ui.shift && studio.picks().keys().size() > 1) studio.picks().only(List.of(pressed));
			drop(studio);
			return;
		}
		if (!sideways && field != null) {
			ui.pointer(Pointer.UPDOWN);
			double by = -dy / scale.tall() * (high - low);
			studio.change((of, key) -> of.id().equals(track.id()) ? key.with(key.value().with(number, field.tidy(key.value().get(number) + by))) : key, !holds);
			Scene now = desk.scene();
			Key own = now == null ? null : java.util.Optional.ofNullable(now.track(track.id())).map(one -> one.key(java.util.Objects.requireNonNull(pressed))).orElse(null);
			if (own != null) bubble(ui, ui.mouseX(), ui.mouseY(), field.show(own.value().get(number)), box);
			if (!holds) {
				drag = Drag.NONE;
				pressed = null;
				sideways = null;
			}
			return;
		}
		ui.pointer(Pointer.SIDEWAYS);
		desk.drag(null);
		Scene scene = desk.scene();
		if (scene == null) return;
		double t = Axis.frame(pressTime + axis.seconds(dx), scene.begins(), scene.fps()), head = studio.clock().time();
		// The playhead pulls, as in the rows, and Control or Command keeps it from doing so.
		if (!ui.control && Math.abs(axis.x(t) - axis.x(head)) < ui.p(6)) t = head;
		List<Desk.Put> next = studio.picks().moved(scene, t - pressTime);
		if (next != null) last = next;
		List<Desk.Put> all = last;
		if (!holds) {
			drop(studio);
			boolean same = all.stream().allMatch(one -> {
				Track of = scene.track(one.track());
				Key key = of == null || one.id() == null ? null : of.key(one.id());
				return key != null && key.t() == one.t();
			});
			if (!same) desk.put(all).exceptionally(_ -> List.of());
			return;
		}
		if (all.isEmpty()) return;
		desk.hold(all);
		all.stream().filter(one -> pressed.equals(one.id())).findFirst().ifPresent(one -> bubble(ui, axis.x(one.t()), ui.mouseY(), Times.code(one.t(), scene.fps()), box));
	}

	/** Picks everything in a box. */
	private void box(Ui ui, Studio studio, List<Key> keys, List<Stretch> all, int number, Handles.Scale scale, Axis axis, Layout.Box box) {
		boolean holds = ImGui.isMouseDown(0);
		float x0 = Math.min(pressX, ui.mouseX()), x1 = Math.max(pressX, ui.mouseX()), y0 = Math.min(pressY, ui.mouseY()), y1 = Math.max(pressY, ui.mouseY());
		if (x1 - x0 >= ui.p(3) || y1 - y0 >= ui.p(3)) {
			List<UUID> in = new ArrayList<>(before);
			for (int i = 0; i < keys.size(); i++) {
				float x = axis.x(keys.get(i).t()), y = y(all, i, number, scale);
				if (x >= x0 && x <= x1 && y >= y0 && y <= y1 && !in.contains(keys.get(i).id())) in.add(keys.get(i).id());
			}
			studio.picks().only(in);
			ui.rect(x0, y0, x1 - x0, y1 - y0, alpha(BLUE_900, 45), 0);
			ui.frame(x0, y0, x1 - x0, y1 - y0, BLUE_900, 0);
		}
		if (!holds) drag = Drag.NONE;
	}

	/** The number of what is dragged, beside the mouse. */
	private static void bubble(Ui ui, float x, float y, String text, Layout.Box box) {
		float w = ui.width(Font.BOLD, text) + ui.p(16), h = ui.p(24), bx = Math.clamp(x + ui.p(14), box.x(), Math.max(box.x(), box.right() - w)), by = Math.clamp(y - h - ui.p(6), box.y(), Math.max(box.y(), box.bottom() - h));
		ui.rect(bx, by, w, h, GRAY_800, RADIUS);
		ui.text(Font.BOLD, bx + ui.p(8), by + h / 2, GRAY_25, text);
	}
}
