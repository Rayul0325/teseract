package teseract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** Holds for the texts of every part, wherever they are: Korean and English have the same ones, and nothing is missing. */
class TextsTest {
	private static final Path ASSETS = Path.of("src/main/resources/assets");
	private static final Pattern HOLES = Pattern.compile("%(\\d+\\$)?[sd]");

	private static JsonObject read(Path file) throws Exception {
		return JsonParser.parseString(Files.readString(file)).getAsJsonObject();
	}

	@Test
	void bothLanguagesSayTheSameThings() throws Exception {
		TreeSet<String> all = new TreeSet<>();
		try (Stream<Path> parts = Files.list(ASSETS)) {
			for (Path part : parts.filter(one -> Files.isDirectory(one.resolve("lang"))).toList()) {
				JsonObject korean = read(part.resolve("lang/ko_kr.json")), english = read(part.resolve("lang/en_us.json"));
				assertEquals(new TreeSet<>(english.keySet()), new TreeSet<>(korean.keySet()), part.toString());
				for (String key : korean.keySet()) {
					String ko = korean.get(key).getAsString(), en = english.get(key).getAsString();
					assertFalse(ko.isBlank() || en.isBlank(), key);
					assertEquals(HOLES.matcher(en).results().count(), HOLES.matcher(ko).results().count(), key);
					assertTrue(all.add(key), key + " twice");
				}
			}
		}
		for (String reason : List.of("no_program", "cannot_write", "cannot_run", "ends_at_once", "does_not_answer", "keeps_breaking", "no_link", "unknown"))
			for (String end : List.of("", ".hint")) assertTrue(all.contains("teseract.core." + reason + end), reason + end);
	}
}
