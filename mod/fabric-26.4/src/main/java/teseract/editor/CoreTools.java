package teseract.editor;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.concurrent.CompletableFuture;
import teseract.core.Core;
import teseract.editor.model.Tools;

/** The tools of the real core. */
public final class CoreTools implements Tools {
	@Override
	public CompletableFuture<JsonElement> call(String tool, JsonObject args) {
		return Core.client().tool(tool, args);
	}

	@Override
	public boolean isLinked() {
		return Core.client().isConnected();
	}
}
