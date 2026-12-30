package teseract.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class VersionsTest {
	@Test
	void ordersVersionsLikeTheCore() {
		List<String> order = List.of("0.1.0-beta", "0.1.0", "0.1.1", "0.2.0", "0.10.0", "1.0.0");
		for (int i = 0; i < order.size(); i++)
			for (int j = 0; j < order.size(); j++) assertEquals(i < j, Versions.isOlder(order.get(i), order.get(j)), order.get(i) + " " + order.get(j));
		assertFalse(Versions.isOlder("1.0", "1.0.0"));
		assertFalse(Versions.isOlder("1.0.0", "1"));
		assertFalse(Versions.isOlder("1.0.0+a", "1.0.0+b"));
		assertFalse(Versions.isOlder("strange", "1.0.0"));
		assertFalse(Versions.isOlder("1.0.0", "strange"));
		assertTrue(Versions.isOlder("1.0.0+zz", "1.0.1"));
	}

	@Test
	void everybodyHasOneFolder() {
		assertEquals(Path.of("/Users/a/Library/Application Support/Teseract"), DataFolder.usual("Mac OS X", "/Users/a", Map.of()));
		assertEquals(Path.of("C:/r/Teseract"), DataFolder.usual("Windows 11", "C:/a", Map.of("APPDATA", "C:/r")));
		assertEquals(Path.of("C:/a/AppData/Roaming/Teseract"), DataFolder.usual("Windows 11", "C:/a", Map.of()));
		assertEquals(Path.of("/home/a/.local/share/teseract"), DataFolder.usual("Linux", "/home/a", Map.of("XDG_DATA_HOME", "/x")));
	}
}
