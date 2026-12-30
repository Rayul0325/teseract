package teseract.editor.model;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.concurrent.CompletableFuture;

/** The tools of the core. Answers come on the thread that asked, in the order in which the core gave them. */
public interface Tools {
	/** Fails with a {@link teseract.link.CoreFailure}. */
	CompletableFuture<JsonElement> call(String tool, JsonObject args);

	boolean isLinked();
}
