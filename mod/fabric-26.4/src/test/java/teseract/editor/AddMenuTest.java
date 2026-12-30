package teseract.editor;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import teseract.editor.model.Kind;

class AddMenuTest {
	/** A kind that somebody can add is in one group, or nobody would find it. */
	@Test
	void everyKindIsInTheListOnce() {
		List<String> all = AddMenu.groups().stream().flatMap(one -> one.offers().stream()).map(AddMenu.Offer::id).toList();
		assertEquals(java.util.Arrays.stream(Kind.values()).map(one -> "kind" + one).sorted().toList(), all.stream().filter(one -> one.startsWith("kind")).sorted().toList());
		assertEquals(List.of("hidethings", "hideblocks", "hud"), all.stream().filter(one -> !one.startsWith("kind")).toList());
		assertTrue(AddMenu.groups().stream().noneMatch(one -> one.offers().isEmpty()));
	}
}
