package teseract.editor;

import static teseract.editor.Say.say;
import static teseract.editor.ui.Theme.*;

import com.google.gson.JsonObject;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import teseract.camera.Shots;
import teseract.editor.Things.Sort;
import teseract.editor.model.Desk;
import teseract.editor.model.Scene;
import teseract.editor.model.Seen;
import teseract.editor.ui.Ui;
import teseract.editor.ui.Ui.Font;
import teseract.editor.ui.Ui.Look;
import teseract.editor.ui.Ui.Sign;
import teseract.link.Facts;
import teseract.replay.Shows;
import teseract.replay.Viewer;

/** What of the world is on the picture, and which parts of the recorded screen. All of it are settings of the scene, for the whole of it. */
final class HidePanel {
	private long askedPlayers;
	private List<Viewer.Watched> players = List.of();
	private List<String> cannot = List.of();

	/** What a folded group says about itself. */
	static String hidden(Scene scene) {
		long count = scene.visible().values().stream().filter(one -> !one).count();
		return count == 0 ? "" : say("hide.count", count);
	}

	// ---- the world

	float draw(Ui ui, Studio studio, float x, float y, float w) {
		Scene scene = studio.scene();
		Desk desk = studio.desk();
		if (scene == null || desk == null) return y;
		look(studio, scene);
		boolean picks = studio.isHiding();
		if (ui.button("pickhide", x, y, w, ui.p(CONTROL), say(picks ? "hide.pick.end" : "hide.pick"), picks ? Look.PICKED : Look.PLAIN, studio.replay() != null)) studio.hiding(!picks);
		ui.tip(say(picks ? "hide.pick.end.tip" : "hide.pick.tip"));
		y += ui.p(38);
		if (picks) y = ui.paragraph(Font.SMALL, x, y, w, DETAIL, say("hide.pick.now")) + ui.p(8);
		y = whole(ui, scene, desk, "players", x, y, w);
		for (Viewer.Watched one : players) y = player(ui, scene, desk, one, x, y, w);
		y = kinds(ui, studio, whole(ui, scene, desk, "entities", x, y, w), Sort.ENTITY, x, w);
		y = kinds(ui, studio, whole(ui, scene, desk, "blocks", x, y, w), Sort.BLOCK, x, w);
		y = whole(ui, scene, desk, "beacon_beams", x, y, w);
		y = kinds(ui, studio, whole(ui, scene, desk, "particles", x, y, w), Sort.PARTICLE, x, w);
		if (toggle(ui, "nametags", say("hide.names"), scene.export().showNametags(), x, y, w)) setting(desk, "show_nametags", !scene.export().showNametags());
		y += ui.p(36);
		y = single(ui, studio, scene, desk, x, y, w);
		if (!cannot.isEmpty()) y = ui.paragraph(Font.SMALL, x, y, w, YELLOW_1100, say("hide.cannot", String.join(", ", cannot))) + ui.p(6);
		return ui.paragraph(Font.SMALL, x, y, w, DETAIL, say("hide.how")) + ui.p(8);
	}

	/** Who is there, and what this game cannot hide, change slowly, and looking costs a little. */
	private void look(Studio studio, Scene scene) {
		if (studio.replay() == null || System.nanoTime() - askedPlayers < 250_000_000L) return;
		askedPlayers = System.nanoTime();
		players = studio.replay().viewer().players();
		List<String> names = Shots.without(null, Shows.of(scene.export(), scene.visible()));
		cannot = names.stream().map(one -> Seen.WHOLE.contains(one) ? say("hide." + one) : one.startsWith("show_") ? say("hud." + one.substring(5)) : Things.name(studio, one)).distinct().toList();
	}

	private static boolean toggle(Ui ui, String id, String name, boolean on, float x, float y, float w) {
		float middle = y + ui.p(CONTROL) / 2F;
		boolean used = ui.toggle(id, x, middle, on);
		ui.text(Font.REGULAR, x + ui.p(38), middle, on ? INK : DETAIL, ui.fit(Font.REGULAR, name, w - ui.p(38)));
		return used;
	}

	private static float whole(Ui ui, Scene scene, Desk desk, String entry, float x, float y, float w) {
		boolean shown = Seen.isShown(scene.visible(), entry, null);
		if (toggle(ui, entry, say("hide." + entry), shown, x, y, w)) desk.visible(Seen.change(scene.visible(), List.of(entry), null, !shown));
		ui.tip(say("hide." + entry + ".tip"));
		return y + ui.p(36);
	}

	/** The button beside a switch, for some kinds only. {@code below} is where the row of the switch ends. */
	private static float kinds(Ui ui, Studio studio, float below, Sort sort, float x, float w) {
		String text = say("hide.kinds");
		float bw = ui.buttonWidth(Font.SMALL, text), y = below - ui.p(36) + ui.p(3);
		if (ui.button("kinds" + sort.id(), x + w - bw, y, bw, ui.p(26), text)) KindPicker.open(ui, studio, sort, x + w - ui.p(340), y + ui.p(30));
		ui.tip(say("hide.kinds.tip"));
		return below;
	}

	private static float player(Ui ui, Scene scene, Desk desk, Viewer.Watched one, float x, float y, float w) {
		Map<String, Boolean> visible = scene.visible();
		String entry = one.id().toString(), tag = "nametag:" + one.id();
		int size = ui.p(26);
		boolean shown = Seen.isShown(visible, entry, "players"), all = scene.export().showNametags(), named = visible.getOrDefault(tag, all);
		String name = say("hide.name");
		float bw = ui.width(Font.SMALL, name) + ui.p(16), right = x + w, middle = y + ui.p(14);
		ui.enter(entry);
		if (ui.button("eye", right - size, middle - size / 2F, size, size, shown ? Sign.EYE : Sign.EYE_OFF, Look.QUIET, true)) desk.visible(Seen.change(visible, List.of(entry), "players", !shown));
		ui.tip(say(shown ? "hide.do" : "hide.undo"));
		right -= size + ui.p(4);
		if (ui.button("name", right - bw, middle - size / 2F, bw, size, "", named && shown ? Look.PICKED : Look.QUIET, shown)) {
			JsonObject some = Seen.forget(List.of(tag));
			if (named == all) some.addProperty(tag, !named);
			desk.visible(some);
		}
		ui.tip(say(named ? "hide.name.off" : "hide.name.on"));
		ui.textCentered(Font.SMALL, right - bw, bw, middle, !shown ? GRAY_500 : named ? INK : DETAIL, name);
		right -= bw + ui.p(6);
		ui.leave();
		ui.text(Font.SMALL, x + ui.p(38), middle, shown ? TEXT : DETAIL, ui.fit(Font.SMALL, one.name(), right - x - ui.p(38)));
		return y + ui.p(30);
	}

	/** Everything else that somebody has chosen by name, so that it can be found again. */
	private float single(Ui ui, Studio studio, Scene scene, Desk desk, float x, float y, float w) {
		Map<String, Boolean> visible = scene.visible();
		List<String> rest = visible.keySet().stream().filter(one -> !Seen.WHOLE.contains(one) && players.stream().noneMatch(who -> one.endsWith(who.id().toString()))).sorted().toList();
		if (rest.isEmpty()) return y;
		ui.text(Font.SMALL, x, y + ui.p(12), DETAIL, say("hide.single"));
		y += ui.p(26);
		int size = ui.p(26);
		ui.enter("single");
		for (Map.Entry<String, List<String>> line : Things.byName(studio, rest).entrySet()) {
			String entry = line.getValue().getFirst();
			UUID who = entry.indexOf(':') < 0 ? UUID.fromString(entry) : null;
			String kind = who == null ? null : studio.kindOf(who);
			boolean shown = visible.getOrDefault(entry, true);
			float middle = y + ui.p(14), left = x;
			if (entry.startsWith("block:")) {
				var block = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getOptional(net.minecraft.resources.Identifier.parse(entry.substring(6)));
				if (block.isPresent()) ui.block(block.get().defaultBlockState(), x, middle - ui.p(11), ui.p(22));
				left += ui.p(30);
			}
			if (ui.button(entry, x + w - size, middle - size / 2F, size, size, shown ? Sign.EYE : Sign.EYE_OFF, Look.QUIET, true)) {
				// What is hidden is shown again, also where all others like it are hidden. What is shown goes back to what they are.
				desk.visible(shown || entry.startsWith("nametag:") ? Seen.forget(line.getValue()) : Seen.change(visible, line.getValue(), kind, true));
			}
			ui.tip(say(shown ? "hide.usual" : "hide.undo"));
			ui.text(Font.SMALL, left, middle, shown ? TEXT : DETAIL, ui.fit(Font.SMALL, line.getKey(), x + w - size - ui.p(6) - left));
			y += ui.p(30);
		}
		ui.leave();
		return y + ui.p(6);
	}

	// ---- parts of the screen

	private static void setting(Desk desk, String name, boolean on) {
		JsonObject some = new JsonObject();
		some.addProperty(name, on);
		desk.export(some);
	}

	/** What is shown, by the names of the export settings without their beginning. */
	private static Map<String, Boolean> parts(Facts.ExportSettings now) {
		Map<String, Boolean> all = new java.util.LinkedHashMap<>();
		all.put("chat", now.showChat());
		all.put("boss_bar", now.showBossBar());
		all.put("scoreboard", now.showScoreboard());
		all.put("titles", now.showTitles());
		all.put("action_bar", now.showActionBar());
		all.put("hotbar", now.showHotbar());
		all.put("hud", now.showHud());
		all.put("hand", now.showHand());
		return all;
	}

	static String shownParts(Scene scene) {
		long count = parts(scene.export()).values().stream().filter(one -> one).count();
		return count == 0 ? "" : say("hud.count", count);
	}

	/** Five of them are seen with any camera. The others are only there through the eyes of whoever recorded, and that is said where they begin. */
	static float screen(Ui ui, Studio studio, float x, float y, float w) {
		Scene scene = studio.scene();
		Desk desk = studio.desk();
		if (scene == null || desk == null) return y;
		ui.enter("hud");
		for (Map.Entry<String, Boolean> one : parts(scene.export()).entrySet()) {
			if (one.getKey().equals("hotbar")) y = ui.paragraph(Font.SMALL, x, y + ui.p(4), w, DETAIL, say("hud.eyes")) + ui.p(4);
			if (toggle(ui, one.getKey(), say("hud." + one.getKey()), one.getValue(), x, y, w)) setting(desk, "show_" + one.getKey(), !one.getValue());
			ui.tip(say("hud." + one.getKey() + ".tip"));
			y += ui.p(36);
		}
		ui.leave();
		return y;
	}
}
