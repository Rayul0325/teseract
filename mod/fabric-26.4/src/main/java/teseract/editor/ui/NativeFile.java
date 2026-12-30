package teseract.editor.ui;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Properties;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import teseract.core.DataFolder;

/**
 * The native file of Dear ImGui for this computer. {@code imgui-java} would unpack it into the folder for temporary files, where other programs may change it and where some
 * computers do not run anything. So it goes into the Teseract folder, next to the core.
 */
final class NativeFile {
	private NativeFile() {}

	private static final String PATH = "imgui.library.path", INSIDE = "io/imgui/java/native-bin/";

	/** Its name, or null if there is none for this kind of computer. The one for the Mac has both processors in it. */
	static @Nullable String name(String system, String processor) {
		String os = system.toLowerCase(Locale.ROOT);
		boolean arm = processor.equals("aarch64") || processor.equals("arm64"), intel = processor.equals("amd64") || processor.equals("x86_64");
		if (os.startsWith("mac")) return arm || intel ? "libimgui-java64.dylib" : null;
		if (!intel) return null;
		return os.startsWith("windows") ? "imgui-java64.dll" : os.startsWith("linux") ? "libimgui-java64.so" : null;
	}

	/** Whether all of it is in {@code folder}. It only ever gets there as a whole, so its size says enough, and nobody waits until 19 MB are compared. */
	static boolean isThere(String name, Path folder, Function<String, @Nullable URL> modFile) throws IOException {
		Path file = folder.resolve(name);
		return Files.isRegularFile(file) && Files.size(file) == inside(name, modFile).openConnection().getContentLengthLong();
	}

	private static URL inside(String name, Function<String, @Nullable URL> modFile) throws IOException {
		URL inside = modFile.apply(INSIDE + name);
		if (inside == null) throw new IOException("this mod file has no " + name);
		return inside;
	}

	/** Puts it into {@code folder}, unless it is there already. */
	static void unpack(String name, Path folder, Function<String, @Nullable URL> modFile) throws IOException {
		if (isThere(name, folder, modFile)) return;
		DataFolder.make(folder);
		Path fresh = Files.createTempFile(folder, "imgui-", ".new"), file = folder.resolve(name);
		try {
			try (InputStream in = inside(name, modFile).openStream()) {
				Files.copy(in, fresh, StandardCopyOption.REPLACE_EXISTING);
			}
			try {
				Files.move(fresh, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			} catch (AtomicMoveNotSupportedException e) {
				Files.move(fresh, file, StandardCopyOption.REPLACE_EXISTING);
			}
		} finally {
			Files.deleteIfExists(fresh);
		}
	}

	/** The file for this computer. */
	private static String ours() throws IOException {
		String name = name(System.getProperty("os.name"), System.getProperty("os.arch"));
		if (name == null) throw new IOException("there is no Dear ImGui for " + System.getProperty("os.name") + " " + System.getProperty("os.arch"));
		return name;
	}

	private static Path folder() throws IOException {
		return DataFolder.find().resolve("bin").resolve("imgui-" + version(NativeFile.class.getClassLoader()));
	}

	/**
	 * Puts the file where it belongs and lets the system look at it. The first time that means writing 19 MB to a disk that may be busy, and later still the checks of the system, so not on
	 * the game's thread.
	 */
	@SuppressWarnings("restricted")
	static void prepare() throws IOException {
		unpack(ours(), folder(), NativeFile.class.getClassLoader()::getResource);
		System.load(folder().resolve(ours()).toAbsolutePath().toString());
	}

	/** Loads the class that needs it, after {@link #prepare}. Fails with whatever went wrong. */
	static void load() throws IOException {
		// Another mod may have its own wish.
		String others = System.getProperty(PATH);
		System.setProperty(PATH, folder().toAbsolutePath().toString());
		try {
			Class.forName("imgui.ImGui", true, NativeFile.class.getClassLoader());
		} catch (ClassNotFoundException e) {
			throw new IOException("imgui-java is missing", e);
		} finally {
			if (others == null) System.clearProperty(PATH);
			else System.setProperty(PATH, others);
		}
	}

	private static String version(ClassLoader loader) throws IOException {
		try (InputStream in = loader.getResourceAsStream("imgui/imgui-java.properties")) {
			if (in == null) throw new IOException("imgui-java is missing");
			Properties all = new Properties();
			all.load(in);
			return all.getProperty("imgui.java.version", "0").replaceAll("[^0-9A-Za-z.-]", "");
		}
	}
}
