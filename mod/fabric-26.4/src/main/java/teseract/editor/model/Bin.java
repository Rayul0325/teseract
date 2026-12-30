package teseract.editor.model;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.jspecify.annotations.Nullable;

/** The trash. */
public final class Bin {
	/** {@code kind}: recording, scene or export. */
	public record Item(UUID id, String kind, String name, Instant deletedAt) {}

	/** What emptying did: how many things are gone, how many could not be deleted, and how much room there is now. */
	public record Emptied(int items, int left, long bytes) {}

	private final Tools tools;
	private final Refresh refresh = new Refresh(this::ask);
	private @Nullable List<Item> all;

	public Bin(Tools tools) {
		this.tools = tools;
	}

	public void refresh() {
		refresh.now();
	}

	private CompletableFuture<?> ask() {
		return items(tools).handle((found, failure) -> {
			if (failure == null) all = found;
			return null;
		});
	}

	/** What is in the trash now. What was deleted last comes first. */
	public static CompletableFuture<List<Item>> items(Tools tools) {
		return Pages.all(tools, "trash_list", new JsonObject()).thenApply(found -> {
			List<Item> read = new ArrayList<>();
			for (JsonElement one : found) {
				JsonObject item = one.getAsJsonObject();
				read.add(new Item(UUID.fromString(item.get("id").getAsString()), item.get("kind").getAsString(), item.get("name").getAsString(), Instant.parse(item.get("deleted_at").getAsString())));
			}
			read.sort(Comparator.comparing(Item::deletedAt).reversed());
			return List.copyOf(read);
		});
	}

	/** What was deleted last comes first. Null until it is known. */
	public @Nullable List<Item> all() {
		return all;
	}

	public CompletableFuture<JsonElement> restore(UUID item) {
		JsonObject args = new JsonObject();
		args.addProperty("item_id", item.toString());
		return tools.call("trash_restore", args).whenComplete((_, _) -> refresh.now());
	}

	/** For good. Ask the user before. */
	public CompletableFuture<Emptied> empty() {
		return tools.call("trash_empty", new JsonObject()).thenApply(answer -> {
			JsonObject said = answer.getAsJsonObject();
			return new Emptied(said.get("items").getAsInt(), said.get("left").getAsInt(), said.get("bytes").getAsLong());
		}).whenComplete((_, _) -> refresh.now());
	}
}
