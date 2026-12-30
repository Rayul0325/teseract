package teseract.editor.model;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SeenTest {
	private static final String COW = "entity:minecraft:cow", ONE = "00000000-0000-4000-8000-000000000001";

	@Test
	void theNarrowerOneWins() {
		assertTrue(Seen.isShown(Map.of(), COW, null));
		assertFalse(Seen.isShown(Map.of("entities", false), COW, null));
		assertTrue(Seen.isShown(Map.of("entities", false, COW, true), COW, null));
		assertFalse(Seen.isShown(Map.of("entities", false), ONE, COW));
		assertTrue(Seen.isShown(Map.of("entities", false, COW, true), ONE, COW));
		assertFalse(Seen.isShown(Map.of("players", false), ONE, "players"));
	}

	@Test
	void whatIsAsUsualLeavesNothingBehind() {
		assertEquals("{\"" + COW + "\":false}", Seen.change(Map.of(), List.of(COW), null, false).toString());
		assertTrue(Seen.change(Map.of(COW, false), List.of(COW), null, true).get(COW).isJsonNull());
		// All others are hidden, so to show this one has to be said.
		assertEquals("{\"" + COW + "\":true}", Seen.change(Map.of("entities", false), List.of(COW), null, true).toString());
		assertTrue(Seen.change(Map.of("players", false, ONE, true), List.of(ONE), "players", false).get(ONE).isJsonNull());
	}

	@Test
	void aSceneFollowsAtOnce() {
		Value camera = new Value(10, 64, 10, 0, 0);
		// It looks south, so west is on its right.
		assertEquals(new Value(7, 65, 12, 0, 0), Kind.CAMERA.tidy(camera.moved(2, 1, 3)));
		assertEquals(new Value(10, 64, 7, 90, 0), Kind.CAMERA.tidy(new Value(10, 64, 10, 90, 0).moved(0, 0, 3)));
	}

	@Test
	void foldsAreRemembered(@TempDir Path folder) throws IOException {
		Path file = folder.resolve("editor-view.json");
		Folds folds = new Folds(file);
		assertTrue(folds.isFolded("hide") && !folds.isFolded("history") && !Files.exists(file));
		folds.fold("hide", false);
		folds.fold("history", true);
		Folds next = new Folds(file);
		assertTrue(!next.isFolded("hide") && next.isFolded("history"));
		next.fold("hide", true);
		next.fold("history", false);
		assertEquals("{\"folded\":{}}", Files.readString(file));
		Files.writeString(file, "{\"fol");
		assertTrue(new Folds(file).isFolded("hud"), "a damaged file is as if there was none");
		assertTrue(new Folds(file).fold("hud", false));
		assertFalse(new Folds(file).isFolded("hud"));
	}
}
