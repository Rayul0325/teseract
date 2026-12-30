package teseract.editor.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

class ArrivalsTest {
	private static final UUID ID = new UUID(1, 1), OTHER = new UUID(1, 2);

	private String answer = "{\"items\": []}";
	private final List<String> calls = new ArrayList<>();
	private final List<Arrivals.End> ends = new ArrayList<>();
	private final java.util.Set<UUID> mine = new java.util.HashSet<>();
	private final Tools tools = new Tools() {
		@Override
		public CompletableFuture<JsonElement> call(String tool, JsonObject args) {
			calls.add(tool);
			return CompletableFuture.completedFuture(JsonParser.parseString(tool.equals("import_status") ? answer : one(next, "waiting", "")));
		}

		@Override
		public boolean isLinked() {
			return true;
		}
	};
	private Arrivals arrivals = new Arrivals(tools, mine, ends::add);
	private long now;
	private UUID next = ID;

	private static String one(UUID id, String state, String more) {
		return "{\"recording_id\": \"" + id + "\", \"file_name\": \"a.zip\", \"state\": \"" + state + "\", \"progress\": 0.5" + more + "}";
	}

	private void look(String... items) {
		answer = "{\"items\": [" + String.join(",", items) + "]}";
		now += 1_000_000_000;
		arrivals.look(now);
	}

	@Test
	void whatIsBroughtInIsShownUntilItIsThere() {
		look();
		look();
		assertEquals(List.of("import_status"), calls, "without any it asks once");
		answer = "{\"items\": [" + one(ID, "waiting", "") + "]}";
		arrivals.bring("/a.zip", _ -> {});
		assertEquals(List.of(new Arrivals.Arrival(ID, "a.zip", true, 0.5)), arrivals.all());
		look(one(ID, "running", ""));
		assertEquals(List.of(new Arrivals.Arrival(ID, "a.zip", false, 0.5)), arrivals.all());
		look(one(ID, "done", ""));
		assertEquals(List.of(new Arrivals.Arrived(ID)), ends);
		assertTrue(arrivals.all().isEmpty());
		int before = calls.size();
		look(one(ID, "done", ""));
		assertEquals(before, calls.size(), "and then it asks no more");
	}

	@Test
	void whatAnAiBringsInChangesNothingForTheUser() {
		look(one(ID, "running", ""), one(OTHER, "running", ""));
		assertEquals(2, arrivals.all().size());
		look(one(ID, "failed", ", \"error\": {\"error\": \"invalid\", \"message\": \"m\", \"hint\": \"h\"}"), one(OTHER, "done", ""));
		assertTrue(arrivals.all().isEmpty() && ends.isEmpty());
		arrivals.linked();
		look(one(ID, "running", ""));
		arrivals.linked();
		look();
		assertTrue(ends.isEmpty(), "nor when its core is gone");
	}

	@Test
	void whyItFailedIsToldOnceAndACancelledOneIsJustGone() {
		answer = "{\"items\": [" + one(ID, "waiting", "") + "," + one(OTHER, "waiting", "") + "]}";
		arrivals.bring("/a.zip", _ -> {});
		next = OTHER;
		arrivals.bring("/a.zip", _ -> {});
		look(one(ID, "running", ""), one(OTHER, "running", ""));
		look(one(ID, "failed", ", \"error\": {\"error\": \"invalid\", \"message\": \"m\", \"hint\": \"h\"}"), one(OTHER, "cancelled", ""));
		look(one(ID, "failed", ", \"error\": {\"error\": \"invalid\", \"message\": \"m\", \"hint\": \"h\"}"), one(OTHER, "cancelled", ""));
		assertEquals(List.of(new Arrivals.Failed("a.zip", "m", "h")), ends);
	}

	@Test
	void aCoreThatWentAwayTookItAlong() {
		answer = "{\"items\": [" + one(ID, "running", "") + "]}";
		arrivals.bring("/a.zip", _ -> {});
		arrivals.linked();
		look();
		assertEquals(List.of(new Arrivals.Lost(ID)), ends);
	}

	/** Somebody closes the list and opens it again. */
	@Test
	void whoComesBackHearsWhatBecameOfIt() {
		answer = "{\"items\": [" + one(ID, "waiting", "") + "]}";
		arrivals.bring("/a.zip", _ -> {});
		arrivals = new Arrivals(tools, mine, ends::add);
		look(one(ID, "failed", ", \"error\": {\"error\": \"invalid\", \"message\": \"m\", \"hint\": \"h\"}"));
		assertEquals(List.of(new Arrivals.Failed("a.zip", "m", "h")), ends);
		arrivals = new Arrivals(tools, mine, ends::add);
		look(one(ID, "failed", ", \"error\": {\"error\": \"invalid\", \"message\": \"m\", \"hint\": \"h\"}"));
		assertEquals(1, ends.size());
	}

	@Test
	void whatWasOverBeforeIsNoNews() {
		look(one(ID, "done", ""));
		assertTrue(ends.isEmpty() && arrivals.all().isEmpty());
	}
}
