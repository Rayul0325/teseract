package teseract.editor;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import teseract.editor.model.Field;
import teseract.editor.model.Kind;
import teseract.editor.model.Way;

/** Every text that the editor asks for is there. Both languages having the same ones is checked by TextsTest. */
class WordsTest {
	/** Texts whose names are put together. */
	private static final Map<String, List<String>> ENDS = Map.of("warning.", List.of("target_gone", "target_not_yet", "target_missing"), "anchor.", List.of("head", "body", "root"), "falls.", List.of("by_biome", "rain", "snow"), "hud.", List.of("chat", "boss_bar", "scoreboard", "titles", "action_bar", "hotbar", "hud", "hand"), "move.", List.of("nearer", "higher", "right"), "hide.", List.of("players", "entities", "blocks", "particles", "beacon_beams"), "hide.title.", List.of("block", "entity", "particle"), "window.", List.of("video", "camera", "trash", "settings", "keys"));

	@Test
	void noTextIsMissing() throws IOException {
		JsonObject words = JsonParser.parseString(Files.readString(Path.of("src/main/resources/assets/teseract-editor/lang/ko_kr.json"))).getAsJsonObject();
		TreeSet<String> wanted = new TreeSet<>();
		Pattern call = Pattern.compile("say\\(((?:[^()\"]|\"[^\"]*\"|\\([^()]*\\))*)\\)"), text = Pattern.compile("\"([a-z_]+(?:\\.[a-z_]+)*)\"(?!\\s*\\+|[^,]*\\))");
		try (Stream<Path> files = Files.walk(Path.of("src/main/java/teseract/editor"))) {
			for (Path one : files.filter(file -> file.toString().endsWith(".java")).toList()) {
				Matcher calls = call.matcher(Files.readString(one));
				while (calls.find()) {
					// Only the name, not what goes into its holes.
					String name = calls.group(1).split(",(?![^(]*\\))")[0];
					Matcher texts = Pattern.compile("\"([a-z_.]+)\"(?!\\s*\\+)").matcher(name);
					while (texts.find()) if (!name.substring(0, texts.start()).stripTrailing().endsWith("+") && !name.substring(0, texts.start()).endsWith("equals(")) wanted.add(texts.group(1));
				}
			}
		}
		assertTrue(wanted.size() > 150, "it looked at the code: " + wanted.size());
		for (Kind kind : Kind.values()) {
			wanted.add("kind." + kind.key());
			wanted.add("kind." + kind.key() + ".what");
			for (Field field : kind.fields) {
				wanted.add("field." + field.name());
				wanted.add("field." + field.name() + ".tip");
			}
		}
		for (Way way : Way.values()) {
			wanted.add("way." + way.key());
			wanted.add("way." + way.key() + ".tip");
		}
		for (teseract.editor.model.Ease.Shape shape : teseract.editor.model.Ease.Shape.values()) {
			wanted.add("shape." + shape.key());
			wanted.add("shape." + shape.key() + ".tip");
		}
		ENDS.forEach((start, ends) -> ends.forEach(end -> wanted.add(start + end)));
		for (String how : List.of("added", "removed", "moved", "changed")) for (String what : List.of("track", "keyframe", "keyframes", "keyframes.many")) wanted.add("step." + what + "." + how);
		for (String part : List.of("track_name", "track_color", "track_enabled", "track_settings", "track_order", "name", "start_tick", "range", "export_setting", "visible")) {
			wanted.add("step." + part);
			wanted.add("kept." + part);
		}
		for (String tool : List.of("scene_rename", "scene_set_range", "scene_set_export_settings", "scene_set_visible", "tracks_put", "keyframes_stretch", "keyframes_ease", "keyframes_one_speed", "track_add", "track_add_with_keyframes", "track_update", "track_remove", "keyframe_set", "keyframes_set_bulk", "keyframes_remove_bulk", "keyframe_add", "undo_ai_turn")) wanted.add("step." + tool);
		for (String one : List.of("add", "full", "first", "range", "earlier", "earlier.shake", "later", "view", "view.over", "there", "locked")) wanted.add("tip.key." + one);
		for (String one : Guides.COMPOSITIONS) wanted.add("guides.lines." + one);
		for (AddMenu.Group one : AddMenu.groups()) {
			wanted.add("add." + one.id());
			for (AddMenu.Offer offer : one.offers()) wanted.addAll(List.of(offer.name(), offer.what()));
		}
		for (teseract.editor.model.Kept.Hidden one : teseract.editor.model.Kept.Hidden.values()) wanted.add("view.hidden." + one.key());
		wanted.add("step.keyframe.added.bends");
		for (teseract.editor.model.Keys.Action one : teseract.editor.model.Keys.Action.values()) wanted.add("keys." + one.id());
		for (String one : List.of("fhd", "qhd", "uhd", "shorts", "hd")) wanted.add("video.size." + one);
		for (String one : List.of("mp4_h264", "mp4_h265", "png_sequence")) wanted.add("video.format." + one);
		for (String one : List.of("width", "height", "pause", "resume", "cancel", "cancel.yes", "cancel.no", "show", "delete", "ffmpeg.pick", "ffmpeg.get")) wanted.add("video." + one);
		for (String one : List.of("recording", "scene", "export")) wanted.add("trash." + one);
		for (String one : List.of("auto_record", "marker_on_dimension_change", "recordings_dir", "recordings_dir.usual", "exports_dir", "exports_dir.usual", "ffmpeg_path", "ffmpeg_path.usual", "worker_max.tip", "worker_memory_gb.tip", "language.auto", "language.ko", "language.en")) wanted.add("settings." + one);
		wanted.removeIf(name -> name.endsWith("."));
		assertEquals(List.of(), wanted.stream().filter(name -> !words.has("teseract.editor." + name)).toList());
	}

	/** Two branches can give the same name to two texts. The files fit together without a word then, and one text is gone. */
	@Test
	void noNameStandsTwice() throws IOException {
		Pattern name = Pattern.compile("^\\s*\"([^\"]+)\"\\s*:", Pattern.MULTILINE);
		try (Stream<Path> files = Files.walk(Path.of("src/main/resources/assets"))) {
			for (Path one : files.filter(file -> file.getParent().endsWith("lang") && file.toString().endsWith(".json")).toList()) {
				TreeSet<String> seen = new TreeSet<>(), twice = new TreeSet<>();
				Matcher names = name.matcher(Files.readString(one));
				while (names.find()) if (!seen.add(names.group(1))) twice.add(names.group(1));
				assertFalse(seen.isEmpty(), one.toString());
				assertEquals(new TreeSet<>(), twice, one.toString());
			}
		}
	}

	/** Whatever goes wrong, the text beside it says what to do. */
	@Test
	void everyTroubleHasAHint() throws IOException {
		for (String language : List.of("ko_kr", "en_us")) {
			JsonObject words = JsonParser.parseString(Files.readString(Path.of("src/main/resources/assets/teseract-editor/lang/" + language + ".json"))).getAsJsonObject();
			for (String one : List.of("cannot", "broke", "scene.gone", "recording.gone", "player.away", "no_picture.camera", "link.lost", "taken", "undo.given_up", "undo.too_late", "undo.too_late.closed", "clock.none", "unsent.lost", "unsent.unknown", "video.no_length")) assertTrue(words.has("teseract.editor." + one) && !words.get("teseract.editor." + one + ".hint").getAsString().isBlank(), one);
			// No words of programmers.
			for (var one : words.entrySet()) assertFalse(one.getValue().getAsString().matches(".*\\b(export_\\w+|scene_\\w+|null|undefined|JSON 오류)\\b.*"), one.getKey());
		}
	}
}
