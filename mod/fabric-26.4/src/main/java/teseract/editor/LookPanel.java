package teseract.editor;

import static teseract.editor.Say.say;
import static teseract.editor.ui.Theme.*;

import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import teseract.air.Air;
import teseract.camera.ShaderPacks;
import teseract.editor.model.Desk;
import teseract.editor.model.Field;
import teseract.editor.model.Kind;
import teseract.editor.model.Scene;
import teseract.editor.model.Scene.Key;
import teseract.editor.model.Scene.Track;
import teseract.editor.model.Tint;
import teseract.editor.model.Value;
import teseract.editor.model.Way;
import teseract.editor.ui.Ui;
import teseract.editor.ui.Ui.Change;
import teseract.editor.ui.Ui.Font;
import teseract.editor.ui.Ui.Look;
import teseract.editor.ui.Ui.Phase;

/**
 * Sky, fog, weather and light of a scene, each with a switch. Behind every switch is a track, but nobody has to know that: with one keyframe it is a setting for the whole video. Whoever wants it to change
 * puts another one down with the button at the end of the row, and from then on a change is one at the playhead.
 */
final class LookPanel {
	private static final List<Kind> KINDS = List.of(Kind.SKY_COLOR, Kind.FOG, Kind.FOG_COLOR, Kind.WEATHER, Kind.NIGHT_VISION);
	private static final Value GREEN = Tint.value(Tint.GREEN);
	/** Clear, rain and thunder, as rain and thunder. */
	private static final List<Value> WEATHERS = List.of(new Value(0, 0), new Value(1, 0), new Value(1, 1));
	private static final List<String> FALLS = List.of("by_biome", "rain", "snow");

	private final Colors colors = new Colors();

	private final HidePanel hides = new HidePanel();

	/** Three groups that fold. Gives the y at which it ends. */
	float draw(Ui ui, Studio studio, float x, float y, float w) {
		Scene scene = studio.scene();
		if (scene == null || studio.desk() == null) return y;
		long tracks = KINDS.stream().filter(one -> {
			Track track = track(scene, one);
			return track != null && works(track);
		}).count();
		boolean open = Groups.head(ui, "sky", say("group.sky"), tracks == 0 ? "" : say("group.on", tracks), x, y, w);
		y += ui.p(Groups.HIGH);
		if (open) y = sky(ui, studio, scene, x, y, w) + ui.p(8);
		open = Groups.head(ui, "hide", say("group.hide"), HidePanel.hidden(scene), x, y, w);
		y += ui.p(Groups.HIGH);
		if (open) y = hides.draw(ui, studio, x, y, w) + ui.p(8);
		open = Groups.head(ui, "hud", say("group.hud"), HidePanel.shownParts(scene), x, y, w);
		y += ui.p(Groups.HIGH);
		return open ? HidePanel.screen(ui, studio, x, y, w) : y;
	}

	private float sky(Ui ui, Studio studio, Scene scene, float x, float y, float w) {
		String cannot = cannot();
		if (cannot != null) y = ui.paragraph(Font.SMALL, x, y, w, YELLOW_1100, cannot) + ui.p(10);
		for (Kind kind : KINDS) {
			ui.enter(kind.key());
			// Every row has a first number. Without this, what is typed in one of them would go to the one above.
			ui.about(kind.key());
			y = row(ui, studio, scene, kind, x, y, w);
			ui.endAbout();
			ui.leave();
		}
		return ui.paragraph(Font.SMALL, x, y, w, DETAIL, say("look.how"));
	}

	/** Why some of it is not seen in this game, or null. */
	static @Nullable String cannot() {
		return Air.without().isEmpty() ? null : say(ShaderPacks.isInUse() ? "look.painted" : "look.cannot");
	}

	private static boolean works(Track one) {
		return one.enabled() && !one.keys().isEmpty();
	}

	/** The one that is seen: the uppermost that is on, or else the uppermost. */
	private static @Nullable Track track(Scene scene, Kind kind) {
		return scene.tracks().stream().filter(one -> one.kind() == kind && works(one)).findFirst().orElse(scene.first(kind));
	}

	private float row(Ui ui, Studio studio, Scene scene, Kind kind, float x, float y, float w) {
		Desk desk = studio.desk();
		if (desk == null) return y;
		Track track = track(scene, kind);
		boolean on = track != null && works(track);
		float middle = y + ui.p(CONTROL) / 2F, right = x + w;
		if (ui.toggle("on", x, middle, on)) turn(studio, desk, track, kind, on);
		ui.tip(say("kind." + kind.key() + ".what"));
		if (on) right = keyframe(ui, studio, desk, track, right, y);
		float nx = x + ui.p(38);
		ui.text(Font.REGULAR, nx, middle, on ? INK : TEXT, ui.fit(Font.REGULAR, Say.kind(kind), right - nx - ui.p(4)));
		y += ui.p(38);
		Value now = on ? now(studio, track) : null;
		if (now != null) y = values(ui, studio, desk, track, now, x, y, w);
		if (kind == Kind.SKY_COLOR) {
			if (ui.button("green", x, y, w, ui.p(30), say("look.green"), Look.PLAIN, !GREEN.equals(now))) green(studio, desk, track);
			ui.tip(say("look.green.tip"));
			y += ui.p(38);
		}
		ui.across(x, y, w, GRAY_200);
		return y + ui.p(8);
	}

	private static void green(Studio studio, Desk desk, @Nullable Track track) {
		if (track == null) {
			studio.addLook(Kind.SKY_COLOR, GREEN);
			return;
		}
		if (studio.refuses(track)) return;
		if (!track.enabled()) desk.enable(track.id(), true);
		put(studio, desk, track, GREEN, Phase.DONE);
	}

	private static void turn(Studio studio, Desk desk, @Nullable Track track, Kind kind, boolean on) {
		if (track == null) {
			studio.addLook(kind, Studio.seen(kind));
			return;
		}
		if (studio.refuses(track)) return;
		if (on || !track.enabled()) desk.enable(track.id(), !on);
		// Somebody has taken all keyframes away.
		if (!on && track.keys().isEmpty()) put(studio, desk, track, Studio.seen(kind), Phase.DONE);
	}

	/** One keyframe more at the playhead, or one less, and how many there are. Gives where that begins. */
	private static float keyframe(Ui ui, Studio studio, Desk desk, Track track, float right, float y) {
		double t = studio.clock().time();
		Key here = track.at(t);
		int size = ui.p(28), count = track.keys().size();
		float bx = right - size, by = y + ui.p(2);
		boolean usable = here == null || count > 1;
		if (ui.button("key", bx, by, size, size, "", Look.QUIET, usable) && !studio.refuses(track)) {
			if (here == null) desk.add(track.id(), t).exceptionally(_ -> track.id());
			else studio.removeKeys(List.of(here.id()));
		}
		ui.tip(say(here == null ? "look.key.add" : count > 1 ? "look.key.remove" : "look.key.only"));
		Shapes.key(ui.list(), Way.LINEAR, bx + size / 2F, by + size / 2F, ui.p(4.5), here != null ? BLUE_900 : GRAY_50, here != null ? 0 : GRAY_700);
		if (count < 2) return bx;
		String many = say("look.keys", count);
		float mw = ui.width(Font.SMALL, many) + ui.p(12);
		if (ui.button("keys", bx - mw, by, mw, size, "", Look.QUIET, true)) studio.picks().only(track.keys().stream().map(Key::id).toList());
		ui.tip(say("look.keys.tip"));
		ui.textCentered(Font.SMALL, bx - mw, mw, by + size / 2F, DETAIL, many);
		return bx - mw;
	}

	/** What this track is at the playhead. Between two keyframes the core knows it. */
	private static @Nullable Value now(Studio studio, Track track) {
		Key here = here(studio, track);
		if (here != null) return here.value();
		Value seen = studio.camera() == null ? null : Value.of(track.kind(), studio.camera().look());
		return seen != null ? track.kind().tidy(seen) : track.keys().isEmpty() ? null : track.keys().getFirst().value();
	}

	/** The keyframe that a change is about: the only one, or the one at the playhead. Null if a new one is needed for it. */
	private static @Nullable Key here(Studio studio, Track track) {
		return track.keys().size() == 1 ? track.keys().getFirst() : track.at(studio.clock().time());
	}

	private float values(Ui ui, Studio studio, Desk desk, Track track, Value now, float x, float y, float w) {
		Kind kind = track.kind();
		if (kind.isColor()) {
			Colors.Picked picked = colors.draw(ui, "color", x, y, w, Tint.of(now), false);
			if (picked != null) put(studio, desk, track, Tint.value(picked.rgb()), picked.phase());
			return y + ui.p(40);
		}
		if (kind == Kind.WEATHER) {
			int which = WEATHERS.indexOf(now), to = ui.segments("weather", x, y, w, ui.p(CONTROL), which, say("weather.clear"), say("weather.rain"), say("weather.thunder"));
			if (to >= 0 && to != which) put(studio, desk, track, WEATHERS.get(to), Phase.DONE);
			y += ui.p(40);
		}
		List<String> names = new ArrayList<>();
		for (Field field : kind.fields) names.add(Say.field(kind, field, false));
		if (kind == Kind.WEATHER) names.add(say("falls"));
		float room = SlideRow.names(ui, w, names);
		for (int i = 0; i < kind.fields.size(); i++) {
			Field field = kind.fields.get(i);
			SlideRow.Moved moved = SlideRow.draw(ui, x, y, w, room, new SlideRow.Row(String.valueOf(i), names.get(i), field, now.get(i), null, false, say("field." + field.name() + ".tip"), null));
			if (moved != null) change(studio, desk, track.id(), i, moved.change());
			y += ui.p(36);
		}
		if (kind == Kind.WEATHER) y = falls(ui, studio, desk, track, x, y, w, room);
		return y + ui.p(4);
	}

	/** Rain, snow, or what the place would have. */
	static float falls(Ui ui, Studio studio, Desk desk, Track track, float x, float y, float w, float room) {
		ui.text(Font.SMALL, x, y + ui.p(CONTROL) / 2F, DETAIL, ui.fit(Font.SMALL, say("falls"), room - ui.p(6)));
		String now = track.settings().has("falls") ? track.settings().get("falls").getAsString() : FALLS.getFirst();
		int picked = ui.choose("falls", x + room, y, w - room, ui.p(CONTROL), say("falls." + now), FALLS.stream().map(one -> say("falls." + one)).toList());
		if (picked >= 0 && !FALLS.get(picked).equals(now) && !studio.refuses(track)) {
			JsonObject some = new JsonObject();
			some.addProperty("falls", FALLS.get(picked));
			desk.settings(track.id(), some);
		}
		return y + ui.p(40);
	}

	private static void change(Studio studio, Desk desk, UUID id, int at, Change change) {
		// From what it was before the mouse came: fog that was pushed away comes back when the mouse goes back.
		desk.drag(null);
		Scene scene = desk.scene();
		Track track = scene == null ? null : scene.track(id);
		Value before = track == null ? null : now(studio, track);
		if (before == null) return;
		put(studio, desk, track, track.kind().fits(before.with(at, track.kind().fields.get(at).tidy(change.value())), at), change.phase());
	}

	/** The keyframe that is meant gets this value. */
	private static void put(Studio studio, Desk desk, Track shown, Value value, Phase phase) {
		// What is shown has the value already while the mouse holds it. The scene has not.
		desk.drag(null);
		Track track = desk.scene() == null ? null : desk.scene().track(shown.id());
		if (track == null) return;
		if (phase == Phase.DROPPED) return;
		if (studio.rows().isLocked(track.id())) {
			if (phase == Phase.DONE) studio.refuses(track);
			return;
		}
		Key here = here(studio, track);
		if (here != null && here.value().equals(value)) return;
		List<Desk.Put> all = List.of(here == null ? new Desk.Put(track.id(), track.kind(), null, studio.clock().time(), value, null, null, null) : Desk.Put.change(track, here.with(value)));
		if (phase == Phase.DRAGS) desk.hold(all);
		else desk.put(all).exceptionally(_ -> List.of());
	}
}
