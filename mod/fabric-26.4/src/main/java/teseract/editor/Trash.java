package teseract.editor;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.UUID;
import java.util.function.Consumer;

/** Bringing back what was just deleted. */
final class Trash {
	private Trash() {}

	/** The item in the answer of a tool that deletes. */
	static UUID item(JsonElement answer) {
		return UUID.fromString(answer.getAsJsonObject().getAsJsonObject("item").get("id").getAsString());
	}

	static void restore(UUID item, Consumer<Throwable> failed) {
		JsonObject args = new JsonObject();
		args.addProperty("item_id", item.toString());
		new CoreTools().call("trash_restore", args).whenComplete((_, failure) -> {
			if (failure != null) failed.accept(failure);
		});
	}
}
