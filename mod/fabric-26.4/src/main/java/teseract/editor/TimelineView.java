package teseract.editor;

import static teseract.editor.Say.say;
import static teseract.editor.ui.Theme.*;

import imgui.ImDrawList;
import imgui.ImGui;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import teseract.editor.model.Axis;
import teseract.editor.model.Desk;
import teseract.editor.model.Ease;
import teseract.editor.model.Flow;
import teseract.editor.model.Keys;
import teseract.editor.model.Kind;
import teseract.editor.model.Picks;
import teseract.editor.model.Rows;
import teseract.editor.model.Scene;
import teseract.editor.model.Scene.Key;
import teseract.editor.model.Scene.Track;
import teseract.editor.model.Times;
import teseract.editor.model.Way;
import teseract.editor.ui.Ui;
import teseract.editor.ui.Ui.Font;
import teseract.editor.ui.Ui.Look;
import teseract.editor.ui.Ui.Pointer;
import teseract.editor.ui.Ui.Sign;
import teseract.link.Facts;

/** The timeline: the ruler with the playhead, the tracks with their keyframes, and everything the mouse does there. */
final class TimelineView {
	private enum Drag { NONE, SCRUB, KEYS, BOX, IN, OUT, PAN, STRETCH, ORDER, HEIGHT }

	private Drag drag = Drag.NONE;
	private boolean moved;
	private float pressX, pressY, lastX;
	private double pressTime;
	/** Nothing was picked when a box was begun. */
	private boolean bare;
	private @Nullable UUID pressed;
	private Set<UUID> before = Set.of();
	private List<Desk.Put> last = List.of();
	private double snapped = Double.NaN;
	private float scroll;
	/** What is dragged now is a copy. */
	private boolean copies;
	/** While what is picked is stretched: the moment that stays, that of the end that is pulled, and how many times as long it is now. */
	private double pivot, end, factor = 1;
	/** The row that is moved to another place, and the height of a row when somebody began to pull at it, in units. */
	private @Nullable UUID carried;
	private double heightBefore;
	/** How high a row is, in units, wide and compact. Only here, and for all rows of all scenes: it is about how somebody likes to see them. */
	private static final double[] HEIGHTS = {Layout.ROW, Layout.ROW_COMPACT};
	private static final double[] LOWEST = {28, 20};
	/** The highest row, and from which height on there is a second line in it. */
	private static final double HIGHEST = 96, TALL = 52;
	/** Which lane a menu was opened on, and what for. */
	private @Nullable UUID menuTrack;
	private Facts.@Nullable Marker menuMarker;
	private double menuTime;

	/** Of the scene that was drawn last. */
	private @Nullable Scene seen;
	private Set<UUID> ai = Set.of();
	/** Where keyframes are drawn while they glide to where an AI has put them. */
	private final Map<UUID, Double> glides = new HashMap<>();

	private float left, right, rulerTop, lanesTop, lanesBottom, row;
	/** There is room for the steps of the recording beside those of the video. */
	private boolean beside;
	private boolean roomy;

	/** The large graph of one track, in the place of the rows. */
	private final GraphView graphs = new GraphView();
	private @Nullable Track graph;

	/** Escape. False if nothing was dragged. */
	boolean escape(Studio studio) {
		if (graph != null && graphs.escape(studio)) return true;
		if (drag == Drag.NONE) return false;
		if (drag == Drag.BOX) studio.picks().only(before);
		if (drag == Drag.HEIGHT) HEIGHTS[roomy ? 0 : 1] = heightBefore;
		drop(studio);
		return true;
	}

	private void drop(Studio studio) {
		drag = Drag.NONE;
		moved = false;
		pressed = null;
		last = List.of();
		snapped = Double.NaN;
		factor = 1;
		carried = null;
		if (studio.desk() != null) studio.desk().drag(null);
	}

	/** Where a keyframe is on the screen now, or null if it is not seen. For tests, which use the mouse as people do. */
	float @Nullable [] where(Studio studio, UUID key) {
		Scene scene = studio.scene();
		if (scene == null) return null;
		for (int i = 0; i < scene.tracks().size(); i++) {
			Key one = scene.tracks().get(i).key(key);
			if (one != null) return new float[] {studio.axis().x(one.t()), middle(i)};
		}
		return null;
	}

	/** Left, right, the upper edge of the ruler, the upper and lower edge of the lanes, and the height of one. For tests. */
	float[] places() {
		return new float[] {left, right, rulerTop, lanesTop, lanesBottom, row};
	}

	/** The line on which the keyframes of a row stand. In a high row it is further up, and there is room for one more line below it. */
	private float middle(int track) {
		return Math.round(lanesTop + row * track + (tall ? row * 0.36F : row / 2) - scroll);
	}

	private boolean tall;

	/** How high the rows are, in units. For tests. */
	static double height(boolean compact) {
		return HEIGHTS[compact ? 1 : 0];
	}

	static void height(boolean compact, double units) {
		HEIGHTS[compact ? 1 : 0] = Math.clamp(units, LOWEST[compact ? 1 : 0], HIGHEST);
	}

	void draw(Ui ui, Studio studio, Layout.Box box, boolean compact) {
		Scene scene = studio.scene();
		Axis axis = studio.axis();
		roomy = !compact;
		ui.panel("timeline", box.x(), box.y(), box.w(), box.h(), GRAY_50);
		int foot = roomy ? ui.p(Layout.FOOT) : 0;
		beside = roomy && box.w() >= ui.p(1400);
		left = box.x() + ui.p(beside ? 440 : roomy ? 384 : 176);
		right = box.right() - ui.p(roomy ? 24 : 16);
		rulerTop = box.y();
		lanesTop = rulerTop + ui.p(roomy ? Layout.RULER : Layout.RULER_COMPACT);
		lanesBottom = box.bottom() - foot;
		int tracks = scene == null ? 0 : scene.tracks().size();
		float room = lanesBottom - lanesTop;
		row = ui.p(HEIGHTS[roomy ? 0 : 1]);
		tall = HEIGHTS[roomy ? 0 : 1] >= TALL;
		scroll = Math.clamp(scroll, 0, Math.max(0, row * tracks + (roomy ? ui.p(Layout.ADD) : 0) - room));
		axis.place(left, right);
		if (scene != seen) {
			seen = scene;
			ai = scene == null ? Set.of() : scene.byAi();
			if (scene == null) glides.clear();
			else glides.keySet().removeIf(one -> scene.trackOf(one) == null);
		}
		graph = roomy ? studio.graph() : null;
		transport(ui, studio, scene, box);
		if (scene != null) {
			wheel(ui, axis, box);
			if (graph != null) {
				int from = Math.round(left - ui.p(12)), top = Math.round(lanesTop), h = Math.round(lanesBottom - lanesTop);
				if (graphs.draw(ui, studio, scene, graph, new Layout.Box(box.x(), top, from - box.x(), h), new Layout.Box(from, top, box.right() - from, h), axis)) studio.closeGraph();
			} else {
				lanes(ui, studio, scene, box);
			}
			ruler(ui, studio, scene);
			if (graph == null) headers(ui, studio, scene, box);
			playhead(ui, studio, scene);
			if (graph == null) bar(ui, scene, box, room);
			if (roomy) foot(ui, studio, box);
			menus(ui, studio, scene);
		}
		ui.endPanel();
	}

	// ---- beside the ruler

	private void transport(Ui ui, Studio studio, @Nullable Scene scene, Layout.Box box) {
		float middle = Math.round((rulerTop + lanesTop) / 2), x = box.x() + ui.p(roomy ? 16 : 8);
		double fps = scene == null ? 60 : scene.fps();
		boolean plays = studio.clock().isPlaying(), seen = scene != null, moves = seen && studio.replay() != null;
		if (!roomy) {
			float size = ui.p(24);
			if (ui.button("play", x, middle - size / 2, size, size, plays ? Sign.PAUSE : Sign.PLAY, Look.QUIET, moves)) studio.play();
			ui.tip(say(plays ? "tip.pause" : "tip.play", Say.key(Keys.Action.PLAY)));
			time(ui, studio, scene, x + size + ui.p(8), middle, fps);
			return;
		}
		time(ui, studio, scene, x, middle, fps);
		x += ui.width(Font.BOLD, "00:00:00:00") + ui.p(14);
		float each = ui.p(28), h = ui.p(28);
		if (ui.button("first", x, middle - h / 2, each, h, Sign.FIRST_MOMENT, Look.QUIET, seen)) studio.jump(true);
		ui.tip(say("tip.first", Say.key(Keys.Action.START)));
		if (ui.button("stepback", x + each, middle - h / 2, each, h, Sign.STEP_BACK, Look.QUIET, seen)) studio.frames(-1);
		ui.tip(say("tip.step.back", Say.key(Keys.Action.BACK)));
		if (ui.button("play", x + 2 * each, middle - ui.p(16), ui.p(32), ui.p(32), plays ? Sign.PAUSE : Sign.PLAY, Look.PLAIN, moves)) studio.play();
		ui.tip(say(plays ? "tip.pause" : "tip.play", Say.key(Keys.Action.PLAY)));
		x += 2 * each + ui.p(32);
		if (ui.button("stepon", x, middle - h / 2, each, h, Sign.STEP_ON, Look.QUIET, seen)) studio.frames(1);
		ui.tip(say("tip.step.forward", Say.key(Keys.Action.FORWARD)));
		if (ui.button("last", x + each, middle - h / 2, each, h, Sign.LAST_MOMENT, Look.QUIET, seen)) studio.jump(false);
		ui.tip(say("tip.last", Say.key(Keys.Action.END)));
		x += 2 * each + ui.p(2);
		if (beside) {
			ui.down(x + ui.p(4), middle - ui.p(8), ui.p(16), GRAY_300);
			ticks(ui, studio, x + ui.p(10), middle);
		} else {
			pace(ui, studio, x, middle, left - ui.p(14) - x);
		}
	}

	/** How fast the recording is watched. */
	private void pace(Ui ui, Studio studio, float x, float middle, float w) {
		float h = ui.p(28);
		if (ui.button("pace", x, middle - h / 2, w, h, Say.pace(studio.speed()), Look.QUIET, studio.replay() != null)) ui.open("paces", x, middle + ui.p(18));
		ui.tip(say("tip.pace", Say.key(Keys.Action.SLOWER), Say.key(Keys.Action.FASTER), Say.key(Keys.Action.SHUTTLE_ON)));
		if (ui.beginPopup("paces", ui.p(120), ui.menuHeight(Studio.paces().size()))) {
			for (int i = 0; i < Studio.paces().size(); i++) if (ui.item(i, ui.p(120), Say.pace(Studio.paces().get(i)), "", true)) studio.pace(Studio.paces().get(i));
			ui.endPopup();
		}
	}

	/** The time of the playhead. A click turns it into a field. */
	private void time(Ui ui, Studio studio, @Nullable Scene scene, float x, float middle, double fps) {
		float w = ui.width(Font.BOLD, "00:00:00:00") + ui.p(16), h = ui.p(roomy ? 28 : 22);
		if (ui.isTyping("time")) {
			String typed = ui.typed("time", x - ui.p(8), middle - h / 2, w, h, Font.BOLD);
			double t = typed == null ? Double.NaN : Times.parseCode(typed, fps);
			if (!Double.isNaN(t)) {
				studio.go(t);
				studio.axis().follow(studio.clock().time());
			}
			return;
		}
		String now = Times.code(studio.clock().time(), fps);
		if (ui.hit("timecode", x - ui.p(4), middle - h / 2, w - ui.p(8), h) && scene != null) ui.type("time", now);
		if (ui.hovered) ui.pointer(Pointer.TEXT);
		ui.tip(say("tip.time"));
		ui.text(Font.BOLD, x, middle, INK, now);
	}

	// ---- the wheel

	private void wheel(Ui ui, Axis axis, Layout.Box box) {
		if (!ImGui.isWindowHovered() || drag != Drag.NONE && drag != Drag.SCRUB) return;
		float down = ImGui.getIO().getMouseWheel(), side = ImGui.getIO().getMouseWheelH();
		if (down == 0 && side == 0) return;
		boolean overHeaders = ui.mouseX() < left;
		if (graph != null && (graphs.wheel(ui, down) || ui.mouseX() < left - ui.p(12))) return;
		if (overHeaders && ui.alt) {
			height(!roomy, HEIGHTS[roomy ? 0 : 1] * Math.pow(1.1, down));
		} else if (ui.control || ui.alt) {
			axis.zoom(Math.pow(1.2, down), Math.max(0, axis.at(Math.clamp(ui.mouseX(), left, right))));
		} else if (overHeaders || down != 0 && !ui.shift && overflows() && side == 0) {
			scroll -= down * row * 0.7F;
		} else {
			axis.scroll(-(down + side) * (axis.to() - axis.from()) * 0.08);
		}
	}

	private boolean overflows() {
		return graph == null && seen != null && row * seen.tracks().size() > lanesBottom - lanesTop + 1;
	}

	// ---- the ruler

	private void ruler(Ui ui, Studio studio, Scene scene) {
		Axis axis = studio.axis();
		ImDrawList d = ui.list();
		float h = lanesTop - rulerTop, edge = ui.p(12);
		ui.rect(left - edge, rulerTop, right - left + 3 * edge, h, GRAY_50, 0);
		// The times are above, the marks below them, and the markers between: nothing lies on anything else.
		float times = rulerTop + ui.p(roomy ? 12 : 9), flags = rulerTop + ui.p(roomy ? 22 : 17);
		d.pushClipRect(left - edge, rulerTop, right + edge, lanesBottom, true);
		double step = axis.step(ui.p(roomy ? 90 : 110));
		// The part that becomes the video.
		float from = axis.x(scene.begins()), to = axis.x(scene.ends());
		int band = ui.p(3);
		if (to > from) {
			ui.rect(from, rulerTop, to - from, h, GRAY_100, 0);
			ui.rect(from, lanesTop - band, to - from, band, GRAY_600, 0);
		}
		float head = axis.x(studio.clock().time()), pill = ui.width(Font.SMALL, "00:00:00:00") / 2 + ui.p(12);
		head = Math.clamp(head, left - edge + pill, Math.max(left - edge + pill, right + edge - pill));
		for (long n = Math.max(0, (long) (axis.from() / step) * 5); n * step / 5 <= axis.to(); n++) {
			double t = n * step / 5;
			boolean major = n % 5 == 0;
			float x = Math.round(axis.x(t));
			ui.down(x, lanesTop - band - ui.p(major ? roomy ? 9 : 7 : 4), ui.p(major ? roomy ? 9 : 7 : 4), major ? GRAY_600 : GRAY_400);
			if (!major) continue;
			String text = mark(t);
			float tw = ui.width(Font.SMALL, text), tx = x - tw / 2;
			// No half numbers at the edge, and none below the time of the playhead.
			if (tx + tw <= right + edge && tx >= left - edge && (tx > head + pill || tx + tw < head - pill)) ui.text(Font.SMALL, tx, times, DETAIL, text);
		}
		if (scene.in() != null) bracket(ui, from, 1);
		if (scene.out() != null) bracket(ui, to, -1);
		Facts.Marker over = markers(ui, studio, flags);
		double[] picked = drag == Drag.KEYS || drag == Drag.BOX ? null : studio.picks().span(scene);
		int grip = picked == null ? 0 : grips(ui, axis, picked);
		d.popClipRect();

		ui.hit("ruler", left - edge, rulerTop, right - left + 2 * edge, h);
		if (grip != 0) ui.tip(say("tip.stretch"));
		else if (over != null) ui.tip(over.label() == null ? say("marker") : over.label());
		if (ui.hovered && grip != 0) ui.pointer(Pointer.SIDEWAYS);
		if (ImGui.isItemActivated()) {
			pressX = lastX = ui.mouseX();
			moved = false;
			float near = ui.p(6);
			drag = scene.out() != null && Math.abs(pressX - to) <= near && ui.mouseY() > flags ? Drag.OUT : scene.in() != null && Math.abs(pressX - from) <= near && ui.mouseY() > flags ? Drag.IN : Drag.SCRUB;
			if (grip != 0 && picked != null) {
				drag = Drag.STRETCH;
				pivot = picked[grip < 0 ? 1 : 0];
				end = picked[grip < 0 ? 0 : 1];
				factor = 1;
			} else if (over != null && drag == Drag.SCRUB) {
				Double nearest = studio.markers().get(over).stream().min(java.util.Comparator.comparingDouble(t -> Math.abs(axis.x(t) - pressX))).orElse(null);
				if (nearest != null) studio.go(nearest);
				drag = Drag.NONE;
			}
		}
		if (ui.hovered && ImGui.isMouseClicked(1)) {
			menuTime = Math.max(0, Axis.frame(axis.at(ui.mouseX()), scene.begins(), scene.fps()));
			menuMarker = over;
			ui.open(over == null ? "rulermenu" : "markermenu", ui.mouseX(), ui.mouseY());
		}
		boolean holds = ImGui.isMouseDown(0);
		if (drag == Drag.SCRUB) {
			moved |= Math.abs(ui.mouseX() - pressX) >= ui.p(3);
			// A click beside a keyframe means the keyframe.
			OptionalDouble key = moved || ui.control ? OptionalDouble.empty() : scene.tracks().stream().flatMap(one -> one.keys().stream()).mapToDouble(Key::t).filter(t -> Math.abs(axis.x(t) - pressX) <= ui.p(4)).min();
			if (key.isPresent()) studio.clock().seek(key.getAsDouble());
			else studio.go(axis.at(Math.clamp(ui.mouseX(), left, right)));
			// At the edge the timeline goes along.
			if (ui.mouseX() > right) axis.scroll(axis.seconds(ui.mouseX() - right) * 0.1);
			if (ui.mouseX() < left) axis.scroll(-axis.seconds(left - ui.mouseX()) * 0.1);
			if (!holds) drag = Drag.NONE;
		} else if (drag == Drag.IN || drag == Drag.OUT) {
			ui.pointer(Pointer.SIDEWAYS);
			moved |= Math.abs(ui.mouseX() - pressX) >= ui.p(3);
			double t = snap(ui, studio, scene, Axis.frame(axis.at(ui.mouseX()), scene.begins(), scene.fps()), Set.of());
			Double in = drag == Drag.IN ? (Double) t : scene.in(), out = drag == Drag.OUT ? (Double) t : scene.out();
			if (moved && (out == null || out > (in == null ? 0 : in))) {
				ui.down(Math.round(axis.x(t)), rulerTop, lanesBottom - rulerTop, GRAY_600);
				bubble(ui, axis.x(t), rulerTop - ui.p(4), Times.code(t, scene.fps()));
				if (!holds && studio.desk() != null) studio.desk().range(in, out);
			}
			if (!holds) drop(studio);
		} else if (drag == Drag.STRETCH) {
			stretch(ui, studio, holds);
		}
	}

	/** Ruler marks: "4s", or "1:04" past a minute. */
	private static String mark(double seconds) {
		return seconds < 60 ? say("seconds", Times.number(seconds, 2)) : seconds == Math.rint(seconds) ? Times.length(seconds) : Times.length(Math.floor(seconds)) + Times.number(seconds - Math.floor(seconds), 2).substring(1);
	}

	/** A bar over the ruler as long as what is picked, with an end to pull on each side. Gives the end under the mouse: -1 for the left one, 1 for the right one, or 0. */
	private int grips(Ui ui, Axis axis, double[] picked) {
		float a = axis.x(picked[0]), b = axis.x(picked[1]), w = ui.p(7), h = ui.p(roomy ? 16 : 12), top = lanesTop - h, my = ui.mouseY();
		ui.rect(a, lanesTop - ui.p(5), b - a, ui.p(5), alpha(BLUE_900, 150), 0);
		int over = 0;
		for (int side : new int[] {-1, 1}) {
			float x = side < 0 ? a - w : b;
			boolean here = my >= top - ui.p(2) && my < lanesTop && ui.mouseX() >= x - ui.p(2) && ui.mouseX() < x + w + ui.p(2);
			boolean pulls = drag == Drag.STRETCH && (side < 0) == (pivot > end);
			ui.rect(x, top, w, h, here && drag == Drag.NONE || pulls ? WHITE : BLUE_900, 3);
			ui.down(Math.round(x + w / 2), top + ui.p(4), h - ui.p(8), here && drag == Drag.NONE || pulls ? BLUE_800 : WHITE);
			if (here) over = side;
		}
		return over;
	}

	/** Pulls one end of what is picked. The other end stays, and all between them keep their share of the time. */
	private void stretch(Ui ui, Studio studio, boolean holds) {
		Desk desk = studio.desk();
		moved |= Math.abs(ui.mouseX() - pressX) >= ui.p(3);
		ui.pointer(Pointer.SIDEWAYS);
		if (desk == null) {
			drop(studio);
			return;
		}
		desk.drag(null);
		Scene scene = desk.scene();
		if (scene == null || !moved) {
			if (!holds) drop(studio);
			return;
		}
		double t = snap(ui, studio, scene, Math.max(0, Axis.frame(end + studio.axis().seconds(ui.mouseX() - pressX), scene.begins(), scene.fps())), studio.picks().keys()), now = (t - pivot) / (end - pivot);
		List<Desk.Put> next = studio.picks().stretched(scene, pivot, now);
		if (next != null) {
			last = next;
			factor = now;
		}
		if (!holds) {
			List<Desk.Put> all = last;
			double by = factor, from = pivot;
			drop(studio);
			if (!all.isEmpty() && Math.abs(by - 1) > 1e-9) desk.stretch(List.copyOf(studio.picks().keys()), from, by, all);
			return;
		}
		if (last.isEmpty()) return;
		desk.hold(last);
		if (!Double.isNaN(snapped)) ui.down(Math.round(studio.axis().x(snapped)), rulerTop, lanesBottom - rulerTop, BLUE_900);
		double long_ = Math.abs(end - pivot);
		bubble(ui, studio.axis().x(pivot + (end - pivot) * factor), rulerTop - ui.p(4), say("stretch.now", Times.number(long_, 2), Times.number(long_ * factor, 2), Times.number(factor * 100, 0)));
	}

	/** The sign for a beginning or an end that somebody has set. */
	private void bracket(Ui ui, float x, int side) {
		int thick = ui.p(2), h = ui.p(14), w = ui.p(6);
		x = Math.round(x) - (side < 0 ? thick : 0);
		ui.rect(x, lanesTop - h, thick, h, GRAY_800, 0);
		ui.rect(side > 0 ? x : x - w + thick, lanesTop - h, w, thick, GRAY_800, 0);
	}

	/** Small flags with their names, in a line of their own. Gives the one under the mouse. */
	private Facts.@Nullable Marker markers(Ui ui, Studio studio, float top) {
		Facts.Marker over = null;
		float free = Float.NEGATIVE_INFINITY, middle = top + ui.p(5);
		for (Map.Entry<Facts.Marker, List<Double>> one : studio.markers().entrySet()) {
			int color = color(one.getKey().color());
			for (double t : one.getValue()) {
				float x = Math.round(studio.axis().x(t)), r = ui.p(4);
				if (x < left - r || x > right + r) continue;
				boolean here = ui.isOver(x - r - ui.p(3), top - ui.p(2), 2 * r + ui.p(6), ui.p(14));
				ui.down(x, middle, lanesBottom - middle, alpha(color, here ? 160 : 60));
				ui.list().addQuadFilled(x, middle - r, x + r, middle, x, middle + r, x - r, middle, color);
				if (here) over = one.getKey();
				String label = one.getKey().label();
				if (roomy && label != null && x > free) {
					String text = ui.fit(Font.SMALL, label, ui.p(96));
					float tx = x + r + ui.p(4), tw = ui.width(Font.SMALL, text);
					// The marks of the ruler would run through it.
					ui.rect(tx - ui.p(2), middle - ui.p(7), tw + ui.p(4), ui.p(14), GRAY_200, 3);
					ui.text(Font.SMALL, tx, middle, INK, text);
					free = tx + tw + ui.p(6);
				}
			}
		}
		return over;
	}

	/** Colors look like {@code #ff8800}. Without one of its own a marker is gray: yellow warns, and orange is an AI. */
	private static int color(String text) {
		try {
			int color = Integer.parseInt(text.substring(1), 16);
			return color == Scene.NO_COLOR ? GRAY_700 : rgb(color);
		} catch (RuntimeException e) {
			return GRAY_700;
		}
	}

	// ---- the lanes

	private void lanes(Ui ui, Studio studio, Scene scene, Layout.Box box) {
		Axis axis = studio.axis();
		ImDrawList d = ui.list();
		float edge = ui.p(12);
		d.pushClipRect(box.x(), lanesTop, box.right(), lanesBottom, true);
		double step = axis.step(ui.p(roomy ? 90 : 110));
		for (long n = Math.max(0, (long) Math.ceil(axis.from() / step)); n * step <= axis.to(); n++) ui.down(Math.round(axis.x(n * step)), lanesTop, lanesBottom - lanesTop, GRAY_100);
		// Behind the end of the recording nothing happens any more.
		float end = axis.x(axis.length());
		if (end < right + 2 * edge) ui.rect(end, lanesTop, right + 2 * edge - end, lanesBottom - lanesTop, alpha(GRAY_25, 130), 0);
		Flow.Warning warned = null;
		UUID over = over(ui, studio, scene);
		for (int i = 0; i < scene.tracks().size(); i++) {
			Track track = scene.tracks().get(i);
			float mid = middle(i), top = Math.round(lanesTop + row * i - scroll);
			if (top > lanesBottom || top + row < lanesTop) continue;
			if (track.id().equals(studio.picks().track())) ui.rect(left - edge, top + ui.p(1), box.right() - left + edge, row - ui.p(1), GRAY_75, 0);
			outside(ui, studio, scene, top, row, box);
			ui.across(box.x(), top, box.w(), GRAY_100);
			d.pushClipRect(left - edge, Math.max(top, lanesTop), box.right(), Math.min(top + row, lanesBottom), true);
			Flow.Warning here = lane(ui, studio, scene, track, top, mid, over);
			if (here != null) warned = here;
			d.popClipRect();
		}
		float bottom = Math.round(lanesTop + row * scene.tracks().size() - scroll);
		if (bottom < lanesBottom) ui.across(box.x(), bottom, box.w(), GRAY_100);
		if (bottom < lanesBottom) outside(ui, studio, scene, bottom + 1, lanesBottom - bottom - 1, box);
		d.popClipRect();
		mouse(ui, studio, scene, over, warned);
	}

	/** What does not get into the video is darker. The keyframes lie on it, so that one at the very beginning is not cut in two. */
	private void outside(Ui ui, Studio studio, Scene scene, float y, float h, Layout.Box box) {
		if (scene.seconds() <= 0) return;
		float edge = left - ui.p(12), from = Math.max(edge, studio.axis().x(scene.begins())), to = Math.max(edge, studio.axis().x(scene.ends()));
		if (from > edge) ui.rect(edge, y, from - edge, h, alpha(GRAY_25, 110), 0);
		if (to < box.right()) ui.rect(to, y, box.right() - to, h, alpha(GRAY_25, 110), 0);
	}

	/** One track. Gives the warning under the mouse. */
	private Flow.@Nullable Warning lane(Ui ui, Studio studio, Scene scene, Track track, float top, float mid, @Nullable UUID over) {
		Axis axis = studio.axis();
		boolean seen = studio.rows().isSeen(track), locked = studio.rows().isLocked(track.id());
		int color = seen ? rgb(track.color()) : GRAY_500;
		Flow.Warning warned = null;
		List<Said> warnings = new ArrayList<>();
		if (studio.flow() != null && track.enabled()) {
			for (Flow.Warning one : studio.flow().of(track.id())) {
				float a = Math.max(left - ui.p(12), axis.x(one.from())), b = Math.min(right + ui.p(24), axis.x(one.to()));
				if (b <= a) continue;
				ui.rect(a, top + ui.p(1), b - a, row - ui.p(1), alpha(YELLOW_1000, 38), 0);
				ui.rect(a, top + row - ui.p(2), b - a, ui.p(2), YELLOW_1000, 0);
				warnings.add(new Said(a, b, say("warning." + one.kind())));
				if (ui.isOver(a, top, b - a, row)) warned = one;
			}
		}
		List<Key> keys = track.keys();
		if (track.kind() == Kind.CAMERA && keys.isEmpty() && studio.replay() != null) {
			// An empty row says nothing by itself. Half a sentence neither, nor one with the playhead through its first word.
			String how = say("row.empty.camera", Say.key(Keys.Action.CAMERA));
			float beside = left + ui.p(20);
			if (beside + ui.width(Font.SMALL, how) < right) ui.text(Font.SMALL, beside, mid, DETAIL, how);
		}
		if (track.kind().range && keys.size() < 2) ui.text(Font.SMALL, (keys.isEmpty() ? left : Math.max(left, axis.x(keys.getFirst().t()) + ui.p(16))), mid, DETAIL, say("needs_two"));
		if (keys.size() == 1 && !track.kind().range && !tall) {
			// A single one holds from the beginning to the end. Whoever expected a change only from there on finds out why, and what to do.
			float x = axis.x(keys.getFirst().t()), tx = Math.max(left, x + ui.p(18) + (Say.brief(track, keys.getFirst()).isEmpty() ? 0 : ui.width(Font.SMALL, Say.brief(track, keys.getFirst())) + ui.p(8)));
			String text = say(track.kind() == Kind.CAMERA ? "needs_more.camera" : "needs_more");
			if (tx + ui.width(Font.SMALL, text) < right + ui.p(20)) ui.text(Font.SMALL, tx, mid, seen ? DETAIL : GRAY_600, text);
		}
		if (track.kind().range && keys.size() >= 2) {
			// It works from here to there and nowhere else.
			float a = Math.max(left - ui.p(12), axis.x(keys.getFirst().t())), b = Math.min(right + ui.p(24), axis.x(keys.getLast().t()));
			if (b > a) ui.rect(a, mid - ui.p(roomy ? 9 : 7), b - a, ui.p(roomy ? 18 : 14), alpha(color, 50), 4);
		}
		float[] xs = new float[keys.size()];
		for (int i = 0; i < xs.length; i++) xs[i] = axis.x(glide(ui, keys.get(i)));
		for (int i = 0; i + 1 < xs.length; i++) Shapes.way(ui, xs[i], xs[i + 1], mid, keys.get(i).way(), color, left - ui.p(12), right + ui.p(24));
		ImDrawList d = ui.list();
		// Beside each keyframe its value, in the line that goes on behind it. Where the next one is too near it stays away.
		float after = Float.NEGATIVE_INFINITY;
		for (int i = 0; i < xs.length; i++) {
			if (xs[i] < left - ui.p(12) || xs[i] > right + ui.p(24)) continue;
			Key key = keys.get(i);
			String value = Say.brief(track, key);
			float tx = Math.round(xs[i]) + ui.p(13), w = ui.width(Font.SMALL, value), next = i + 1 < xs.length ? xs[i + 1] - ui.p(12) : Float.POSITIVE_INFINITY;
			after = Math.max(after, tx);
			if (value.isEmpty() || tx + w > next) continue;
			boolean on = studio.picks().has(key.id());
			if (i + 1 < xs.length) {
				ui.rect(tx - ui.p(4), mid - ui.p(2), w + ui.p(8), ui.p(4), track.id().equals(studio.picks().track()) ? GRAY_75 : GRAY_50, 0);
				if (track.kind().range) ui.rect(tx - ui.p(4), mid - ui.p(2), w + ui.p(8), ui.p(4), alpha(color, 50), 0);
			}
			ui.text(Font.SMALL, tx, mid, on ? INK : seen ? DETAIL : GRAY_600, value);
			after = tx + w + ui.p(12);
		}
		for (int i = 0; i < xs.length; i++) {
			if (xs[i] < left - ui.p(12) || xs[i] > right + ui.p(24)) continue;
			Key key = keys.get(i);
			float x = Math.round(xs[i]), size = ui.p(roomy ? 6.5 : 6);
			boolean on = studio.picks().has(key.id()), theirs = ai.contains(key.id());
			if (on) {
				// Nothing else is white and blue.
				d.addCircleFilled(x, mid, ui.p(13), alpha(BLUE_900, 90));
				Shapes.key(d, key.way(), x, mid, size + ui.p(3.5), BLUE_800, 0);
				Shapes.key(d, key.way(), x, mid, size + ui.p(0.5), WHITE, 0);
				if (theirs) d.addCircleFilled(x + ui.p(9), mid - ui.p(9), ui.p(3), ORANGE_1000);
				continue;
			}
			if (theirs) Shapes.key(d, key.way(), x, mid, size + ui.p(3.8), seen ? ORANGE_1000 : GRAY_500, 0);
			Shapes.key(d, key.way(), x, mid, size + ui.p(1.6), GRAY_50, 0);
			int own = mix(color, WHITE, key.id().equals(over) ? 0.75F : 0.12F);
			boolean isOut = scene.seconds() > 0 && (key.t() < scene.begins() - 1e-6 || key.t() > scene.ends() + 1e-6);
			Shapes.key(d, key.way(), x, mid, size, !seen ? GRAY_500 : isOut ? mix(own, GRAY_50, 0.5F) : own, 0);
		}
		// A single number stands beside its keyframe already.
		if (tall && track.kind().fields.size() > 1) numbers(ui, studio, track, xs, mid + ui.p(18), seen);
		if (locked) hatch(ui, top);
		for (Said one : warnings) {
			// Behind the last value, where nothing else is.
			float tx = Math.max(one.from + ui.p(6), Math.max(after, one.to + ui.p(8)));
			if (tx + ui.width(Font.SMALL, one.text) < right + ui.p(20)) ui.text(Font.SMALL, tx, mid, YELLOW_1100, one.text);
			after = tx + ui.width(Font.SMALL, one.text) + ui.p(12);
		}
		return warned;
	}

	/** Below each keyframe all of its numbers, where the row is high enough and the next one leaves room for them. */
	private void numbers(Ui ui, Studio studio, Track track, float[] xs, float middle, boolean seen) {
		for (int i = 0; i < xs.length; i++) {
			if (xs[i] < left - ui.p(12) || xs[i] > right + ui.p(24)) continue;
			Key key = track.keys().get(i);
			String all = Say.numbers(track, key);
			float x = Math.round(xs[i]) - ui.p(6), room = (i + 1 < xs.length ? xs[i + 1] - ui.p(12) : right + ui.p(24)) - x;
			if (ui.width(Font.SMALL, all) <= room) ui.text(Font.SMALL, x, middle, studio.picks().has(key.id()) ? TEXT : seen ? DETAIL : GRAY_600, all);
		}
	}

	/** Slanted lines over a row that is locked: here nothing can be taken hold of. */
	private void hatch(Ui ui, float top) {
		ImDrawList d = ui.list();
		float from = left - ui.p(12), to = right + ui.p(24), step = ui.p(12);
		for (float x = from - row; x < to; x += step) d.addLine(x, top + row, x + row, top, alpha(GRAY_400, 90), 1);
	}

	/** A word about a part of a lane. */
	private record Said(float from, float to, String text) {}

	/** What an AI moves glides to its new place, so that one can follow with the eyes. */
	private double glide(Ui ui, Key key) {
		Double at = glides.get(key.id());
		if (at == null || ui.isStill() || drag != Drag.NONE || !ai.contains(key.id()) || Math.abs(at - key.t()) < 1e-4) {
			glides.put(key.id(), key.t());
			return key.t();
		}
		double next = at + (key.t() - at) * (1 - Math.exp(-12 * ImGui.getIO().getDeltaTime()));
		glides.put(key.id(), next);
		return next;
	}

	/** The keyframe under the mouse. The one on top counts. */
	private @Nullable UUID over(Ui ui, Studio studio, Scene scene) {
		float mx = ui.mouseX(), my = ui.mouseY(), near = ui.p(9);
		if (my < lanesTop || my >= lanesBottom || mx < left - near) return null;
		int i = (int) ((my - lanesTop + scroll) / row);
		if (i < 0 || i >= scene.tracks().size() || Math.abs(my - middle(i)) > ui.p(12) || studio.rows().isLocked(scene.tracks().get(i).id())) return null;
		UUID best = null;
		float least = near;
		for (Key key : scene.tracks().get(i).keys()) {
			float far = Math.abs(mx - studio.axis().x(key.t()));
			if (far <= least) {
				least = far;
				best = key.id();
			}
		}
		return best;
	}

	private void mouse(Ui ui, Studio studio, Scene scene, @Nullable UUID over, Flow.@Nullable Warning warned) {
		Axis axis = studio.axis();
		Picks picks = studio.picks();
		float edge = ui.p(12), mx = ui.mouseX(), my = ui.mouseY();
		ui.hit("lanes", left - edge, lanesTop, right - left + 2 * edge, lanesBottom - lanesTop);
		boolean hovered = ui.hovered;
		int under = (int) Math.floor((my - lanesTop + scroll) / row);
		if (hovered && under >= 0 && under < scene.tracks().size() && studio.rows().isLocked(scene.tracks().get(under).id())) ui.tip(say("row.locked.tip"));
		else if (over == null && warned != null) ui.tip(say("warning." + warned.kind() + ".hint"));
		if (hovered && over != null) ui.pointer(Pointer.HAND);
		if (ImGui.isItemActivated()) {
			pressX = mx;
			pressY = my;
			moved = false;
			if (over != null) {
				if (ImGui.isMouseDoubleClicked(0)) {
					Track track = scene.trackOf(over);
					Key key = track == null ? null : track.key(over);
					if (key != null) {
						studio.clock().pause();
						studio.clock().seek(key.t());
					}
				}
				if (ui.shift) picks.toggle(over);
				else if (!picks.has(over)) picks.only(List.of(over));
				if (picks.has(over)) {
					drag = Drag.KEYS;
					pressed = over;
					Track track = scene.trackOf(over);
					Key key = track == null ? null : track.key(over);
					pressTime = key == null ? 0 : key.t();
				}
			} else {
				drag = Drag.BOX;
				bare = picks.keys().isEmpty() && picks.track() == null;
				before = ui.shift ? new HashSet<>(picks.keys()) : Set.of();
				if (!ui.shift) picks.clear();
			}
		}
		if (hovered && ImGui.isMouseClicked(2)) {
			drag = Drag.PAN;
			lastX = mx;
		}
		if (hovered && ImGui.isMouseClicked(1)) {
			int i = (int) ((my - lanesTop + scroll) / row);
			menuTrack = i >= 0 && i < scene.tracks().size() ? scene.tracks().get(i).id() : null;
			menuTime = Math.max(0, Axis.frame(axis.at(mx), scene.begins(), scene.fps()));
			if (over != null) {
				if (!picks.has(over)) picks.only(List.of(over));
				ui.open("keymenu", mx, my);
			} else if (menuTrack != null) {
				ui.open("lanemenu", mx, my);
			}
		}
		boolean holds = ImGui.isMouseDown(0);
		if ((drag == Drag.KEYS || drag == Drag.BOX) && !moved) moved = Math.abs(mx - pressX) >= ui.p(3) || drag == Drag.BOX && Math.abs(my - pressY) >= ui.p(3);
		switch (drag) {
			case KEYS -> keys(ui, studio, holds);
			case BOX -> box(ui, studio, scene, holds);
			case PAN -> {
				axis.scroll(-axis.seconds(mx - lastX));
				lastX = mx;
				if (!ImGui.isMouseDown(2)) drag = Drag.NONE;
			}
			default -> {}
		}
	}

	/** Moves what is picked. It is shown at once and sent when the mouse lets go, as one step. */
	private void keys(Ui ui, Studio studio, boolean holds) {
		Desk desk = studio.desk();
		if (desk == null || pressed == null) {
			drop(studio);
			return;
		}
		if (!moved) {
			if (!holds) {
				// A click on one of many picks only that one.
				if (!ui.shift && studio.picks().keys().size() > 1) studio.picks().only(List.of(pressed));
				drop(studio);
			}
			return;
		}
		ui.pointer(Pointer.SIDEWAYS);
		desk.drag(null);
		Scene scene = desk.scene();
		if (scene == null || scene.trackOf(pressed) == null) {
			drop(studio);
			return;
		}
		double t = Axis.frame(pressTime + studio.axis().seconds(ui.mouseX() - pressX), scene.begins(), scene.fps());
		// A copy can also stand beside the one it is taken from, so that one pulls as well.
		if (copies != ui.alt) last = List.of();
		copies = ui.alt;
		t = snap(ui, studio, scene, t, copies ? Set.of() : studio.picks().keys());
		List<Desk.Put> next = copies ? studio.picks().copied(scene, t - pressTime) : studio.picks().moved(scene, t - pressTime);
		if (next != null) last = next;
		if (!holds) {
			List<Desk.Put> all = last;
			drop(studio);
			if (copies) {
				if (!all.isEmpty()) studio.put(all);
				return;
			}
			boolean same = all.stream().allMatch(one -> {
				Track track = scene.track(one.track());
				Key key = track == null || one.id() == null ? null : track.key(one.id());
				return key != null && key.t() == one.t();
			});
			if (!same) desk.put(all).exceptionally(_ -> List.of());
			return;
		}
		if (last.isEmpty()) return;
		desk.hold(last);
		if (!Double.isNaN(snapped)) ui.down(Math.round(studio.axis().x(snapped)), rulerTop, lanesBottom - rulerTop, BLUE_900);
		int at = 0;
		List<Picks.Picked> all = studio.picks().in(scene);
		for (int i = 0; i < all.size(); i++) if (all.get(i).key().id().equals(pressed)) at = i;
		Desk.Put own = last.get(Math.min(at, last.size() - 1));
		int row = 0;
		for (int i = 0; i < scene.tracks().size(); i++) if (scene.tracks().get(i).id().equals(own.track())) row = i;
		bubble(ui, studio.axis().x(own.t()), middle(row) - ui.p(16), copies ? say("copy.now", Times.code(own.t(), scene.fps())) : Times.code(own.t(), scene.fps()));
	}

	/** The nearest thing worth meeting: the playhead, a keyframe of any track, a marker, the ends of the video. With Control or Command nothing pulls. */
	private double snap(Ui ui, Studio studio, Scene scene, double t, Set<UUID> without) {
		snapped = Double.NaN;
		if (ui.control) return t;
		List<Double> all = new ArrayList<>(List.of(studio.clock().time(), 0.0));
		if (scene.in() != null) all.add(scene.in());
		if (scene.out() != null) all.add(scene.out());
		for (Track track : scene.tracks()) for (Key key : track.keys()) if (!without.contains(key.id())) all.add(key.t());
		studio.markers().values().forEach(some -> some.forEach(one -> all.add(Axis.frame(one, scene.begins(), scene.fps()))));
		double least = studio.axis().seconds(ui.p(6)), best = t;
		for (double one : all) {
			if (Math.abs(one - t) < least) {
				least = Math.abs(one - t);
				best = snapped = one;
			}
		}
		return best;
	}

	/** Picks everything in a box. */
	private void box(Ui ui, Studio studio, Scene scene, boolean holds) {
		if (!moved) {
			if (!holds) {
				if (!ui.shift && before.isEmpty()) studio.picks().clear();
				// In many programs for videos a click anywhere below the ruler goes to that moment. Whoever has something picked wants to let go of it first, and keeps the moment.
				if (bare && !ui.shift) studio.go(studio.axis().at(Math.clamp(pressX, left, right)));
				drop(studio);
			}
			return;
		}
		float x0 = Math.min(pressX, ui.mouseX()), x1 = Math.max(pressX, ui.mouseX()), y0 = Math.max(lanesTop, Math.min(pressY, ui.mouseY())), y1 = Math.min(lanesBottom, Math.max(pressY, ui.mouseY()));
		Set<UUID> in = new HashSet<>(before);
		for (int i = 0; i < scene.tracks().size(); i++) {
			float mid = middle(i);
			if (mid + ui.p(5) < y0 || mid - ui.p(5) > y1 || studio.rows().isLocked(scene.tracks().get(i).id())) continue;
			for (Key key : scene.tracks().get(i).keys()) {
				float x = studio.axis().x(key.t());
				if (x >= x0 - ui.p(3) && x <= x1 + ui.p(3)) in.add(key.id());
			}
		}
		studio.picks().only(in);
		ui.rect(x0, y0, x1 - x0, y1 - y0, alpha(BLUE_900, 45), 0);
		ui.frame(x0, y0, x1 - x0, y1 - y0, BLUE_900, 0);
		if (!holds) drop(studio);
	}

	/** The time of what is dragged. */
	private static void bubble(Ui ui, float x, float bottom, String text) {
		ImDrawList top = ImGui.getForegroundDrawList();
		float w = ui.width(Font.BOLD, text) + ui.p(20), h = ui.p(28), bx = Math.round(Math.clamp(x - w / 2, 0, ui.width() - w)), by = Math.round(bottom - h);
		top.addRectFilled(bx, by, bx + w, by + h, GRAY_800, ui.p(RADIUS));
		ui.text(top, Font.BOLD, bx + ui.p(10), by + h / 2, GRAY_25, text);
	}

	private void playhead(Ui ui, Studio studio, Scene scene) {
		float x = Math.round(studio.axis().x(studio.clock().time()));
		if (studio.clock().isPlaying()) studio.axis().follow(studio.clock().time());
		if (x < left - 1 || x > right + 1) return;
		// Its time stands on it, above everything that is there.
		String now = Times.code(studio.clock().time(), scene.fps());
		float w = ui.width(Font.SMALL, "00:00:00:00") + ui.p(14), h = ui.p(18), top = rulerTop + ui.p(roomy ? 3 : 1), edge = ui.p(12), px = Math.round(Math.clamp(x - w / 2, left - edge, Math.max(left - edge, right + edge - w)));
		ui.down(x - Math.max(1, ui.p(1)), top + h, lanesBottom - top - h, alpha(GRAY_25, 160));
		ui.rect(x, top + h - ui.p(2), Math.max(1, ui.p(1.5)), lanesBottom - top - h + ui.p(2), INK, 0);
		ui.rect(px, top, w, h, INK, 4);
		ui.list().addTriangleFilled(x - ui.p(5), top + h - 1, x + ui.p(6), top + h - 1, x + 0.5F, top + h + ui.p(5), INK);
		ui.textCentered(Font.SMALL, px, w, top + h / 2, GRAY_25, now);
	}

	/** Where one is in a list of tracks that is longer than its place. */
	private void bar(Ui ui, Scene scene, Layout.Box box, float room) {
		float all = row * scene.tracks().size() + (roomy ? ui.p(Layout.ADD) : 0);
		if (all <= room + 1) return;
		float h = Math.max(ui.p(24), room * room / all), y = lanesTop + (room - h) * scroll / (all - room);
		ui.rect(box.right() - ui.p(8), y, ui.p(5), h, GRAY_400, 2.5);
	}

	// ---- the names of the tracks

	private void headers(Ui ui, Studio studio, Scene scene, Layout.Box box) {
		ImDrawList d = ui.list();
		float x = box.x(), w = left - ui.p(12) - x;
		d.pushClipRect(x, lanesTop, x + w, lanesBottom, true);
		for (int i = 0; i < scene.tracks().size(); i++) {
			Track track = scene.tracks().get(i);
			float top = Math.round(lanesTop + row * i - scroll), above = Math.max(top, lanesTop), below = Math.min(top + row, lanesBottom);
			if (below <= above) continue;
			ui.enter(track.id().toString());
			header(ui, studio, scene, track, x, top, w, above, below, middle(i));
			ui.leave();
		}
		if (drag == Drag.ORDER) order(ui, studio, scene, x, w);
		if (drag == Drag.HEIGHT) pull(ui);
		float y = lanesTop + row * scene.tracks().size() - scroll + ui.p(6);
		if (roomy && y + ui.p(26) <= lanesBottom + ui.p(2)) addButton(ui, x + ui.p(16), y);
		d.popClipRect();
	}

	/** The name of a row with everything that can be done with it as a whole. What is on or off is always there, in the same place in every row. */
	private void header(Ui ui, Studio studio, Scene scene, Track track, float x, float top, float w, float above, float below, float mid) {
		Rows rows = studio.rows();
		boolean on = track.id().equals(studio.picks().track()), seen = rows.isSeen(track), locked = rows.isLocked(track.id()), only = rows.isAlone(track.id());
		if (ui.hitBelow("header", x, above, w, below - above) && !moved) studio.picks().track(track.id());
		boolean over = ui.hovered && drag == Drag.NONE;
		if (ImGui.isItemActivated() && drag == Drag.NONE) {
			drag = Drag.ORDER;
			carried = track.id();
			pressY = ui.mouseY();
			moved = false;
		}
		if (over && ImGui.isMouseClicked(1)) {
			menuTrack = track.id();
			ui.open("trackmenu", ui.mouseX(), ui.mouseY());
		}
		boolean carries = moved && track.id().equals(carried);
		if (on || over || carries) ui.rect(x, top + ui.p(1), w, row - ui.p(1), on || carries ? GRAY_200 : GRAY_75, 0);
		if (on) ui.rect(x, top + ui.p(1), ui.p(3), row - ui.p(1), BLUE_900, 0);
		boolean fits = mid - ui.p(12) >= lanesTop - ui.p(2) && mid + ui.p(12) <= lanesBottom + ui.p(4);
		float eye = ui.p(roomy ? 26 : 22), h = Math.min(ui.p(26), row - ui.p(2)), y = mid - h / 2;
		if (fits) {
			if (ui.button("on", x + ui.p(6), y, eye, h, track.enabled() ? Sign.EYE : Sign.EYE_OFF, track.enabled() ? Look.FAINT : Look.QUIET, true) && studio.desk() != null) studio.desk().enable(track.id(), !track.enabled());
			ui.tip(say(track.enabled() ? "tip.row.off" : "tip.row.on"));
		}
		float nx = x + ui.p(10) + eye;
		ui.rect(nx, mid - ui.p(8), ui.p(4), ui.p(16), seen ? rgb(track.color()) : GRAY_500, 2);
		nx += ui.p(roomy ? 12 : 10);
		float from = roomy ? buttons(ui, studio, track, nx, x + w, y, h, fits, on || over) : signs(ui, x + w - ui.p(4), mid, only, locked);
		ui.text(Font.REGULAR, nx, mid, seen ? on ? INK : TEXT : GRAY_500, ui.fit(Font.REGULAR, Say.track(track), from - nx - ui.p(6)));
		if (tall) {
			String detail = Say.about(studio, track);
			ui.text(Font.SMALL, nx, mid + ui.p(18), DETAIL, ui.fit(Font.SMALL, detail, x + w - nx - ui.p(8)));
		}
		// The lower edge, for the height of all rows.
		if (below == top + row) {
			ui.hit("edge", x, below - ui.p(3), w, ui.p(5));
			if (ui.hovered) ui.pointer(Pointer.UPDOWN);
			if (ui.hovered && ImGui.isMouseDoubleClicked(0)) {
				HEIGHTS[roomy ? 0 : 1] = roomy ? Layout.ROW : Layout.ROW_COMPACT;
				drag = Drag.NONE;
			} else if (ImGui.isItemActivated()) {
				drag = Drag.HEIGHT;
				pressY = ui.mouseY();
				heightBefore = HEIGHTS[roomy ? 0 : 1];
				pressed = track.id();
				pressRow = scene.tracks().indexOf(track);
			}
		}
	}

	private int pressRow;

	/** From the right to the left: more, the next keyframe, one more, the one before, locked, only this one. Gives where they begin. */
	private float buttons(Ui ui, Studio studio, Track track, float name, float right, float y, float h, boolean fits, boolean lit) {
		Rows rows = studio.rows();
		boolean locked = rows.isLocked(track.id()), only = rows.isAlone(track.id()), camera = track.kind() == Kind.CAMERA;
		// Where there is little room, words are only where they say something that is not always so.
		String usual = say("key.add"), view = say("key.add.view"), add = studio.putsView(track) ? view : usual, alone = say("row.only");
		boolean words = beside || camera;
		// As wide for both words: a click changes them, and a second one must not hit the button beside it.
		float wide = camera ? Math.max(ui.signedWidth(Font.SMALL, usual), ui.signedWidth(Font.SMALL, view)) : ui.signedWidth(Font.SMALL, usual);
		float each = ui.p(20), bw = words ? Math.min(ui.p(150), wide - ui.p(8)) : ui.p(26), aw = ui.width(Font.SMALL, alone) + ui.p(14), lw = ui.p(24);
		float more = right - ui.p(26), next = more - each, plus = next - bw, previous = plus - each, lock = previous - ui.p(4) - lw, single = lock - aw;
		if (!fits) return single;
		if (ui.button("more", more, y, ui.p(24), h, Sign.MORE, Look.QUIET, true)) {
			menuTrack = track.id();
			ui.open("trackmenu", more, y + h);
		}
		ui.tip(say("tip.track.more"));
		if (ui.button("next", next, y, each, h, Sign.RIGHT, lit ? Look.QUIET : Look.FAINT, studio.hasMore(track, true))) studio.leap(List.of(track), true);
		ui.tip(say("tip.row.next"));
		boolean takes = studio.takesMore(track);
		Look look = lit ? Look.QUIET : Look.FAINT;
		if (words ? ui.button("add", plus, y, bw, h, Sign.ADD, add, look, takes) : ui.button("add", plus, y, bw, h, Sign.ADD, look, takes)) {
			studio.picks().track(track.id());
			studio.putKey(track);
		}
		ui.tip(say("tip.key." + studio.adds(track)));
		if (ui.button("previous", previous, y, each, h, Sign.LEFT, lit ? Look.QUIET : Look.FAINT, studio.hasMore(track, false))) studio.leap(List.of(track), false);
		ui.tip(say("tip.row.previous"));
		if (ui.button("lock", lock, y, lw, h, locked ? Sign.LOCK : Sign.UNLOCKED, locked ? Look.PICKED : Look.FAINT, true)) studio.lock(track, !locked);
		ui.tip(say(locked ? "tip.row.unlock" : "tip.row.lock"));
		if (ui.button("only", single, y, aw, h, alone, only ? Look.PICKED : Look.FAINT, true)) studio.alone(track, ui.alt);
		ui.tip(say(only ? "tip.row.only.on" : "tip.row.only"));
		// Rather the name than one more button. The menu of the row has it in any case.
		float graph = single - ui.p(26);
		if (!GraphView.has(track) || graph - name < ui.p(58)) return single;
		if (ui.button("graph", graph, y, ui.p(24), h, "", Look.FAINT, true)) {
			graphs.openedAt(graph + ui.p(12) - (right - (left - ui.p(12))));
			studio.openGraph(track);
		}
		Shapes.ease(ui.list(), Ease.Shape.GENTLE, graph + ui.p(5), y + h / 2 - ui.p(5), ui.p(14), ui.p(10), lit || ui.hovered ? INK : DETAIL, ui.p(1.6));
		ui.tip(say("graph.open.tip"));
		return graph;
	}

	/** In the compact layout there is only room for what is not as usual. */
	private float signs(Ui ui, float right, float mid, boolean only, boolean locked) {
		float x = right;
		if (locked) ui.smallSign(Sign.LOCK, (x -= ui.p(18)) + ui.p(9), mid, INK);
		if (only) {
			String text = say("row.only");
			x -= ui.width(Font.SMALL, text) + ui.p(6);
			ui.text(Font.SMALL, x, mid, INK, text);
		}
		return x;
	}

	/** Carries a row to another place. A line shows where it goes. */
	private void order(Ui ui, Studio studio, Scene scene, float x, float w) {
		Track track = carried == null ? null : scene.track(carried);
		if (track == null) {
			drop(studio);
			return;
		}
		moved |= Math.abs(ui.mouseY() - pressY) >= ui.p(5);
		boolean holds = ImGui.isMouseDown(0);
		if (moved) {
			ui.pointer(Pointer.UPDOWN);
			if (ui.mouseY() < lanesTop + ui.p(8)) scroll -= ui.p(3);
			if (ui.mouseY() > lanesBottom - ui.p(8)) scroll += ui.p(3);
			int count = scene.tracks().size(), from = scene.tracks().indexOf(track), slot = Math.clamp(Math.round((ui.mouseY() - lanesTop + scroll) / row), 0, count), to = slot > from ? slot - 1 : slot;
			float y = Math.clamp(Math.round(lanesTop + row * slot - scroll), lanesTop + ui.p(1), lanesBottom - ui.p(2));
			if (to != from) ui.rect(x, y - ui.p(1), w, ui.p(3), BLUE_900, 1.5);
			if (!holds && to != from && studio.desk() != null) studio.desk().order(track.id(), to);
		}
		if (!holds) drop(studio);
	}

	/** Pulls the lower edge of a row. All rows get this height, and the edge stays below the mouse. */
	private void pull(Ui ui) {
		ui.pointer(Pointer.UPDOWN);
		height(!roomy, heightBefore + (ui.mouseY() - pressY) / ui.p(100) * 100 / (pressRow + 1));
		if (!ImGui.isMouseDown(0)) {
			drag = Drag.NONE;
			pressed = null;
		}
	}

	/** Which tick of the recording is seen, and one step to either side. */
	private void ticks(Ui ui, Studio studio, float x, float mid) {
		float bw = ui.p(48), h = ui.p(beside ? 28 : 24), room = ui.p(60);
		boolean on = studio.tick() >= 0;
		if (ui.button("tickon", x + bw + room, mid - h / 2, bw, h, say("tick.on"), Look.QUIET, on)) studio.step(true);
		ui.tip(say("tip.tick.forward", Say.key(Keys.Action.TICK_FORWARD)));
		if (on) {
			// Its last digits matter most, so a long number stands alone.
			String now = say("tick.now", studio.tick());
			if (ui.width(Font.SMALL, now) > room - ui.p(4)) now = Long.toString(studio.tick());
			ui.textCentered(Font.SMALL, x + bw, room, mid, DETAIL, ui.fit(Font.SMALL, now, room - ui.p(4)));
		}
		if (ui.button("tickback", x, mid - h / 2, bw, h, say("tick.back"), Look.QUIET, on)) studio.step(false);
		ui.tip(say("tip.tick.back", Say.key(Keys.Action.TICK_BACK)));
	}

	private void addButton(Ui ui, float x, float y) {
		float w = ui.signedWidth(Font.SMALL, say("track.add"));
		if (ui.button("addtrack", x, y, w, ui.p(26), Sign.ADD, say("track.add"), Look.PLAIN, true)) ui.open(AddMenu.ID, x, y);
	}

	// ---- below the lanes

	private void foot(Ui ui, Studio studio, Layout.Box box) {
		float mid = box.bottom() - ui.p(17);
		ui.across(box.x(), lanesBottom, box.w(), GRAY_200);
		ui.rect(box.x(), lanesBottom + 1, box.w(), box.bottom() - lanesBottom - 1, GRAY_50, 0);
		if (graph == null && seen != null && lanesTop + row * seen.tracks().size() - scroll + ui.p(32) > lanesBottom + ui.p(2)) addButton(ui, box.x() + ui.p(12), mid - ui.p(13));
		if (beside) {
			// In the same line as the steps of the track names, so that it reads as one thing.
			float pw = ui.p(48), px = left - ui.p(18) - pw;
			ui.textRight(Font.SMALL, px - ui.p(2), mid, DETAIL, say("pace"));
			pace(ui, studio, px, mid, pw);
		} else {
			ticks(ui, studio, box.x() + ui.p(118), mid);
		}
		Axis axis = studio.axis();
		double set = ui.slider("zoom", left, mid, ui.p(140), axis.closeness());
		if (!Double.isNaN(set)) axis.closeness(set, studio.clock().time());
		ui.tip(say("tip.zoom"));
		ui.text(Font.SMALL, left + ui.p(150), mid, DETAIL, say("zoom"));
		if (!axis.isWhole()) {
			float x = left + ui.p(200), w = ui.buttonWidth(Font.SMALL, say("zoom.whole"));
			if (ui.button("whole", x, mid - ui.p(12), w, ui.p(24), say("zoom.whole"), Look.QUIET, true)) axis.whole();
		}
		// How far the world is behind, only when somebody has to wait.
		if (!studio.isShown() && studio.replay() != null) ui.text(Font.SMALL, left + ui.p(axis.isWhole() ? 210 : 290), mid, DETAIL, say("moving"));
		float x = box.right() - ui.p(24);
		for (Way way : new Way[] {Way.HOLD, Way.HERMITE, Way.LINEAR, Way.SMOOTH}) {
			String text = Say.way(way);
			ui.textRight(Font.SMALL, x, mid, DETAIL, text);
			x -= ui.width(Font.SMALL, text) + ui.p(12);
			Shapes.key(ui.list(), way, x, mid, ui.p(4), DETAIL, 0);
			x -= ui.p(20);
		}
		if (ai.isEmpty()) return;
		String text = say("legend.ai");
		ui.textRight(Font.SMALL, x, mid, DETAIL, text);
		ui.list().addCircle(x - ui.width(Font.SMALL, text) - ui.p(12), mid, ui.p(4.5), ORANGE_1000, 0, ui.p(1.6));
	}

	// ---- menus

	private void menus(Ui ui, Studio studio, Scene scene) {
		float w = ui.p(230);
		Picks picks = studio.picks();
		if (ui.beginPopup("keymenu", w, ui.menuHeight(8))) {
			int i = 0;
			for (Way way : Way.values()) if (ui.item(i++, w, Say.way(way), "", true)) studio.way(way);
			if (ui.item(i++, w, say("menu.copy"), "", true)) studio.copyPicked();
			if (ui.item(i++, w, say("menu.cut"), "", true)) {
				studio.copyPicked();
				studio.removePicked();
			}
			if (ui.item(i++, w, say("menu.go"), "", picks.keys().size() == 1)) picks.in(scene).stream().findFirst().ifPresent(one -> {
				studio.clock().pause();
				studio.clock().seek(one.key().t());
			});
			if (ui.item(i, w, say("menu.delete"), Say.key(Keys.Action.DELETE), true)) studio.removePicked();
			ui.endPopup();
		}
		Track track = menuTrack == null ? null : scene.track(menuTrack);
		if (ui.beginPopup("lanemenu", w, ui.menuHeight(2))) {
			if (ui.item(0, w, say(track != null && studio.putsView(track) ? "menu.view_here" : "menu.key_here"), "", track != null && !studio.rows().isLocked(track.id())) && track != null) studio.putKey(track, menuTime);
			if (ui.item(1, w, say("menu.paste_here"), "", studio.hasClip())) {
				studio.go(menuTime);
				studio.paste();
			}
			ui.endPopup();
		}
		if (ui.beginPopup("trackmenu", w, ui.menuHeight(roomy ? 8 : 7))) {
			Desk desk = studio.desk();
			if (track != null && desk != null) {
				int at = scene.tracks().indexOf(track);
				boolean locked = studio.rows().isLocked(track.id()), only = studio.rows().isAlone(track.id());
				if (ui.item(0, w, say(track.enabled() ? "menu.track.off" : "menu.track.on"), "", true)) desk.enable(track.id(), !track.enabled());
				if (ui.item(1, w, say(only ? "row.only.all" : "menu.track.only"), "", true)) {
					if (only) studio.showAllRows();
					else studio.alone(track, true);
				}
				if (ui.item(2, w, say(locked ? "menu.track.unlock" : "menu.track.lock"), "", true)) studio.lock(track, !locked);
				if (ui.item(3, w, say("menu.track.settings"), "", true)) picks.track(track.id());
				if (ui.item(4, w, say("menu.track.up"), "", at > 0)) desk.order(track.id(), at - 1);
				if (ui.item(5, w, say("menu.track.down"), "", at + 1 < scene.tracks().size())) desk.order(track.id(), at + 1);
				if (ui.item(6, w, say("menu.track.remove"), "", !locked)) desk.removeTrack(track.id());
				if (roomy && ui.item(7, w, say("graph.open"), "", GraphView.has(track))) studio.openGraph(track);
			}
			ui.endPopup();
		}
		if (ui.beginPopup("rulermenu", w, ui.menuHeight(5))) {
			if (ui.item(0, w, say("menu.in"), Say.key(Keys.Action.MARK_IN), true)) at(studio, () -> studio.mark(true));
			if (ui.item(1, w, say("menu.out"), Say.key(Keys.Action.MARK_OUT), true)) at(studio, () -> studio.mark(false));
			if (ui.item(2, w, say("menu.range.clear"), "", scene.in() != null || scene.out() != null) && studio.desk() != null) studio.desk().range(null, null);
			if (ui.item(3, w, say("menu.marker"), Say.key(Keys.Action.MARKER), true)) at(studio, studio::marker);
			if (ui.item(4, w, say("menu.start"), "", studio.flow() != null) && studio.flow() != null && studio.desk() != null) studio.desk().start(Math.round(studio.flow().tick(menuTime)));
			ui.endPopup();
		}
		Facts.Marker marker = menuMarker;
		if (marker != null) {
			if (ui.beginPopup("markermenu", w, ui.menuHeight(2))) {
				if (ui.item(0, w, say("menu.marker.rename"), "", true)) ui.open("markername", ui.popupX(), ui.popupY());
				if (ui.item(1, w, say("menu.marker.remove"), "", true)) studio.removeMarker(marker);
				ui.endPopup();
			}
			if (ui.beginPopup("markername", w, ui.p(48))) {
				if (!ui.isTyping("marker")) ui.type("marker", marker.label() == null ? "" : marker.label());
				String typed = ui.typed("marker", ui.popupX() + ui.p(8), ui.popupY() + ui.p(8), w - ui.p(16), ui.p(32), Font.REGULAR);
				if (typed != null) studio.renameMarker(marker, typed.strip());
				if (ui.isTyped()) ui.closePopup();
				ui.endPopup();
			}
		}
		AddMenu.draw(ui, studio);
	}

	private void at(Studio studio, Runnable then) {
		studio.go(menuTime);
		then.run();
	}
}
