package teseract.editor.model;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import org.jspecify.annotations.Nullable;
import teseract.core.DataFolder;

/** Where the keys of the editor are kept between two games. */
public final class KeysFile {
	private final Path file;
	private final Keys keys;

	public KeysFile(Path file, Keys keys) {
		this.file = file;
		this.keys = keys;
	}

	/**
	 * Reads them. Whatever cannot be read is as usual, and then the file is put aside, so that nobody writes over the work of the user: the result is where it is now. Null if all
	 * is well.
	 */
	public @Nullable Path load() {
		if (!Files.exists(file)) return null;
		boolean whole = false;
		try {
			whole = keys.read(JsonParser.parseString(Files.readString(file)).getAsJsonObject());
		} catch (IOException | RuntimeException e) {
			keys.resetAll();
		}
		if (whole) return null;
		Path aside = file;
		for (int n = 1; Files.exists(aside); n++) aside = file.resolveSibling("editor-keys.damaged" + (n == 1 ? "" : "-" + n) + ".json");
		try {
			Files.move(file, aside);
			save();
			return aside;
		} catch (IOException e) {
			return Files.exists(aside) ? aside : file;
		}
	}

	/** All of it or nothing: a game that ends in the middle leaves the old file. */
	public void save() throws IOException {
		DataFolder.make(file.toAbsolutePath().getParent());
		Path next = file.resolveSibling(file.getFileName() + ".new");
		Files.writeString(next, keys.write().toString());
		Files.move(next, file, StandardCopyOption.REPLACE_EXISTING);
	}
}
