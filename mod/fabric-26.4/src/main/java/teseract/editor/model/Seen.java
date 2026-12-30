package teseract.editor.model;

import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** What a scene hides and shows by name, for whoever changes it with switches. The narrower entry wins, so to hide something is not always to write a "no": it can also be to take a "yes" away. */
public final class Seen {
	private Seen() {}

	/** Entries that speak of everything of a sort. They have switches of their own. */
	public static final List<String> WHOLE = List.of("players", "entities", "blocks", "particles", "beacon_beams");

	/** What speaks of the same thing, but more broadly. Null if there is nothing, or for a single one, whose kind is not in its name. */
	public static @Nullable String broader(String entry) {
		return entry.startsWith("block:") ? "blocks" : entry.startsWith("entity:") ? "entities" : entry.startsWith("particle:") ? "particles" : null;
	}

	/** Whether it is seen as long as nobody says anything about just this one. {@code kind} is the broader entry of a single creature, or null for all others. */
	public static boolean usually(Map<String, Boolean> visible, String entry, @Nullable String kind) {
		String broader = kind != null ? kind : broader(entry);
		return broader == null || isShown(visible, broader, null);
	}

	public static boolean isShown(Map<String, Boolean> visible, String entry, @Nullable String kind) {
		Boolean own = visible.get(entry);
		return own != null ? own : usually(visible, entry, kind);
	}

	/** What to tell the core so that all of these are shown, or hidden. Null as a value takes an entry away. */
	public static JsonObject change(Map<String, Boolean> visible, Collection<String> entries, @Nullable String kind, boolean shown) {
		JsonObject some = new JsonObject();
		for (String one : entries) put(some, one, shown == usually(visible, one, kind) ? null : shown);
		return some;
	}

	/** As if nobody had ever said anything about these. */
	public static JsonObject forget(Collection<String> entries) {
		JsonObject some = new JsonObject();
		for (String one : entries) put(some, one, null);
		return some;
	}

	private static void put(JsonObject to, String entry, @Nullable Boolean shown) {
		to.add(entry, shown == null ? JsonNull.INSTANCE : new JsonPrimitive(shown));
	}
}
