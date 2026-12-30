package teseract.editor.model;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import teseract.core.DataFolder;

/** Which groups of the inspector are folded, kept between two games. Only what somebody has changed is written down. Whoever writes last wins, and a file that cannot be read is worth nothing. */
public final class Folds {
	/** Folded until somebody opens them: not everybody needs them, and what is above would be out of sight. */
	private static final Set<String> AT_FIRST = Set.of("hide", "hud");

	private final Path file;
	private final Map<String, Boolean> changed = new TreeMap<>();

	public Folds(Path file) {
		this.file = file;
		try {
			if (!Files.exists(file)) return;
			for (Map.Entry<String, JsonElement> one : JsonParser.parseString(Files.readString(file)).getAsJsonObject().getAsJsonObject("folded").entrySet()) changed.put(one.getKey(), one.getValue().getAsBoolean());
		} catch (IOException | RuntimeException e) {
			changed.clear();
		}
	}

	public boolean isFolded(String group) {
		return changed.getOrDefault(group, AT_FIRST.contains(group));
	}

	/** Folds it or opens it. False if that is only for this time. */
	public boolean fold(String group, boolean folded) {
		if (isFolded(group) == folded) return true;
		if (folded == AT_FIRST.contains(group)) changed.remove(group);
		else changed.put(group, folded);
		JsonObject all = new JsonObject(), groups = new JsonObject();
		changed.forEach(groups::addProperty);
		all.add("folded", groups);
		try {
			DataFolder.make(file.toAbsolutePath().getParent());
			// Never half a file, and never that of another game.
			Path next = file.resolveSibling(file.getFileName() + "." + ProcessHandle.current().pid() + ".new");
			Files.writeString(next, all.toString());
			Files.move(next, file, StandardCopyOption.REPLACE_EXISTING);
			return true;
		} catch (IOException e) {
			return false;
		}
	}
}
