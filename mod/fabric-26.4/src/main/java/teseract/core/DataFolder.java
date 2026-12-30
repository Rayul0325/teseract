package teseract.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Locale;
import java.util.Map;

/** The one Teseract folder of this user, wherever the game is installed. The core looks in the same place. */
public final class DataFolder {
	private DataFolder() {}

	/** {@code -Dteseract.data=<folder>} moves it, for tests and for the hidden games the core starts. */
	public static Path find() {
		String set = System.getProperty("teseract.data");
		return set != null ? Path.of(set).toAbsolutePath().normalize() : usual(System.getProperty("os.name"), System.getProperty("user.home"), System.getenv());
	}

	/**
	 * Makes this folder in the Teseract folder, and whatever is missing above it. On Mac and Linux only this user can look into what is made,
	 * from the first moment on: recordings have the chat and the homes of other people in them. On Windows the folder above is closed already.
	 */
	public static void make(Path folder) throws IOException {
		boolean modes = folder.getFileSystem().supportedFileAttributeViews().contains("posix");
		FileAttribute<?>[] mine = modes ? new FileAttribute<?>[] {PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))} : new FileAttribute<?>[0];
		Files.createDirectories(folder, mine);
	}

	static Path usual(String system, String home, Map<String, String> environment) {
		String name = system.toLowerCase(Locale.ROOT);
		if (name.startsWith("mac")) return Path.of(home, "Library", "Application Support", "Teseract");
		if (name.startsWith("windows")) {
			String roaming = environment.get("APPDATA");
			return roaming != null && !roaming.isBlank() ? Path.of(roaming, "Teseract") : Path.of(home, "AppData", "Roaming", "Teseract");
		}
		return Path.of(home, ".local", "share", "teseract");
	}
}
