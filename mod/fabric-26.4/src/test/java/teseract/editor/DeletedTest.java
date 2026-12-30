package teseract.editor;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayDeque;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import teseract.editor.model.Tools;

class DeletedTest {
	private static final UUID ONE = new UUID(0, 1), TWO = new UUID(0, 2);

	private final ArrayDeque<CompletableFuture<JsonElement>> asked = new ArrayDeque<>();
	private final Tools tools = new Tools() {
		@Override
		public CompletableFuture<JsonElement> call(String tool, JsonObject args) {
			CompletableFuture<JsonElement> answer = new CompletableFuture<>();
			asked.add(answer);
			return answer;
		}

		@Override
		public boolean isLinked() {
			return true;
		}
	};
	private final Deleted deleted = new Deleted();

	private static JsonElement trash(UUID... items) {
		StringBuilder all = new StringBuilder();
		for (UUID one : items) all.append(all.isEmpty() ? "" : ",").append("{\"id\": \"%s\", \"kind\": \"scene\", \"name\": \"x\", \"deleted_at\": \"2026-12-25T01:02:03Z\"}".formatted(one));
		return JsonParser.parseString("{\"items\": [" + all + "], \"next_cursor\": null}");
	}

	@Test
	void whatIsNotInTheTrashAnyMoreIsNotOffered() {
		deleted.add(new Studio.Gone("one", ONE));
		deleted.look(tools);
		asked.remove().complete(trash(ONE));
		assertFalse(deleted.isEmpty());
		deleted.look(tools);
		asked.remove().complete(trash());
		assertTrue(deleted.isEmpty());
	}

	@Test
	void whatWasDeletedAfterTheQuestionStays() {
		deleted.add(new Studio.Gone("one", ONE));
		deleted.look(tools);
		deleted.add(new Studio.Gone("two", TWO));
		asked.remove().complete(trash());
		assertFalse(deleted.isEmpty());
		deleted.look(tools);
		asked.remove().complete(trash(TWO));
		assertFalse(deleted.isEmpty());
	}

	@Test
	void withoutAnAnswerNothingChanges() {
		deleted.add(new Studio.Gone("one", ONE));
		deleted.look(tools);
		asked.remove().completeExceptionally(new IllegalStateException("no link"));
		assertFalse(deleted.isEmpty());
	}
}
