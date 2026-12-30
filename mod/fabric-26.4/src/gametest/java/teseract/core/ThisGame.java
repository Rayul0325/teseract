package teseract.core;

import com.google.gson.JsonObject;
import teseract.link.Json;

/** How this game was started, as the core hears it, for a test that starts another one beside the real core. */
public final class ThisGame {
	private ThisGame() {}

	public static JsonObject profile(String graphics) {
		return Json.GSON.toJsonTree(LaunchDescription.ofThisGame(graphics)).getAsJsonObject();
	}
}
