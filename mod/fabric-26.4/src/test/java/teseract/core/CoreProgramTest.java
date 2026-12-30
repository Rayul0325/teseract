package teseract.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import teseract.link.CoreClient;

class CoreProgramTest {
	private static final String TARGET = "linux-x86_64";
	@TempDir
	private Path temp;

	/** A mod file with this version and content of the core. */
	private CoreProgram mod(String version, String content) throws IOException {
		Path inside = temp.resolve("mod-" + version + content.length());
		for (String target : List.of(TARGET, "windows-x86_64")) {
			Path program = inside.resolve("teseract-core").resolve(target).resolve(target.startsWith("windows") ? "teseract.exe" : "teseract");
			Files.createDirectories(program.getParent());
			Files.writeString(program, content);
		}
		return new CoreProgram(temp.resolve("data"), version, path -> url(inside.resolve(path)));
	}

	private static URL url(Path file) {
		try {
			return Files.exists(file) ? file.toUri().toURL() : null;
		} catch (MalformedURLException e) {
			throw new AssertionError(e);
		}
	}

	private List<String> files() throws IOException {
		try (Stream<Path> all = Files.list(temp.resolve("data/bin"))) {
			return all.map(one -> one.getFileName().toString()).sorted().toList();
		}
	}

	/** Whoever is first makes the folder: often this and not the core. */
	@Test
	void theFolderIsPrivateFromTheStart() throws Exception {
		assumeTrue(temp.getFileSystem().supportedFileAttributeViews().contains("posix"));
		CoreProgram program = mod("1.0.0", "core");
		program.install(TARGET);
		for (String made : List.of("data", "data/bin")) assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(temp.resolve(made))), made);
		// Again, and through a link to another disk.
		Path link = Files.createSymbolicLink(temp.resolve("link"), temp.resolve("data"));
		DataFolder.make(link);
		DataFolder.make(link.resolve("bin"));
	}

	@Test
	void namesTheComputersKind() {
		assertEquals("macos-arm64", CoreProgram.target("Mac OS X", "aarch64"));
		assertEquals("macos-x86_64", CoreProgram.target("Mac OS X", "x86_64"));
		assertEquals("windows-x86_64", CoreProgram.target("Windows 11", "amd64"));
		assertEquals("linux-x86_64", CoreProgram.target("Linux", "amd64"));
		assertNull(CoreProgram.target("Linux", "aarch64"));
		assertNull(CoreProgram.target("FreeBSD", "amd64"));
	}

	@Test
	void aNewerOneReplacesAnOlderOne() throws Exception {
		Path program = mod("0.1.0", "one").install(TARGET);
		assertEquals(temp.resolve("data/bin/teseract"), program);
		assertEquals("one", Files.readString(program));
		if (Files.getFileStore(program).supportsFileAttributeView("posix")) assertTrue(Files.isExecutable(program));
		mod("0.2.0", "two").install(TARGET);
		assertEquals("two", Files.readString(program));
		assertEquals("0.2.0", Files.readString(temp.resolve("data/bin/teseract.version")).strip());
		// A game with an older mod uses the newer one.
		mod("0.1.0", "one").install(TARGET);
		assertEquals("two", Files.readString(program));
		assertEquals(List.of("teseract", "teseract.lock", "teseract.version"), files());
	}

	/** Windows does not let anybody write into a program that runs. */
	@Test
	void replacesAProgramThatRuns() throws Exception {
		String target = CoreProgram.target(System.getProperty("os.name"), "x86_64");
		String name = target.startsWith("windows") ? "teseract.exe" : "teseract";
		Path inside = temp.resolve("real/teseract-core").resolve(target).resolve(name);
		Files.createDirectories(inside.getParent());
		Files.copy(Path.of(System.getProperty("teseract.test.stand-in")), inside);
		Path program = new CoreProgram(temp.resolve("data"), "0.0.9", path -> url(temp.resolve("real").resolve(path))).install(target);
		Process old = new ProcessBuilder(program.toString(), "--data", temp.resolve("data").toString(), "--out", temp.resolve("out").toString()).start();
		try {
			for (int i = 0; i < 1000 && !Files.exists(temp.resolve("data/link/address")); i++) Thread.sleep(10);
			assertTrue(old.isAlive());
			Files.writeString(Files.createDirectories(temp.resolve("next/teseract-core").resolve(target)).resolve(name), "two");
			CoreProgram next = new CoreProgram(temp.resolve("data"), "0.1.0", path -> url(temp.resolve("next").resolve(path)));
			assertEquals(program, next.install(target));
			assertEquals("two", Files.readString(program));
			assertTrue(old.isAlive(), "the running one is not disturbed");
		} finally {
			old.destroyForcibly().waitFor();
		}
		Files.writeString(temp.resolve("next/teseract-core").resolve(target).resolve(name), "three");
		new CoreProgram(temp.resolve("data"), "0.2.0", path -> url(temp.resolve("next").resolve(path))).install(target);
		assertEquals(List.of(name, "teseract.lock", "teseract.version"), files(), "what was left is cleared away");
	}

	@Test
	void aDamagedOneIsPutBack() throws Exception {
		CoreProgram mod = mod("0.1.0", "whole");
		Path program = mod.install(TARGET);
		var before = Files.getLastModifiedTime(program);
		mod.install(TARGET);
		assertEquals(before, Files.getLastModifiedTime(program), "a good one stays");
		Files.writeString(program, "who");
		mod.install(TARGET);
		assertEquals("whole", Files.readString(program));
		Files.delete(temp.resolve("data/bin/teseract.version"));
		Files.writeString(program, "from nowhere");
		mod.install(TARGET);
		assertEquals("whole", Files.readString(program));
		assertEquals("teseract.exe", mod.install("windows-x86_64").getFileName().toString());
	}

	@Test
	void twoGamesAtOnce() throws Exception {
		CoreProgram one = mod("0.1.0", "one"), two = mod("0.2.0", "two");
		try (var threads = Executors.newFixedThreadPool(8)) {
			List<Callable<Path>> all = Stream.generate(() -> List.<Callable<Path>>of(() -> one.install(TARGET), () -> two.install(TARGET))).limit(10).flatMap(List::stream).toList();
			for (Future<Path> each : threads.invokeAll(all)) assertTrue(Files.isRegularFile(each.get()));
		}
		assertEquals("two", Files.readString(temp.resolve("data/bin/teseract")));
	}

	@Test
	void saysWhatIsWrong() throws Exception {
		CoreProgram mod = mod("0.1.0", "one");
		assertEquals(CoreProgram.NO_PROGRAM, assertThrows(CoreClient.CannotStart.class, () -> mod.install("macos-arm64")).reason());
		assertEquals(CoreProgram.NO_PROGRAM, assertThrows(CoreClient.CannotStart.class, () -> mod.install(null)).reason());
		Files.writeString(temp.resolve("data"), "a file where the folder should be");
		assertEquals(CoreProgram.CANNOT_WRITE, assertThrows(CoreClient.CannotStart.class, () -> mod.install(TARGET)).reason());
		System.setProperty(CoreProgram.COMMAND, temp.resolve("nothing-here").toString());
		try {
			Files.delete(temp.resolve("data"));
			assertEquals(CoreProgram.CANNOT_RUN, assertThrows(CoreClient.CannotStart.class, mod::start).reason());
		} finally {
			System.clearProperty(CoreProgram.COMMAND);
		}
	}

	/** See {@link CoreProgram}: a wait for the end of a program that Java tells may never end. */
	@Test
	void nothingWaitsToBeToldThatAProgramEnds() throws Exception {
		Path classes = Path.of(CoreProgram.class.getProtectionDomain().getCodeSource().getLocation().toURI());
		int seen = 0;
		try (Stream<Path> all = Files.walk(classes)) {
			for (Path one : all.filter(file -> file.toString().endsWith(".class")).toList()) {
				seen++;
				// The names of all methods that a class calls are in it as they are.
				assertTrue(!Files.readString(one, java.nio.charset.StandardCharsets.ISO_8859_1).contains("onExit"), one + " uses onExit");
			}
		}
		assertTrue(seen > 100, "only " + seen + " classes in " + classes);
	}

	@Test
	void secretsOfTheLauncherStayBehind() {
		assertTrue(CoreProgram.isSecret("MC_ACCESS_TOKEN"));
		assertTrue(CoreProgram.isSecret("proxyPassword"));
		assertTrue(!CoreProgram.isSecret("DBUS_SESSION_BUS_ADDRESS") && !CoreProgram.isSecret("DISPLAY"));
	}
}
