package teseract.replay;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Somebody who comes late is waited for as long as those who came first, and nobody twice. */
class PatienceTest {
	@Test
	void waitsForEachFromItsOwnBeginning() {
		Patience<String> skins = new Patience<>(5);
		assertTrue(skins.waitsFor("first", false, 100));
		assertTrue(skins.waitsFor("first", false, 104));
		assertFalse(skins.waitsFor("first", false, 105));
		assertTrue(skins.waitsFor("late", false, 200));
		assertFalse(skins.waitsFor("late", true, 201));
		assertFalse(skins.waitsFor("first", false, 300), "not once more after every jump");
	}
}
