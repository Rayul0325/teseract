package teseract.editor.model;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import org.jspecify.annotations.Nullable;

/** What the core says that the user should know and put right, such as recordings on a disk that is not connected. */
public final class Problems {
	/** {@code setting} is the folder in the settings that this is about, and {@code folder} the one that puts it right, if there is one. {@code there} is whether that can be chosen now. */
	public record Problem(String message, String hint, @Nullable String setting, @Nullable String folder, boolean there) {}

	private final Tools tools;
	private final Refresh refresh = new Refresh(this::ask);
	private List<Problem> all = List.of();
	private final Set<Problem> away = new HashSet<>();

	public Problems(Tools tools) {
		this.tools = tools;
	}

	public void refresh() {
		refresh.now();
	}

	private CompletableFuture<?> ask() {
		return tools.call("status", new JsonObject()).handle((answer, failure) -> {
			if (failure != null) return null;
			List<Problem> read = new ArrayList<>();
			JsonElement problems = answer.getAsJsonObject().get("problems");
			if (problems != null) for (JsonElement one : problems.getAsJsonArray()) {
				JsonObject problem = one.getAsJsonObject();
				String message = text(problem, "message"), hint = text(problem, "hint");
				if (message != null) read.add(new Problem(message, hint == null ? "" : hint, text(problem, "setting"), text(problem, "folder"), problem.has("there") && problem.get("there").getAsBoolean()));
			}
			all = List.copyOf(read);
			return null;
		});
	}

	private static @Nullable String text(JsonObject from, String name) {
		JsonElement one = from.get(name);
		return one == null || one.isJsonNull() ? null : one.getAsString();
	}

	public List<Problem> all() {
		return all;
	}

	/** Those that the user has not put away. */
	public List<Problem> unseen() {
		return all.stream().filter(one -> !away.contains(one)).toList();
	}

	/** Until the game is closed. */
	public void putAway(Problem one) {
		away.add(one);
	}
}
