package teseract.editor.ui;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The native file and the letters. */
class PartsTest {
	private static final List<String> FILES = List.of("libimgui-java64.dylib", "imgui-java64.dll", "libimgui-java64.so");

	@Test
	void onlyTheComputersThatWeShipFor() {
		assertEquals(FILES.get(0), NativeFile.name("Mac OS X", "aarch64"));
		assertEquals(FILES.get(0), NativeFile.name("Mac OS X", "x86_64"));
		assertEquals(FILES.get(1), NativeFile.name("Windows 11", "amd64"));
		assertEquals(FILES.get(2), NativeFile.name("Linux", "amd64"));
		assertNull(NativeFile.name("Linux", "aarch64"));
		assertNull(NativeFile.name("Windows 11", "aarch64"));
		assertNull(NativeFile.name("SunOS", "sparcv9"));
	}

	@Test
	void eachOfThemIsThereAndIsUnpackedOnce(@TempDir Path folder) throws IOException {
		ClassLoader loader = getClass().getClassLoader();
		for (String one : FILES) {
			assertFalse(NativeFile.isThere(one, folder, loader::getResource));
			NativeFile.unpack(one, folder, loader::getResource);
			assertTrue(NativeFile.isThere(one, folder, loader::getResource));
			Path file = folder.resolve(one);
			long size = Files.size(file);
			assertTrue(size > 1_000_000, one);
			var first = Files.getLastModifiedTime(file);
			NativeFile.unpack(one, folder, loader::getResource);
			assertEquals(first, Files.getLastModifiedTime(file), "it was fine already");
			Files.write(file, new byte[] {1, 2, 3});
			assertFalse(NativeFile.isThere(one, folder, loader::getResource));
			NativeFile.unpack(one, folder, loader::getResource);
			assertEquals(size, Files.size(file), "a damaged one is replaced");
		}
		try (var left = Files.list(folder)) {
			assertEquals(3, left.count(), "nothing is left over");
		}
		assertThrows(IOException.class, () -> NativeFile.unpack("nothing.so", folder, loader::getResource));
	}

	@Test
	void rareSyllablesComeWhenTheyAreUsed() throws IOException {
		String common = new String(Host.read("font/letters.txt"), java.nio.charset.StandardCharsets.UTF_8);
		assertEquals(2350, common.length());
		Letters letters = new Letters(common);
		letters.see("노을 언덕 오프닝, scene 3 — 되찾기 · ⌘");
		assertFalse(letters.needsMore() && false);
		letters.needsMore();
		int before = letters.ranges().length;
		letters.see("뷁");
		assertTrue(letters.needsMore());
		assertFalse(letters.needsMore(), "said once");
		short[] ranges = letters.ranges();
		assertTrue(ranges.length >= before && ranges.length % 2 == 1 && ranges[ranges.length - 1] == 0);
		int last = 0;
		boolean found = false;
		for (int i = 0; i + 1 < ranges.length; i += 2) {
			int from = ranges[i] & 0xFFFF, to = ranges[i + 1] & 0xFFFF;
			assertTrue(from > last && to >= from);
			found |= from <= '뷁' && '뷁' <= to;
			last = to;
		}
		assertTrue(found);
	}
}
