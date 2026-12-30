package teseract.editor.model;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import org.junit.jupiter.api.Test;

class NamesTest {
	/** Whoever changes the word for a kind leaves the old one in the list and adds the new one. */
	@Test
	void everyWordOfTodayIsKnown() throws IOException {
		for (String language : List.of("ko_kr", "en_us")) {
			JsonObject words = JsonParser.parseString(Files.readString(Path.of("src/main/resources/assets/teseract-editor/lang/" + language + ".json"))).getAsJsonObject();
			HashSet<String> seen = new HashSet<>();
			for (Kind kind : Kind.values()) {
				String word = words.get("teseract.editor.kind." + kind.key()).getAsString();
				assertTrue(Names.isUsual(kind, word), kind + ": " + word);
				assertEquals(kind, Names.kindOf(word), word);
				assertTrue(seen.add(word), "two kinds have the name " + word);
			}
		}
	}

	@Test
	void aNameSomebodyChoseStays() {
		assertFalse(Names.isUsual(Kind.CAMERA, "Drone"));
		assertFalse(Names.isUsual(Kind.CAMERA, "Speed"), "the word of another kind was chosen");
		assertNull(Names.kindOf("Drone"));
		assertNull(Names.kindOf(""));
	}

	@Test
	void namesOfOldScenesAreKnown() {
		assertEquals(Kind.FOV, Names.kindOf("시야각"));
		assertEquals(Kind.ROLL, Names.kindOf("Tilt"));
		assertEquals(Kind.CAMERA_SHAKE, Names.kindOf("Shake"));
		assertEquals(Kind.NIGHT_VISION, Names.kindOf("night_vision"));
	}
}
