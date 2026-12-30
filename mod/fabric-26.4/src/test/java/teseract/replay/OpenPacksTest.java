package teseract.replay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OpenPacksTest {
	/** Another game: opens a folder, puts a pack into it, says where it is, and stays. */
	static final class Game {
		public static void main(String[] args) throws Exception {
			OpenPacks open = OpenPacks.in(Path.of(args[0]));
			Files.writeString(open.folder.resolve("a.zip"), "a pack");
			System.out.println(open.folder);
			Thread.sleep(60_000);
			open.close();
		}
	}

	private static List<Path> in(Path folder) throws IOException {
		try (Stream<Path> all = Files.list(folder)) {
			return all.toList();
		}
	}

	@Test
	void aGameThatIsKilledLeavesNothing(@TempDir Path data) throws Exception {
		Path all = data.resolve("open-packs");
		OpenPacks.tidy(all);
		OpenPacks mine = OpenPacks.in(all);
		Files.writeString(mine.folder.resolve("b.zip"), "a pack");
		Process other = new ProcessBuilder(ProcessHandle.current().info().command().orElseThrow(), "-cp", System.getProperty("java.class.path"), Game.class.getName(), all.toString()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
		try (var said = other.inputReader()) {
			Path theirs = Path.of(said.readLine());
			OpenPacks.tidy(all);
			assertTrue(Files.exists(theirs.resolve("a.zip")) && Files.exists(mine.folder.resolve("b.zip")), "both games go on");
			other.destroyForcibly().waitFor();
			OpenPacks.tidy(all);
			assertFalse(Files.exists(theirs));
		}
		assertTrue(Files.exists(mine.folder.resolve("b.zip")));
		assertEquals(2, in(all).size(), "a folder and its lock");
		mine.delete();
		assertEquals(List.of(), in(all));
	}

	@Test
	void whatCannotGoDoesNotKeepTheRest(@TempDir Path all) throws IOException {
		for (int i = 0; i < 6; i++) {
			// Nobody but a stranger puts a folder in there, and it stays.
			Files.createDirectories(all.resolve(i + "-stays").resolve("folder").resolve("another"));
			Files.createDirectory(all.resolve(i + "-goes"));
			Files.writeString(all.resolve(i + "-goes.lock"), "");
		}
		assertThrows(IOException.class, () -> OpenPacks.tidy(all));
		assertEquals(6, in(all).size(), in(all).toString());
	}

	@Test
	void whatHasNoLockGoesToo(@TempDir Path all) throws IOException {
		Files.createDirectory(all.resolve("left"));
		Files.writeString(all.resolve("left").resolve("c.zip"), "a pack");
		Files.writeString(all.resolve("gone.lock"), "");
		OpenPacks.tidy(all);
		assertEquals(List.of(), in(all));
	}
}
