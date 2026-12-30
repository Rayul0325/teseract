package teseract.editor;

import static teseract.editor.Say.say;
import static teseract.editor.ui.Theme.*;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import teseract.editor.model.Axis;
import teseract.editor.model.Desk;
import teseract.editor.model.Ease;
import teseract.editor.model.Field;
import teseract.editor.model.Keys;
import teseract.editor.model.Kind;
import teseract.editor.model.Picks;
import teseract.editor.model.Scene.Key;
import teseract.editor.model.Scene.Track;
import teseract.editor.model.Scene;
import teseract.editor.model.Times;
import teseract.editor.model.Tint;
import teseract.editor.model.Value;
import teseract.editor.model.Way;
import teseract.editor.ui.Ui.Change;
import teseract.editor.ui.Ui.Font;
import teseract.editor.ui.Ui.Look;
import teseract.editor.ui.Ui.Phase;
import teseract.editor.ui.Ui;

/** The right side: the values of what is picked, and below them who did what. */
final class Inspector {
	private static final String[] ANCHORS = {"head", "body", "root"};

	private final CurveView curve = new CurveView();
	private float x, w;
	/** The day that somebody has written behind a time of day. */
	private @Nullable Long typedDays;
	/** The room for the names of fields, in pixels. */
	private float names;
	private final Colors colors = new Colors();
	private final LookPanel looks = new LookPanel();
	/** Without anything picked: how the world looks, and not the rest of the scene. */
	private boolean showsLook;

	void draw(Ui ui, Studio studio, Layout.Box box) {
		Scene scene = studio.scene();
		if (studio.takeLookWanted()) showsLook = true;
		ui.panel("inspector", box.x(), box.y(), box.w(), box.h(), GRAY_50);
		if (scene != null) {
			Desk desk = studio.desk();
			boolean ai = scene.aiTurn() != null;
			int foot = ai ? ui.p(48) : 0;
			x = box.x() + ui.p(16);
			w = box.w() - ui.p(32);
			float y = ui.beginScroll("values", box.x(), box.y(), box.w(), box.h() - foot) + ui.p(8);
			List<Picks.Picked> picked = studio.picks().in(scene);
			Track track = studio.picks().track() == null ? null : scene.track(studio.picks().track());
			ui.about(!picked.isEmpty() ? picked.stream().map(one -> one.key().id()).toList() : track != null ? track.id() : scene.id());
			if (!picked.isEmpty()) y = keys(ui, studio, scene, picked, y);
			else if (track != null) y = track(ui, studio, scene, track, y);
			else y = scene(ui, studio, scene, y);
			ui.endAbout();
			y = history(ui, studio, scene, y + ui.p(14));
			ui.endScroll(y + ui.p(8));
			if (ai) {
				boolean earlier = desk != null && desk.isEarlierAiTurn();
				// Another turn is another button: a press on the one before does not go on here.
				ui.about(String.valueOf(scene.aiTurn()));
				if (ui.button("undoai", x, box.bottom() - ui.p(40), w, ui.p(CONTROL), say(earlier ? "undo_ai.earlier" : "undo_ai"), Look.PLAIN, desk != null && desk.canUndoAiTurn())) studio.undoAiTurn();
				ui.tip(say(earlier ? "undo_ai.earlier.tip" : "undo_ai.tip"));
				ui.endAbout();
			}
		}
		ui.endPanel();
	}

	private float title(Ui ui, float y, String text) {
		return title(ui, y, text, w);
	}

	private float title(Ui ui, float y, String text, float room) {
		ui.text(Font.BOLD, x, y + ui.p(16), INK, ui.fit(Font.BOLD, text, room));
		return y + ui.p(38);
	}

	/** The way to the large graph, beside the title, so that it is seen without turning the wheel. Gives how much room it takes. */
	private float graph(Ui ui, Studio studio, Track track, float y) {
		// The compact layout has no room for it.
		if (EditorScreen.isCompact() || !GraphView.has(track)) return 0;
		// The same button leads back, at the same place.
		boolean open = track.equals(studio.graph());
		String text = say(open ? "graph.back" : "graph.open.short"), other = say(open ? "graph.open.short" : "graph.back");
		float bw = Math.max(ui.width(Font.SMALL, text), ui.width(Font.SMALL, other)) + ui.p(38), bx = x + w - bw, h = ui.p(26);
		if (ui.button("opengraph", bx, y + ui.p(3), bw, h, "", Look.PLAIN, true)) {
			if (open) studio.closeGraph();
			else studio.openGraph(track);
		}
		if (open) ui.smallSign(Ui.Sign.LEFT, bx + ui.p(16), y + ui.p(3) + h / 2, INK);
		else Shapes.ease(ui.list(), Ease.Shape.GENTLE, bx + ui.p(9), y + ui.p(11), ui.p(14), ui.p(10), INK, ui.p(1.6));
		ui.text(Font.SMALL, bx + ui.p(29), y + ui.p(3) + h / 2, INK, text);
		ui.tip(say(open ? "graph.back.tip" : "graph.open.tip"));
		return bw + ui.p(8);
	}

	/** A name on the left, room for a field on the right. Gives the x of the field. */
	private float label(Ui ui, float y, String text) {
		ui.text(Font.SMALL, x, y + ui.p(CONTROL) / 2F, DETAIL, ui.fit(Font.SMALL, text, names - ui.p(4)));
		return x + names;
	}

	// ---- keyframes

	private float keys(Ui ui, Studio studio, Scene scene, List<Picks.Picked> picked, float y) {
		Track track = picked.getFirst().track();
		Key first = picked.getFirst().key();
		boolean one = picked.size() == 1, same = picked.stream().allMatch(it -> it.track() == track);
		y = title(ui, y, one ? say("keyframe.of", Say.track(track)) : same ? say("keyframes.of", Say.track(track), picked.size()) : say("keyframes", picked.size()), w - graph(ui, studio, track, y));
		boolean kind = picked.stream().allMatch(it -> it.track().kind() == track.kind());
		// One keyframe alone does something else than two of them, and nobody can see that.
		if (one && track.keys().size() == 1) y = ui.paragraph(Font.SMALL, x, y - ui.p(8), w, DETAIL, say(track.kind().range ? "keyframe.one.range" : "keyframe.one")) + ui.p(8);
		List<String> all = new ArrayList<>(List.of(say("time")));
		if (kind && track.kind().slides()) for (Field field : track.kind().fields) all.add(Say.field(track.kind(), field, turnsAlong(track)));
		names = SlideRow.names(ui, w, all);
		double fps = scene.fps();
		float fx = label(ui, y, say("time"));
		Change time = ui.number("t", fx, y, x + w - fx, ui.p(CONTROL), "", first.t(), Times.code(first.t(), fps), (from, pixels) -> Math.max(0, Axis.frame(from + Math.rint(pixels / 4) / fps, scene.begins(), fps)), text -> Times.parseCode(text, fps));
		if (time != null) move(studio, time.by(), time.phase());
		ui.tip(say("tip.pull"));
		y += ui.p(40);
		if (kind) y = values(ui, studio, track, picked, y);
		// The last keyframe of a track leads nowhere, and nothing would change.
		boolean moves = picked.stream().anyMatch(it -> it.track().keys().size() > 1);
		if (moves) {
			moves = Groups.head(ui, "motion", say("group.motion"), "", x, y, w);
			y += ui.p(Groups.HIGH);
		}
		if (moves && picked.stream().anyMatch(it -> it.track().after(it.key()) != null)) y = ways(ui, studio, track, picked, y);
		// The large graph has the same shapes and curves beside it.
		if (moves && (!same || EditorScreen.isCompact() || !track.equals(studio.graph()))) y = curve.draw(ui, studio, picked, x, y, w);
		if (ui.button("delete", x, y, w, ui.p(30), one ? say("key.delete") : say("keys.delete", picked.size()))) studio.removePicked();
		return y + ui.p(30);
	}

	/** How it goes on to the next keyframe. */
	private float ways(Ui ui, Studio studio, Track track, List<Picks.Picked> picked, float y) {
		Key first = picked.getFirst().key();
		ui.text(Font.SMALL, x, y + ui.p(12), DETAIL, say(track.kind() == Kind.CAMERA ? "way.path" : "way"));
		y += ui.p(26);
		float each = (w - ui.p(4)) / 2;
		boolean mixed = picked.stream().anyMatch(it -> it.key().way() != first.way()), hold = Picks.hold(picked);
		// One choice out of four, as in the switches: on a dark ground, and what is chosen is raised.
		ui.rect(x, y, w, ui.p(68), GRAY_25, RADIUS);
		ui.frame(x, y, w, ui.p(68), GRAY_200, RADIUS);
		for (Way way : Way.values()) {
			float bx = x + ui.p(2) + way.ordinal() % 2 * each, by = y + ui.p(2) + way.ordinal() / 2 * ui.p(32);
			boolean on = !mixed && first.way() == way || hold && way == Way.HOLD;
			if (ui.button("way" + way, bx, by, each, ui.p(32), "", on ? Look.PICKED : Look.FAINT, true) && !on) studio.way(way);
			ui.tip(say("way." + way.key() + ".tip"));
			int ink = on ? INK : DETAIL;
			String text = Say.way(way);
			float start = bx + (each - ui.width(Font.SMALL, text) - ui.p(16)) / 2;
			Shapes.key(ui.list(), way, start + ui.p(5), by + ui.p(16), ui.p(4.5), ink, 0);
			ui.text(Font.SMALL, start + ui.p(16), by + ui.p(16), ink, text);
		}
		return y + ui.p(80);
	}

	/** Changes the time of what is picked, as dragging on the timeline does. */
	private static void move(Studio studio, double by, Phase phase) {
		Desk desk = studio.desk();
		if (desk == null) return;
		desk.drag(null);
		Scene scene = desk.scene();
		if (scene == null || phase == Phase.DROPPED) return;
		List<Desk.Put> all = studio.picks().moved(scene, by);
		if (all == null) {
			if (phase == Phase.DONE) studio.say(say("taken"), say("taken.hint"), true);
		} else if (phase == Phase.DONE) {
			desk.put(all).exceptionally(_ -> List.of());
		} else {
			desk.hold(all);
		}
	}

	/** Which numbers stand side by side, where they have no slider. */
	private static List<List<Integer>> rows(Kind kind) {
		return kind == Kind.CAMERA ? List.of(List.of(0, 1, 2), List.of(3, 4)) : List.of(List.of(0));
	}

	private float values(Ui ui, Studio studio, Track track, List<Picks.Picked> picked, float y) {
		Kind kind = track.kind();
		if (kind.isLook()) {
			String cannot = LookPanel.cannot();
			if (cannot != null) y = ui.paragraph(Font.SMALL, x, y, w, YELLOW_1100, cannot) + ui.p(10);
		}
		if (kind.isColor()) {
			Value now = picked.getFirst().key().value();
			label(ui, y, say("color"));
			Colors.Picked color = colors.draw(ui, "color", x + names, y, w - names, Tint.of(now), picked.stream().anyMatch(one -> !one.key().value().equals(now)));
			if (color != null && color.phase() == Phase.DROPPED && studio.desk() != null) studio.desk().drag(null);
			else if (color != null) studio.change((_, key) -> key.with(Tint.value(color.rgb())), color.phase() == Phase.DONE);
			return y + ui.p(40);
		}
		boolean along = turnsAlong(track);
		for (List<Integer> row : kind.slides() ? List.<List<Integer>>of() : rows(kind)) {
			boolean alone = row.size() == 1 && kind.fields.size() == 1;
			float fx = x, room = w;
			if (alone) {
				fx = label(ui, y, Say.field(kind, kind.fields.getFirst(), along));
				room = x + w - fx;
			}
			float each = (room - ui.p(6) * (row.size() - 1)) / row.size();
			for (int i = 0; i < row.size(); i++) {
				int at = row.get(i);
				Field field = kind.fields.get(at);
				double value = picked.getFirst().key().value().get(at);
				Change change = ui.number("v" + at, Math.round(fx + i * (each + ui.p(6))), y, Math.round(each), ui.p(CONTROL), alone ? "" : Say.field(kind, field, along), field, value, several(picked, at) ? say("several") : null);
				ui.tip(say("field." + field.name() + ".tip") + " " + say("tip.pull"));
				if (change != null) value(studio, kind, at, change);
			}
			y += ui.p(40);
		}
		if (kind.slides()) for (int at = 0; at < kind.fields.size(); at++) {
			slide(ui, studio, track, picked, at, along, y);
			y += ui.p(36);
		}
		if (kind == Kind.FOV) y = ownAngle(ui, studio, kind, picked, y);
		String unit = switch (kind) {
			case CAMERA -> say("unit.place");
			case TRACK_ENTITY, ORBIT, FOG -> say("unit.blocks");
			default -> null;
		};
		if (unit != null) y = ui.paragraph(Font.SMALL, x, y, w, DETAIL, unit) + ui.p(4);
		if (kind == Kind.CAMERA) y = along(ui, studio, y);
		return y + ui.p(4);
	}

	private static boolean turnsAlong(Track track) {
		JsonElement turns = track.settings().get("follow_rotation");
		return turns == null || turns.getAsBoolean();
	}

	private static boolean several(List<Picks.Picked> picked, int at) {
		double value = picked.getFirst().key().value().get(at);
		return picked.stream().anyMatch(one -> one.key().value().get(at) != value);
	}

	private void slide(Ui ui, Studio studio, Track track, List<Picks.Picked> picked, int at, boolean along, float y) {
		Kind kind = track.kind();
		Field field = kind.fields.get(at);
		Key first = picked.getFirst().key();
		double value = first.value().get(at);
		boolean several = several(picked, at), clock = kind == Kind.TIME_OF_DAY;
		typedDays = null;
		SlideRow.Moved moved = SlideRow.draw(ui, x, y, w, names, new SlideRow.Row(String.valueOf(at), Say.field(kind, field, along), field, value, several ? say("several") : clock ? field.show(value) + Say.days(track, first) : null, several, say("field." + field.name() + ".tip"),
				clock ? text -> {
					typedDays = Times.daysIn(text);
					return field.read(text, value);
				} : null));
		if (moved == null) return;
		Change change = moved.change();
		// The slider shows one day. Pulling the number itself goes on over midnight as far as somebody likes.
		if (clock && moved.slid()) clock(studio, old -> old + change.by(), null, change.phase());
		else if (clock && change.typed()) clock(studio, _ -> change.value(), typedDays, Phase.DONE);
		else value(studio, kind, at, change);
	}

	private static final List<String> WAYS = List.of("nearer", "higher", "right");
	/** How far each of them has been pulled since the mouse has it. */
	private final double[] pulled = new double[3];

	/** Three numbers that move the camera as somebody behind it would say it, and not along the axes of the world. They count from where it is, so they are 0 again afterwards. */
	private float along(Ui ui, Studio studio, float y) {
		ui.text(Font.SMALL, x, y + ui.p(12), DETAIL, ui.fit(Font.SMALL, say("move"), w));
		y += ui.p(26);
		float each = (w - ui.p(12)) / 3;
		for (int i = 0; i < 3; i++) {
			int at = i;
			Change change = ui.number("m" + i, Math.round(x + i * (each + ui.p(6))), y, Math.round(each), ui.p(CONTROL), say("move." + WAYS.get(i)), 0, Times.number(pulled[i], 2), (_, pixels) -> Math.rint(pixels * 5) / 100, Times::parseNumber);
			ui.tip(say("move." + WAYS.get(i) + ".tip") + " " + say("tip.pull"));
			if (change == null) continue;
			pulled[i] = change.phase() == Phase.DRAGS ? change.value() : 0;
			if (change.phase() == Phase.DROPPED) {
				if (studio.desk() != null) studio.desk().drag(null);
			} else {
				double by = change.value();
				studio.change((_, key) -> key.with(Kind.CAMERA.tidy(key.value().moved(at == 0 ? by : 0, at == 1 ? by : 0, at == 2 ? by : 0))), change.phase() == Phase.DONE);
			}
		}
		return y + ui.p(40);
	}

	/** The angle that the player has set for the game itself, for whoever wants the video to look as the game does. */
	private float ownAngle(Ui ui, Studio studio, Kind kind, List<Picks.Picked> picked, float y) {
		int own = net.minecraft.client.Minecraft.getInstance().options.fov().get();
		if (ui.button("ownfov", x, y, w, ui.p(30), say("fov.own", own + "°"), Look.PLAIN, picked.stream().anyMatch(one -> one.key().value().get(0) != own))) studio.change((_, key) -> key.with(new Value(kind.fields.getFirst().tidy(own))), true);
		ui.tip(say("fov.own.tip"));
		return y + ui.p(38);
	}

	/** Dragging changes all that is picked by the same amount, typing gives all of it the same value. */
	private static void value(Studio studio, Kind kind, int at, Change change) {
		Field field = kind.fields.get(at);
		if (change.phase() == Phase.DROPPED) {
			if (studio.desk() != null) studio.desk().drag(null);
			return;
		}
		studio.change((track, key) -> {
			double value = change.typed() ? change.value() : field.tidy(key.value().get(at) + change.by());
			return key.with(kind.fits(key.value().with(at, value), at));
		}, change.phase() == Phase.DONE);
	}

	/** A time of day was typed or picked on the slider. The sky must not run backwards for it, neither from the keyframe before nor to the one after. {@code clock} makes the new time out of the old one. */
	private static void clock(Studio studio, java.util.function.DoubleUnaryOperator clock, @Nullable Long days, Phase phase) {
		Desk desk = studio.desk();
		if (desk == null) return;
		// All is counted from what it was before the mouse came.
		desk.drag(null);
		Scene scene = desk.scene();
		if (scene == null || phase == Phase.DROPPED) return;
		Map<UUID, Double> now = new HashMap<>();
		for (Picks.Picked one : studio.picks().in(scene)) {
			Track track = one.track();
			Key before = track.before(one.key()), after = track.after(one.key());
			// The one after may get the same time in a moment.
			while (after != null && studio.picks().has(after.id())) after = track.after(after);
			Double from = before == null ? null : now.getOrDefault(before.id(), before.value().get(0));
			double old = one.key().value().get(0), first = track.keys().getFirst().value().get(0);
			// Whoever writes another day means that day and no other.
			boolean asks = days != null && days != track.days(one.key());
			double fits = Times.fit(clock.applyAsDouble(old), asks ? first + days * 24_000 : old, from, after == null ? null : after.value().get(0));
			if (Double.isNaN(fits) || asks && Times.day(fits) != Times.day(first) + days) {
				if (phase == Phase.DONE) studio.say(say("clock.none"), say("clock.none.hint"), true);
				return;
			}
			now.put(one.key().id(), one.track().kind().fields.getFirst().tidy(fits));
		}
		studio.change((_, key) -> key.with(key.value().with(0, now.getOrDefault(key.id(), key.value().get(0)))), phase == Phase.DONE);
	}

	// ---- a track

	private float track(Ui ui, Studio studio, Scene scene, Track track, float y) {
		Desk desk = studio.desk();
		if (desk == null) return y;
		names = ui.p(92);
		String kind = Say.kind(track.kind());
		y = title(ui, y, say("track.of", kind));
		y = ui.paragraph(Font.SMALL, x, y - ui.p(8), w, DETAIL, say("kind." + track.kind().key() + ".what")) + ui.p(8);
		float fx = label(ui, y, say("name"));
		String name = ui.name("trackname", fx, y, x + w - fx, ui.p(CONTROL), Say.track(track));
		if (name != null) desk.rename(track.id(), name);
		y += ui.p(40);
		label(ui, y, say("color"));
		float size = ui.p(16), gap = (x + w - fx - TRACKS.length / 2F * size) / (TRACKS.length / 2F - 1);
		gap = Math.min(gap, ui.p(12));
		for (int i = 0; i < TRACKS.length; i++) {
			float cx = fx + i % 5 * (size + gap), cy = y + ui.p(4) + i / 5 * (size + ui.p(8));
			if (ui.hit("color" + i, cx - ui.p(3), cy - ui.p(3), size + ui.p(6), size + ui.p(6))) desk.color(track.id(), TRACKS[i]);
			if (track.color() == TRACKS[i]) ui.frame(cx - ui.p(3), cy - ui.p(3), size + ui.p(6), size + ui.p(6), WHITE, 4);
			ui.rect(cx, cy, size, size, rgb(TRACKS[i]), 2);
		}
		y += ui.p(56);
		label(ui, y, say("works"));
		if (ui.toggle("enabled", fx, y + ui.p(16), track.enabled())) desk.enable(track.id(), !track.enabled());
		y += ui.p(40);
		int at = scene.tracks().indexOf(track);
		label(ui, y, say("order"));
		float half = (x + w - fx - ui.p(6)) / 2;
		if (ui.button("up", fx, y, half, ui.p(CONTROL), say("order.up"), Look.PLAIN, at > 0)) desk.order(track.id(), at - 1);
		ui.tip(say("order.tip"));
		if (ui.button("down", fx + half + ui.p(6), y, half, ui.p(CONTROL), say("order.down"), Look.PLAIN, at + 1 < scene.tracks().size())) desk.order(track.id(), at + 1);
		ui.tip(say("order.tip"));
		y += ui.p(40);
		y = settings(ui, studio, desk, track, y);
		if (ui.button("remove", x, y + ui.p(4), w, ui.p(30), say("track.remove"))) studio.removePicked();
		return y + ui.p(34);
	}

	private float settings(Ui ui, Studio studio, Desk desk, Track track, float y) {
		JsonObject now = track.settings();
		if (track.kind().hasTarget()) {
			UUID target = track.target();
			float fx = label(ui, y, say(track.kind() == Kind.ORBIT ? "around" : "target"));
			if (ui.button("target", fx, y, x + w - fx, ui.p(CONTROL), target == null ? say("around.place") : studio.name(target))) TargetPicker.open(ui, studio, x, y + ui.p(34), who -> desk.settings(track.id(), one("target_uuid", who.id().toString())));
			ui.tip(say("target.tip"));
			y += ui.p(40);
		}
		if (track.kind() == Kind.TRACK_ENTITY) {
			float fx = label(ui, y, say("anchor"));
			List<String> names = new ArrayList<>();
			for (String one : ANCHORS) names.add(say("anchor." + one));
			String anchor = now.get("anchor").getAsString();
			int picked = ui.choose("anchor", fx, y, x + w - fx, ui.p(CONTROL), say("anchor." + anchor), names);
			if (picked >= 0) desk.settings(track.id(), one("anchor", ANCHORS[picked]));
			y += ui.p(40);
			boolean turns = now.get("follow_rotation").getAsBoolean();
			fx = label(ui, y, say("follow_rotation"));
			if (ui.toggle("follow", fx, y + ui.p(16), turns)) {
				JsonObject some = new JsonObject();
				some.addProperty("follow_rotation", !turns);
				desk.settings(track.id(), some);
			}
			ui.tip(say("follow_rotation.tip"));
			y += ui.p(40);
		}
		if (track.kind() == Kind.ORBIT) {
			JsonElement center = now.get("center");
			if (center != null && !center.isJsonNull()) {
				float each = (w - ui.p(12)) / 3;
				String[] names = {"x", "y", "z"};
				for (int i = 0; i < 3; i++) {
					int at = i;
					Change change = ui.number("center" + i, Math.round(x + i * (each + ui.p(6))), y, Math.round(each), ui.p(CONTROL), names[i], Kind.CAMERA.fields.get(i), center.getAsJsonArray().get(i).getAsDouble(), null);
					if (change != null) setting(desk, track, change, value -> {
						JsonArray place = center.getAsJsonArray().deepCopy();
						place.set(at, new com.google.gson.JsonPrimitive(value));
						JsonObject some = new JsonObject();
						some.add("center", place);
						return some;
					});
				}
				y += ui.p(40);
			}
			if (ui.button("here", x, y, w, ui.p(30), say("around.here"), Look.PLAIN, studio.replay() != null)) center(studio, desk, track);
			ui.tip(say("around.here.tip"));
			y += ui.p(38);
			label(ui, y, say("start_angle"));
			SlideRow.Moved angle = SlideRow.draw(ui, x, y, w, names, new SlideRow.Row("angle", "", Kind.START_ANGLE, now.get("start_angle").getAsDouble(), null, false, say("start_angle.tip"), null));
			if (angle != null) setting(desk, track, angle.change(), value -> {
				JsonObject some = new JsonObject();
				some.addProperty("start_angle", value);
				return some;
			});
			y += ui.p(40);
		}
		if (track.kind() == Kind.WEATHER) y = LookPanel.falls(ui, studio, desk, track, x, y, w, names);
		if (track.kind() == Kind.CAMERA_SHAKE) {
			if (ui.button("seed", x, y, w, ui.p(30), say("seed.other"))) {
				JsonObject some = new JsonObject();
				some.addProperty("seed", new java.util.Random().nextInt(100_000));
				desk.settings(track.id(), some);
			}
			ui.tip(say("seed.tip"));
			y += ui.p(38);
		}
		return y;
	}

	private static JsonObject one(String name, String value) {
		JsonObject some = new JsonObject();
		some.addProperty(name, value);
		return some;
	}

	private interface Setting {
		JsonObject of(double value);
	}

	private static void setting(Desk desk, Track track, Change change, Setting setting) {
		if (change.phase() == Phase.DONE) {
			desk.drag(null);
			desk.settings(track.id(), setting.of(change.value()));
		} else if (change.phase() == Phase.DROPPED) {
			desk.drag(null);
		} else {
			desk.drag(scene -> scene.withTracks(scene.tracks().stream().map(one -> {
				if (!one.id().equals(track.id())) return one;
				JsonObject all = one.settings().deepCopy();
				setting.of(change.value()).entrySet().forEach(entry -> all.add(entry.getKey(), entry.getValue()));
				return new Track(one.id(), one.kind(), one.name(), one.color(), one.enabled(), all, one.keys());
			}).toList()));
		}
	}

	/** Around the place where the camera on the screen is now. */
	private static void center(Studio studio, Desk desk, Track track) {
		var at = net.minecraft.client.Minecraft.getInstance().gameRenderer.mainCamera().position();
		JsonArray place = new JsonArray();
		for (double one : new double[] {at.x, at.y, at.z}) place.add(Math.rint(one * 100) / 100);
		JsonObject some = new JsonObject();
		some.add("center", place);
		desk.settings(track.id(), some);
	}

	// ---- the scene

	private float scene(Ui ui, Studio studio, Scene scene, float y) {
		Desk desk = studio.desk();
		if (desk == null) return y;
		names = ui.p(104);
		double fps = scene.fps(), last = Math.max(0, studio.info().durationTicks() - 1);
		int part = ui.segments("part", x, y, w, ui.p(CONTROL), showsLook ? 1 : 0, new String[] {say("scene"), say("look")}, new String[] {say("scene.tip"), say("look.tip")}, true);
		if (part >= 0) showsLook = part == 1;
		y += ui.p(44);
		if (showsLook) return looks.draw(ui, studio, x, y, w);
		float fx = label(ui, y, say("name"));
		String name = ui.name("scenename", fx, y, x + w - fx, ui.p(CONTROL), scene.name());
		if (name != null) desk.rename(name);
		y += ui.p(40);
		fx = label(ui, y, say("video.in"));
		Change in = ui.number("in", fx, y, x + w - fx, ui.p(CONTROL), "", scene.begins(), Times.code(scene.begins(), fps), (from, pixels) -> Math.max(0, from + Math.rint(pixels / 4) / fps), text -> Times.parseCode(text, fps));
		if (in != null && in.phase() == Phase.DONE) desk.range(in.value(), scene.out());
		ui.tip(say(scene.in() == null ? "video.in.tip" : "video.in.set", Say.key(Keys.Action.MARK_IN)));
		y += ui.p(40);
		fx = label(ui, y, say("video.out"));
		Change out = ui.number("out", fx, y, x + w - fx, ui.p(CONTROL), "", scene.ends(), Times.code(scene.ends(), fps), (from, pixels) -> Math.max(0, from + Math.rint(pixels / 4) / fps), text -> Times.parseCode(text, fps));
		if (out != null && out.phase() == Phase.DONE) desk.range(scene.in(), out.value());
		ui.tip(say(scene.out() == null ? "video.out.tip" : "video.out.set", Say.key(Keys.Action.MARK_OUT)));
		y += ui.p(40);
		fx = label(ui, y, say("start"));
		Change start = ui.number("start", fx, y, x + w - fx, ui.p(CONTROL), "", Kind.TIMELAPSE.fields.getFirst(), scene.startTick(), null);
		if (start != null && start.phase() == Phase.DONE) desk.start(Math.clamp(Math.round(start.value()), 0, (long) last));
		ui.tip(say("start.tip"));
		y += ui.p(44);
		String size = say("video.size", scene.export().width(), scene.export().height(), Times.number(fps, 2));
		ui.text(Font.SMALL, x, y + ui.p(4), DETAIL, scene.seconds() > 0 ? say("video.length", Times.number(scene.seconds(), 2)) + "  " + size : size);
		y += ui.p(20);
		if (scene.tracks().stream().allMatch(one -> one.keys().isEmpty())) y = ui.paragraph(Font.SMALL, x, y + ui.p(4), w, DETAIL, say(studio.replay() == null ? "scene.empty.no_picture" : "scene.empty"));
		else y = ui.paragraph(Font.SMALL, x, y + ui.p(4), w, DETAIL, say("scene.pick"));
		return y;
	}

	// ---- who did what

	private float history(Ui ui, Studio studio, Scene scene, float y) {
		ui.across(x, y, w, GRAY_200);
		y += ui.p(12);
		Desk.Cancelled cancelled = studio.cancelled();
		if (cancelled != null) y = cancelled(ui, studio, scene, cancelled, y);
		boolean open = Groups.head(ui, "history", say("history"), "", x, y, w);
		y += ui.p(Groups.HIGH);
		if (!open) return y;
		List<Scene.Step> all = scene.history().reversed();
		if (all.isEmpty()) return ui.paragraph(Font.SMALL, x, y, w, DETAIL, say("history.none"));
		y += ui.p(10);
		// Whose steps they are stands once above them, not beside each.
		Scene.Step before = null;
		for (int i = 0; i < all.size(); i++) {
			Scene.Step one = all.get(i);
			boolean undone = one.undone(), human = one.by().isHuman();
			if (before == null || !before.by().equals(one.by())) {
				if (before != null) y += ui.p(8);
				String ago = Say.ago(one.at());
				ui.list().addCircleFilled(x + ui.p(3), y, ui.p(3), human ? BLUE_900 : ORANGE_1000);
				ui.textRight(Font.SMALL, x + w, y, DETAIL, ago);
				ui.text(Font.SMALL, x + ui.p(14), y, human ? BLUE_1000 : ORANGE_1000, ui.fit(Font.SMALL, Say.who(one.by()), w - ui.width(Font.SMALL, ago) - ui.p(24)));
				y += ui.p(24);
			}
			before = one;
			// The same thing several times in a row is one line. Undoing still goes step by step.
			String done = Say.step(one, scene);
			int times = 1;
			while (i + 1 < all.size() && all.get(i + 1).undone() == undone && all.get(i + 1).by().equals(one.by()) && Say.step(all.get(i + 1), scene).equals(done)) {
				times++;
				i++;
			}
			String text = done + (times > 1 ? " ×" + times : "") + (undone ? "  " + say("history.undone") : ""), shown = ui.fit(Font.SMALL, text, w - ui.p(14));
			ui.text(Font.SMALL, x + ui.p(14), y, undone ? GRAY_600 : TEXT, shown);
			if (!shown.equals(text)) {
				ui.hitBelow("step" + one.at() + one.action(), x + ui.p(14), y - ui.p(11), w - ui.p(14), ui.p(22));
				ui.tip(text);
			}
			y += ui.p(22);
		}
		return y;
	}

	/** What "take back all of the AI" has done, and what it left alone. */
	private float cancelled(Ui ui, Studio studio, Scene scene, Desk.Cancelled what, float y) {
		y = title(ui, y, say(what.changed() ? "undo_ai.done" : "undo_ai.nothing"));
		y -= ui.p(6);
		List<String> kept = Say.kept(what.kept(), scene);
		if (what.partial()) y = ui.paragraph(Font.SMALL, x, y, w, DETAIL, say("undo_ai.partial")) + ui.p(4);
		if (!kept.isEmpty()) {
			y = ui.paragraph(Font.SMALL, x, y, w, DETAIL, say("undo_ai.kept"));
			for (String one : kept) y = ui.paragraph(Font.SMALL, x + ui.p(10), y, w - ui.p(10), TEXT, one);
		}
		if (ui.button("seen", x, y + ui.p(6), w, ui.p(28), say("ok"))) studio.forgetCancelled();
		y += ui.p(46);
		ui.across(x, y, w, GRAY_200);
		return y + ui.p(8);
	}
}
