package teseract.record;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import teseract.link.Facts;

/** Texts whose names are put together while the game runs. */
class RecordTextsTest {
	@Test
	void everyWordIsThere() throws Exception {
		JsonObject korean = JsonParser.parseString(Files.readString(Path.of("src/main/resources/assets/teseract-record/lang/ko_kr.json"))).getAsJsonObject();
		for (Recording.Refusal one : Recording.Refusal.values()) has(korean, "refused." + one.name().toLowerCase(Locale.ROOT));
		for (Facts.RecordAction one : Facts.RecordAction.values()) has(korean, "ai." + one.name().toLowerCase(Locale.ROOT));
		for (String one : List.of("too_slow", "broke", "memory", "full", "disk_full", "disk_ended", "recovered")) {
			has(korean, one);
			has(korean, one + ".hint");
		}
		for (String one : List.of("start", "pause", "resume", "marker", "stop", "stop.time", "key", "cancel")) has(korean, "button." + one);
		has(korean, "stopped_unsaved");
		assertTrue(korean.get("teseract.record.ai.start").getAsString().equals("AI(%s)가 녹화를 시작했어요"));
	}

	private static void has(JsonObject texts, String name) {
		assertTrue(texts.has("teseract.record." + name), name);
	}
}
