package teseract.editor.model;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.jspecify.annotations.Nullable;

/** The settings, as the core has them. */
public final class Preferences {
	private final Tools tools;
	private final Refresh refresh = new Refresh(this::ask);
	private @Nullable JsonObject all;
	private final List<String> changing = new ArrayList<>();

	public Preferences(Tools tools) {
		this.tools = tools;
	}

	/** There is a core, or somebody has changed something. */
	public void refresh() {
		refresh.now();
	}

	private CompletableFuture<?> ask() {
		return tools.call("settings_get", new JsonObject()).handle((answer, failure) -> {
			if (failure == null) all = answer.getAsJsonObject();
			return null;
		});
	}

	/** Whether they are known. */
	public boolean isThere() {
		return all != null;
	}

	/** Whether this is on. False as long as nobody knows. */
	public boolean on(String key) {
		return all != null && all.has(key) && all.get(key).getAsBoolean();
	}

	public double number(String key) {
		return all == null || !all.has(key) ? 0 : all.get(key).getAsDouble();
	}

	/** Null if it is not set, or not known. */
	public @Nullable String text(String key) {
		JsonElement one = all == null ? null : all.get(key);
		return one == null || one.isJsonNull() || one.getAsString().isEmpty() ? null : one.getAsString();
	}

	/** Whether the core is still at work with a change. Moving a folder takes its time. */
	public boolean isChanging() {
		return !changing.isEmpty();
	}

	/** The same for one of them. */
	public boolean isChanging(String key) {
		return changing.contains(key);
	}

	/** The answer has {@code left} if files could not be moved. */
	public CompletableFuture<JsonObject> set(String key, JsonElement value) {
		JsonObject args = new JsonObject();
		args.addProperty("key", key);
		args.add("value", value);
		changing.add(key);
		return tools.call("settings_set", args).thenApply(JsonElement::getAsJsonObject).whenComplete((answer, failure) -> {
			changing.remove(key);
			if (failure == null && all != null) all.add(key, answer.get("value"));
			refresh.now();
		});
	}
}
