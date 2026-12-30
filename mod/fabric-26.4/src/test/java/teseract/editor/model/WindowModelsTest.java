package teseract.editor.model;

import static com.mojang.blaze3d.platform.InputConstants.*;
import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import teseract.editor.model.Keys.Action;
import teseract.editor.model.Keys.Combo;
import teseract.link.Facts;
import teseract.link.Json;

/** What is behind the windows of the editor. */
class WindowModelsTest {
	// ---- keys

	private final Keys keys = new Keys();

	private static Combo key(int key) {
		return new Combo(key, false, false);
	}

	@Test
	void everyActionHasAKeyOfItsOwn() {
		for (Action one : Action.values()) {
			assertEquals(List.of(), keys.clashes(one), one.name());
			for (Combo each : keys.of(one)) assertEquals(one, keys.find(each));
		}
		assertEquals(Action.FIVE_BACK, keys.find(new Combo(KEY_LEFT, false, true)));
		assertEquals(Action.SECOND_BACK, keys.find(new Combo(KEY_COMMA, false, true)));
		assertEquals(Action.MARK_IN, keys.find(key(KEY_I)));
		assertEquals(Action.GO_IN, keys.find(new Combo(KEY_I, false, true)));
		assertEquals(Action.CLEAR_IN, keys.find(new Combo(KEY_I, true, true)));
		assertEquals(Action.CLEAR_IN, keys.find(new Combo(KEY_I, false, false, true)), "as on a Mac");
		assertEquals(Action.CUT, keys.find(new Combo(KEY_X, true, false)));
		assertEquals(Action.EXPORT, keys.find(new Combo(KEY_M, true, false)));
		assertEquals(Action.CAMERA, keys.find(new Combo(KEY_C, false, true)), "shift means nothing here");
		assertEquals(Action.COPY, keys.find(new Combo(KEY_C, true, false)));
		assertEquals(Action.NUDGE_FORWARD, keys.find(new Combo(KEY_RIGHT, false, false, true)));
		assertEquals(Action.NUDGE_FAR_FORWARD, keys.find(new Combo(KEY_RIGHT, false, true, true)));
		assertEquals(Action.CAMERA, keys.find(new Combo(KEY_C, false, false, true)), "neither does alt");
		assertEquals(Action.CAMERA, keys.find(new Combo(KEY_C, false, true, true)));
		assertNull(keys.find(key(KEY_W)));
	}

	@Test
	void anotherKeyTakesThePlaceOfAllBefore() {
		keys.set(Action.DELETE, key(KEY_P));
		assertEquals(Action.DELETE, keys.find(key(KEY_P)));
		assertNull(keys.find(key(KEY_DELETE)));
		assertNull(keys.find(key(KEY_BACKSPACE)));
		keys.reset(Action.DELETE);
		assertEquals(Action.DELETE, keys.find(key(KEY_BACKSPACE)));
		keys.set(Action.PLAY, key(KEY_P));
		keys.reset(Action.PLAY);
		assertTrue(keys.isUsual(Action.PLAY));
	}

	@Test
	void aClashIsSeenOnBothSidesAndTheOneThatWasChosenWins() {
		keys.set(Action.MARKER, key(KEY_C));
		assertEquals(List.of(Action.CAMERA), keys.clashes(Action.MARKER));
		assertEquals(List.of(Action.MARKER), keys.clashes(Action.CAMERA));
		assertEquals(Action.MARKER, keys.find(key(KEY_C)));
		keys.set(Action.CAMERA, key(KEY_M));
		assertEquals(List.of(), keys.clashes(Action.MARKER));
	}

	@Test
	void whoeverFliesCanStillPutTheCameraDown() {
		Keys keys = new Keys();
		Combo c = new Combo(KEY_C, false, false);
		assertEquals(Action.CAMERA, keys.inFlight(c, c));
		assertEquals(Action.CAMERA, keys.inFlight(new Combo(KEY_C, false, true), c), "while sneaking");
		assertEquals(Action.CAMERA, keys.inFlight(new Combo(KEY_C, true, false), c), "while sprinting it is not copying");
		assertNull(keys.inFlight(new Combo(KEY_C, true, false), null), "with Command on a Mac it is copying");
		assertNull(keys.inFlight(new Combo(KEY_V, false, false), new Combo(KEY_V, false, false)));
		keys.set(Action.CAMERA, new Combo(KEY_K, false, true));
		assertEquals(Action.CAMERA, keys.inFlight(new Combo(KEY_K, false, true), new Combo(KEY_K, false, false)));
		assertNull(keys.inFlight(c, c));
	}

	@Test
	void keysOutliveTheGame() {
		keys.set(Action.UNDO, new Combo(KEY_U, true, true));
		keys.set(Action.PLAY, key(KEY_P));
		Keys next = new Keys();
		next.read(keys.write());
		assertEquals(Action.UNDO, next.find(new Combo(KEY_U, true, true)));
		assertEquals(Action.PLAY, next.find(key(KEY_P)));
		assertTrue(next.isUsual(Action.REDO));
		// Whatever somebody has written into the file.
		assertTrue(next.read(keys.write()));
		assertFalse(next.read(JsonParser.parseString("{\"play\": 5, \"undo\": [], \"redo\": [\"nonsense\"], \"copy\": [{}], \"unknown\": [\"4\"], \"marker\": [\"19\"]}").getAsJsonObject()));
		assertEquals(Action.MARKER, next.find(key(KEY_P)));
		for (Action one : Action.values()) if (one != Action.MARKER) assertTrue(next.isUsual(one), one.name());
	}

	/** The usual keys have changed. Whoever had chosen others keeps them, also where one of them does something else now. */
	@Test
	void whoHasChangedKeysKeepsThem() {
		assertTrue(keys.read(JsonParser.parseString("{\"slower\": [\"" + KEY_J + "\"], \"play\": [\"" + KEY_L + "\"], \"second_back\": [\"shift+" + KEY_LEFT + "\"]}").getAsJsonObject()));
		assertEquals(Action.SLOWER, keys.find(key(KEY_J)));
		assertEquals(Action.PLAY, keys.find(key(KEY_L)));
		assertEquals(Action.SECOND_BACK, keys.find(new Combo(KEY_LEFT, false, true)));
		assertEquals(List.of(Action.SHUTTLE_BACK), keys.clashes(Action.SLOWER), "and the window says so");
	}

	/** Z lies elsewhere on a German keyboard, and a Korean one has no Latin letters. */
	@Test
	void aDamagedFileIsKept(@org.junit.jupiter.api.io.TempDir java.nio.file.Path folder) throws java.io.IOException {
		java.nio.file.Path file = folder.resolve("editor-keys.json");
		KeysFile keysFile = new KeysFile(file, keys);
		assertNull(keysFile.load(), "there is none yet");
		keys.set(Action.PLAY, key(KEY_P));
		keysFile.save();
		keys.resetAll();
		assertNull(keysFile.load());
		assertEquals(Action.PLAY, keys.find(key(KEY_P)));
		for (String damaged : List.of("{\"play\": [\"19", "[]", "{\"play\": 5, \"marker\": [\"19\"]}")) {
			java.nio.file.Files.writeString(file, damaged);
			java.nio.file.Path kept = keysFile.load();
			assertEquals(damaged, java.nio.file.Files.readString(Objects.requireNonNull(kept)));
			assertTrue(keys.isUsual(Action.PLAY));
			assertNull(keysFile.load(), "said only once");
		}
		assertEquals(Action.MARKER, keys.find(key(KEY_P)), "what could be read counts");
		assertEquals(4, folder.toFile().list().length, "each of them is there");
	}

	@Test
	void whatIsWrongIsSaidUntilItIsPutAway() {
		Problems problems = new Problems(tools);
		problems.refresh();
		String away = "{\"error\": \"not_found\", \"message\": \"away\", \"hint\": \"connect it\", \"setting\": \"recordings_dir\", \"folder\": \"/disk\", \"there\": false}";
		answer("status", "{\"problems\": [" + away + ", {\"error\": \"internal\", \"message\": \"b\", \"hint\": \"c\"}]}");
		assertEquals(2, problems.all().size());
		assertEquals(new Problems.Problem("away", "connect it", "recordings_dir", "/disk", false), problems.unseen().getFirst());
		problems.putAway(problems.unseen().getFirst());
		assertEquals(List.of("b"), problems.unseen().stream().map(Problems.Problem::message).toList());
		problems.refresh();
		answer("status", "{\"problems\": [" + away + "]}");
		assertTrue(problems.unseen().isEmpty() && problems.all().size() == 1);
		// The disk is back, which is another thing to say.
		problems.refresh();
		answer("status", "{\"problems\": [" + away.replace("false", "true") + "]}");
		assertTrue(problems.unseen().getFirst().there());
	}

	@Test
	void aVideoThatWasChangedIsNotDeletedWithoutAWord() {
		Videos videos = new Videos(tools);
		var deleted = videos.delete(JOB);
		answer("export_delete", "{\"job_id\": \"" + JOB + "\", \"item\": null, \"kept\": [\"/videos/a.mp4\"]}");
		assertEquals(new Videos.Deleted(null, List.of("/videos/a.mp4")), deleted.join());
		answer("exports_list", "{\"items\": [], \"next_cursor\": null}");
		deleted = videos.delete(JOB);
		answer("export_delete", "{\"job_id\": \"" + JOB + "\", \"item\": {\"id\": \"" + new UUID(0, 9) + "\"}, \"kept\": []}");
		assertEquals(new Videos.Deleted(new UUID(0, 9), List.of()), deleted.join());
	}

	@Test
	void blenderGetsTheRateThatTheCoreHasWrittenFor() {
		// As in gltf.rs: rounded, and at least 1.
		assertEquals(30, Times.wholeRate(30000 / 1001.0));
		assertEquals(24, Times.wholeRate(24000 / 1001.0));
		assertEquals(24, Times.wholeRate(24.3));
		assertEquals(13, Times.wholeRate(12.5));
		assertEquals(1, Times.wholeRate(0.2));
	}

	@Test
	void aNumberSaysWhetherItWasTooLarge() {
		Field tilt = Kind.CAMERA.fields.get(4);
		assertEquals(120, tilt.raw("120", 0));
		assertEquals(90, tilt.read("120", 0));
		assertTrue(tilt.isLimited(120) && !tilt.isLimited(90) && !tilt.isLimited(-90));
		assertTrue(Double.isNaN(tilt.raw("up", 0)));
	}

	@Test
	void commandsGoByTheLetter() {
		assertEquals(Action.UNDO, keys.find(Combo.of(KEY_Y, KEYCODE_Z, true, false, false)));
		assertEquals(Action.UNDO, keys.find(Combo.of(KEY_Z, 0x3141, true, false, false)));
		assertEquals(Action.CAMERA, keys.find(Combo.of(KEY_C, 0x314A, false, false, false)));
	}

	// ---- a core that answers when a test wants it

	private record Call(String tool, JsonObject args, CompletableFuture<JsonElement> answer) {}

	private final ArrayDeque<Call> calls = new ArrayDeque<>();
	private final Tools tools = new Tools() {
		@Override
		public CompletableFuture<JsonElement> call(String tool, JsonObject args) {
			Call call = new Call(tool, args.deepCopy(), new CompletableFuture<>());
			calls.add(call);
			return call.answer;
		}

		@Override
		public boolean isLinked() {
			return true;
		}
	};

	private JsonObject answer(String tool, String json) {
		Call call = calls.remove();
		assertEquals(tool, call.tool);
		call.answer.complete(JsonParser.parseString(json));
		return call.args;
	}

	@Test
	void aSettingIsThatOfTheCore() {
		Preferences all = new Preferences(tools);
		assertFalse(all.isThere() || all.on("auto_record"));
		all.refresh();
		answer("settings_get", "{\"auto_record\": false, \"worker_max\": 1, \"exports_dir\": null, \"language\": \"auto\"}");
		assertNull(all.text("exports_dir"));
		all.set("auto_record", new JsonPrimitive(true));
		assertTrue(all.isChanging() && all.isChanging("auto_record") && !all.isChanging("recordings_dir"));
		assertFalse(all.on("auto_record"), "not before the core says so");
		answer("settings_set", "{\"key\": \"auto_record\", \"value\": true}");
		assertTrue(all.on("auto_record") && !all.isChanging());
		answer("settings_get", "{\"auto_record\": true, \"worker_max\": 2}");
		assertEquals(2, all.number("worker_max"));
	}

	private static final UUID JOB = new UUID(0, 5);

	private static String job(UUID id, String state, long done, String at) {
		return """
				{"id": "%s", "scene_id": "%s", "name": "one", "requested_by": "human", "drawn_by": "main", "state": "%s", "pause_reason": null, "progress": 0.5, "frames_done": %d, "frames_total": 100, "output_paths": [], "error": null, "created_at": "%s"}"""
				.formatted(id, new UUID(0, 1), state, done, at);
	}

	@Test
	void videosFollowTheNews() {
		Videos videos = new Videos(tools);
		videos.refresh();
		Call asked = calls.remove();
		videos.heard(Json.GSON.fromJson(job(JOB, "done", 100, "2026-12-25T01:00:00Z"), Facts.ExportJob.class));
		// The core had made this answer before.
		asked.answer.complete(JsonParser.parseString("{\"items\": [" + job(JOB, "running", 40, "2026-12-25T01:00:00Z") + ", " + job(new UUID(0, 6), "queued", 0, "2026-12-25T02:00:00Z") + ", " + job(new UUID(0, 7), "cancelled", 0, "2026-12-25T03:00:00Z") + "], \"next_cursor\": null}"));
		assertEquals(List.of(Facts.JobState.QUEUED, Facts.JobState.DONE), videos.all().stream().map(Facts.ExportJob::state).toList());
		// One waits, so somebody looks why.
		videos.look(1_000_000_000L);
		answer("status", "{\"core\": {\"exports_folder\": \"/videos\"}, \"getting_ffmpeg\": {\"bytes_done\": 25, \"bytes_total\": 100}}");
		assertEquals(0.25, videos.getting());
		videos.look(1_100_000_000L);
		assertTrue(calls.isEmpty(), "not all the time");
		videos.look(1_500_000_000L);
		answer("status", "{\"core\": {\"exports_folder\": \"/videos\"}}");
		assertTrue(videos.getting() < 0);
	}

	@Test
	void aRefusedVideoSaysWhy() {
		Videos videos = new Videos(tools);
		var started = videos.start(new UUID(0, 1));
		answer("export_start", "{\"items\": [{\"scene_id\": \"" + new UUID(0, 1) + "\", \"error\": {\"error\": \"invalid_argument\", \"message\": \"no length\", \"hint\": \"one more keyframe\"}}]}");
		Throwable why = assertThrows(java.util.concurrent.CompletionException.class, started::join).getCause();
		assertEquals("one more keyframe", Objects.requireNonNull(((Videos.Refused) why).error()).hint());
	}

	@Test
	void theTrashComesInPages() {
		Bin bin = new Bin(tools);
		bin.refresh();
		answer("trash_list", "{\"items\": [{\"id\": \"" + new UUID(0, 1) + "\", \"kind\": \"scene\", \"name\": \"old\", \"deleted_at\": \"2026-12-24T01:00:00Z\"}], \"next_cursor\": \"0.x\"}");
		assertNull(bin.all());
		assertEquals("0.x", answer("trash_list", "{\"items\": [{\"id\": \"" + new UUID(0, 2) + "\", \"kind\": \"recording\", \"name\": \"new\", \"deleted_at\": \"2026-12-25T01:00:00Z\"}], \"next_cursor\": null}").get("cursor").getAsString());
		assertEquals(List.of("new", "old"), Objects.requireNonNull(bin.all()).stream().map(Bin.Item::name).toList());
		var emptied = bin.empty();
		answer("trash_empty", "{\"items\": 2, \"left\": 1, \"bytes\": 1000}");
		assertEquals(new Bin.Emptied(2, 1, 1000), emptied.join());
	}

	@Test
	void aSettingOfTheVideoIsSeenAtOnce() {
		FakeCore core = new FakeCore();
		Desk desk = new Desk(core, FakeCore.SCENE, new Desk.Listener() {
			@Override
			public void changed() {}

			@Override
			public void failed(Throwable why) {}

			@Override
			public void gone() {}
		});
		core.all();
		JsonObject some = new JsonObject();
		some.addProperty("width", 1080);
		some.addProperty("height", 1920);
		some.addProperty("format", "png_sequence");
		desk.export(some);
		Facts.ExportSettings now = Objects.requireNonNull(desk.scene()).export();
		assertEquals("1080x1920 png_sequence 60.0", now.width() + "x" + now.height() + " " + now.format() + " " + now.fps());
		assertEquals(3, core.open.element().args().getAsJsonObject("settings").size(), "only what was changed");
	}
}
