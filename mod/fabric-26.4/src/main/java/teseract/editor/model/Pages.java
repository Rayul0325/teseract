package teseract.editor.model;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Tools that answer with a list give it in pages. */
final class Pages {
	private Pages() {}

	/** All of them. */
	static CompletableFuture<List<JsonElement>> all(Tools tools, String tool, JsonObject args) {
		return next(tools, tool, args, new ArrayList<>());
	}

	private static CompletableFuture<List<JsonElement>> next(Tools tools, String tool, JsonObject args, List<JsonElement> found) {
		return tools.call(tool, args.deepCopy()).thenCompose(answer -> {
			JsonObject page = answer.getAsJsonObject();
			page.getAsJsonArray("items").forEach(found::add);
			JsonElement next = page.get("next_cursor");
			if (next == null || next.isJsonNull()) return CompletableFuture.completedFuture(found);
			JsonObject more = args.deepCopy();
			more.add("cursor", next);
			return next(tools, tool, more, found);
		});
	}
}
