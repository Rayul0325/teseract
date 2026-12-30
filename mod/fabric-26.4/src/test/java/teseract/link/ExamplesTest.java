package teseract.link;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Reads and writes the examples that the core's own tests use, so that both sides stay equal. */
class ExamplesTest {
	private static final Path DIR = Path.of(System.getProperty("teseract.examples"));

	private static JsonElement json(Path file) throws IOException {
		return JsonParser.parseString(Files.readString(file));
	}

	private static Map<String, JsonObject> all(String folder) throws IOException {
		Map<String, JsonObject> found = new TreeMap<>();
		try (Stream<Path> files = Files.list(DIR.resolve(folder))) {
			for (Path file : files.toList()) found.put(file.getFileName().toString().replace(".json", ""), json(file).getAsJsonObject());
		}
		assertFalse(found.isEmpty());
		return found;
	}

	private static UUID id(int number) {
		return UUID.fromString("00000000-0000-4000-8000-0000000000" + number);
	}

	/** Numbers are compared as numbers, and a missing part is the same as null. */
	private static JsonElement plain(JsonElement json) {
		if (json instanceof JsonObject object) {
			JsonObject out = new JsonObject();
			object.asMap().forEach((name, value) -> {
				if (!value.isJsonNull()) out.add(name, plain(value));
			});
			return out;
		}
		if (json instanceof JsonArray array) {
			JsonArray out = new JsonArray();
			array.forEach(one -> out.add(plain(one)));
			return out;
		}
		return json instanceof JsonPrimitive one && one.isNumber() ? new JsonPrimitive(one.getAsBigDecimal().stripTrailingZeros().toPlainString()) : json;
	}

	/** Null is what takes a setting back, so it must arrive. */
	@Test
	void aNullInTheArgumentsOfAToolIsSent() {
		JsonObject args = new JsonObject();
		args.add("value", com.google.gson.JsonNull.INSTANCE);
		JsonObject head = JsonParser.parseString(Json.write(new ToCore.ToolCall(1, "settings_set", args)).toString()).getAsJsonObject();
		assertTrue(head.getAsJsonObject("args").has("value") && head.getAsJsonObject("args").get("value").isJsonNull(), head.toString());
	}

	/** Reading a message into the mod's types and writing it again loses nothing. So every field is known, with its right type. */
	@Test
	void readsEveryMessageOfTheCore() throws IOException {
		TreeSet<String> kinds = new TreeSet<>();
		for (var example : all("to-game").entrySet()) {
			JsonObject head = example.getValue().getAsJsonObject("head");
			Json.Read read = Json.read(head);
			ToGame message = assertInstanceOf(Json.Known.class, read, example.getKey() + ": " + read).message();
			JsonObject again = Json.GSON.toJsonTree(message).getAsJsonObject();
			if (message instanceof ToGame.StreamData data) {
				again.remove("item");
				Json.GSON.toJsonTree(data.item()).getAsJsonObject().asMap().forEach(again::add);
				again.addProperty("item", Json.kind(data.item().getClass()));
			}
			again.addProperty("type", Json.kind(message.getClass()));
			assertEquals(plain(head), plain(withoutUnsaid(head, again)), example.getKey());
			kinds.add(head.get("type").getAsString());
		}
		TreeSet<String> known = new TreeSet<>();
		Stream.of(ToGame.class, ToGame.Request.class).flatMap(all -> Stream.of(all.getPermittedSubclasses())).filter(one -> !one.isInterface()).forEach(one -> known.add(Json.kind(one)));
		assertEquals(known, kinds, "every kind has an example");
	}

	/** The core leaves out some things that are false, and here they are false then. */
	private static JsonElement withoutUnsaid(JsonElement head, JsonElement again) {
		if (head instanceof JsonObject from && again instanceof JsonObject to) {
			to.entrySet().removeIf(one -> !from.has(one.getKey()) && one.getValue().equals(new JsonPrimitive(false)));
			to.entrySet().forEach(one -> withoutUnsaid(from.get(one.getKey()), one.getValue()));
		} else if (head instanceof JsonArray from && again instanceof JsonArray to) {
			for (int i = 0; i < Math.min(from.size(), to.size()); i++) withoutUnsaid(from.get(i), to.get(i));
		}
		return again;
	}

	@Test
	void readsTheFactsOfAReplay() throws IOException {
		ToGame.Reply reply = (ToGame.Reply) ((Json.Known) Json.read(all("to-game").get("reply-replay-info").getAsJsonObject("head"))).message();
		Facts.ReplayInfo info = Json.GSON.fromJson(reply.result(), Facts.ReplayInfo.class);
		assertEquals(plain(reply.result()), plain(Json.GSON.toJsonTree(info)));
		assertEquals(List.of(0L, 600L), info.startTicks());
		assertEquals("점프", info.info().markers().getFirst().label());
	}

	@Test
	void readsTheFirstWords() throws IOException {
		Map<String, JsonObject> examples = all("handshake");
		for (String name : List.of("welcome", "welcome-core-outdated", "refused-start-yours", "refused-retry-later", "refused-update-mod")) {
			JsonObject head = examples.get(name).getAsJsonObject("head");
			Handshake.Answer answer = Json.readAnswer(head);
			JsonObject again = Json.GSON.toJsonTree(answer).getAsJsonObject();
			again.add("type", head.get("type"));
			assertEquals(plain(head), plain(again), name);
		}
		for (Facts.Role role : Facts.Role.values()) {
			Handshake.Hello hello = new Handshake.Hello("26.4.1", "fabric-26.4", "0.1.0", "0.1.0", role, id(role == Facts.Role.MAIN ? 71 : 72));
			assertEquals(plain(examples.get("hello-" + Json.GSON.toJsonTree(role).getAsString()).get("head")), plain(Json.write(hello)));
		}
	}

	private record Example(String name, ToCore message, String body) {
		Example(String name, ToCore message) {
			this(name, message, "");
		}
	}

	private static Example step(String name, int seq, RecordingEvent event, String body) {
		return new Example("recording-" + name, new ToCore.Recording(id(1), seq, event), body);
	}

	private static List<Example> written() throws IOException {
		Actor ai = new Actor("ai:claude-code");
		Instant at = Instant.parse("2026-12-24T01:02:03.004Z");
		String pack = "ab".repeat(32);
		JsonObject args = JsonParser.parseString("{\"interpolation\":\"linear\",\"t\":1.5,\"track_id\":\"" + id(50) + "\",\"value\":70.0}").getAsJsonObject();
		JsonObject result = JsonParser.parseString("{\"recording_id\":\"" + id(1) + "\",\"tick\":40}").getAsJsonObject();
		JsonArray draft = JsonParser.parseString("[{\"track_id\":\"" + id(50) + "\",\"keyframe_id\":\"" + id(60) + "\",\"t\":1.5,\"value\":55.5}]").getAsJsonArray();
		return List.of(
				new Example("camera-unwatch", new ToCore.CameraUnwatch(3)),
				new Example("camera-watch-job", new ToCore.CameraWatch(4, 1, Facts.CameraSource.job(id(20)), 0, 59.94, 300, null, null)),
				new Example("camera-watch-draft", new ToCore.CameraWatch(5, 2, Facts.CameraSource.scene(id(10)), 0, 60, 1, null, draft)),
				new Example("camera-watch-only", new ToCore.CameraWatch(5, 1, Facts.CameraSource.scene(id(10)), 0, 60, 1, List.of(id(50)), null)),
				new Example("camera-watch-scene", new ToCore.CameraWatch(3, 2, Facts.CameraSource.scene(id(10)), 1.5, 60, 600, null, null)),
				new Example("cancel", new ToCore.Cancel(7)),
				new Example("export-frame", new ToCore.ExportFrame(id(20), 1234567890123456L, 1, 299, true, null, null), "0000000000000000"),
				new Example("export-frame-with-gaps", new ToCore.ExportFrame(id(20), 1234567890123456L, 0, 0, true, true, 12L), "0000000000000000"),
				new Example("export-state-done", new ToCore.ExportState(id(20), 1234567890123456L, Facts.ExportGameState.DONE, 300, null, null)),
				new Example("export-state-without", new ToCore.ExportState(id(20), 1234567890123456L, Facts.ExportGameState.RUNNING, 0, null, List.of("fog", "sky_color", "block:minecraft:grss"))),
				new Example("export-state-failed", new ToCore.ExportState(id(20), 1234567890123456L, Facts.ExportGameState.FAILED, 12, GameFault.exportFailed("the graphics card stopped answering"), null)),
				new Example("game-state", new ToCore.GameState(Facts.Place.WORLD, null, null, 120, null)),
				new Example("game-state-editing", new ToCore.GameState(Facts.Place.REPLAY, id(1), id(10), 0, "ko_kr")),
				new Example("goodbye", new ToCore.Goodbye(Facts.GoodbyeReason.CLOSING)),
				new Example("import-read", new ToCore.ImportRead(3, id(1), 32 << 20)),
				new Example("launch-profile", new ToCore.LaunchProfile(new ToCore.Launch("/games/java/bin/java", List.of("-Xmx4G", "-XstartOnFirstThread"),
						List.of("/games/lib/a.jar", "/games/lib/b.jar"), "net.fabricmc.loader.impl.launch.knot.KnotClient", List.of("--version", "26.4.1"), "/games/one", 1_798_074_123_004L))),
				new Example("pack-offer", new ToCore.PackOffer(pack, 3)),
				new Example("pack-part", new ToCore.PackPart(pack, 0), "070707"),
				new Example("pack-read", new ToCore.PackRead(2, pack, 32 << 20)),
				new Example("preview-picture", new ToCore.PreviewPicture(12, 0, null, null), "89504e470d0a1a0a"),
				new Example("preview-picture-with-gaps", new ToCore.PreviewPicture(12, 1, true, 12L), "89504e470d0a1a0a"),
				step("cancelled", 10, new RecordingEvent.Cancelled(90, Actor.HUMAN), ""),
				new Example("recording-continue", new ToCore.RecordingContinue(id(1))),
				step("gave-up", 10, new RecordingEvent.Stopped(90, Actor.HUMAN, false), ""),
				step("marker", 7, new RecordingEvent.Marker(new Facts.Marker(id(40), 40, "점프", "#ff8800"), ai), ""),
				step("own-actions", 4, new RecordingEvent.OwnActions(0, 19), "09"),
				step("packets", 3, new RecordingEvent.Packets(0, 19), "00ff10"),
				step("paused", 8, new RecordingEvent.Paused(60, Actor.HUMAN), ""),
				step("resource-pack", 6, new RecordingEvent.ResourcePack(0, pack, 3), ""),
				step("restart-point", 9, new RecordingEvent.RestartPoint(600), "0607"),
				step("resumed", 9, new RecordingEvent.Resumed(60, Actor.HUMAN), ""),
				step("start-state", 1, new RecordingEvent.StartState(0, true), "010203"),
				step("start-state-end", 2, new RecordingEvent.StartState(0), "0405"),
				step("started", 0, new RecordingEvent.Started("첫 녹화", Facts.WorldKind.MULTIPLAYER, "localhost:25565", at, ai), ""),
				step("started-alone", 0, new RecordingEvent.Started(null, Facts.WorldKind.SINGLEPLAYER, null, at, Actor.HUMAN), ""),
				step("stopped", 10, new RecordingEvent.Stopped(90, Actor.HUMAN, true), ""),
				step("summary", 5, new RecordingEvent.Summary(40, 41), HexFormat.of().formatHex(summary())),
				new Example("replay-open", new ToCore.ReplayOpen(8, id(1))),
				new Example("replay-read", new ToCore.ReplayRead(1, id(1), 130, 32 << 20)),
				new Example("reply", new ToCore.Reply(11, result, null)),
				new Example("reply-error", new ToCore.Reply(11, null, GameFault.NOT_IN_WORLD)),
				new Example("keep-restart-point", new ToCore.KeepRestartPoint(20, id(1), 600)),
				new Example("reply-sight", new ToCore.Reply(14, Json.GSON.toJsonTree(new Facts.SightDone(List.of(
						new Facts.Sight(null, new Facts.InTheWay("minecraft:oak_leaves", "leaves", List.of(4, 64, 3), 7.125), null, List.of(16, 64, 9)),
						new Facts.Sight(new Facts.InTheWay("minecraft:stone", "solid", List.of(0, 63, -4), 0), null, null, null)))), null)),
				new Example("reply-without", new ToCore.Reply(12, Json.GSON.toJsonTree(Map.of("without", List.of("fog", "sky_color", "block:minecraft:grss"))), null)),
				new Example("restart-point", new ToCore.RestartPoint(19, 600, false), "01"),
				new Example("stream-close", new ToCore.StreamClose(1)),
				new Example("stream-credit", new ToCore.StreamCredit(1, 1 << 20)),
				new Example("thumbnails-get", new ToCore.ThumbnailsGet(10, id(1))),
				new Example("tool-call", new ToCore.ToolCall(7, "keyframe_set", args)),
				new Example("worker-state", new ToCore.WorkerState(Facts.WorkerState.READY, null)),
				new Example("worker-state-graphics", new ToCore.WorkerState(Facts.WorkerState.READY, "vulkan")));
	}

	@Test
	void writesEveryMessageToTheCore() throws IOException {
		Map<String, JsonObject> examples = all("to-core");
		for (Example mine : written()) {
			JsonObject example = examples.remove(mine.name);
			assertTrue(example != null, "no example " + mine.name);
			// The core adds this one itself.
			if (mine.name.equals("launch-profile")) example.getAsJsonObject("head").getAsJsonObject("profile").remove("login_args_removed");
			assertEquals(plain(example.get("head")), plain(Json.write(mine.message)), mine.name);
			assertEquals(example.has("body") ? example.get("body").getAsString() : "", mine.body, mine.name);
		}
		assertTrue(examples.isEmpty(), "not written here: " + examples.keySet());
	}

	@Test
	void whatALaterVersionAddsDoesNoHarm() throws IOException {
		Map<String, JsonObject> examples = all("later");
		assertEquals(new ToGame.Cancel(4), ((Json.Known) Json.read(examples.get("unknown-field").getAsJsonObject("head"))).message());
		assertEquals(new Json.Unknown("hologram", null), Json.read(examples.get("unknown-message").getAsJsonObject("head")));
		assertEquals(new Json.Unknown("hologram", 9L), Json.read(examples.get("unknown-request").getAsJsonObject("head")));
	}

	@Test
	void aMessageWithoutANeededPartIsBad() {
		JsonObject head = JsonParser.parseString("{\"type\":\"open_recording\",\"id\":3,\"by\":\"human\"}").getAsJsonObject();
		assertEquals(3L, assertInstanceOf(Json.Bad.class, Json.read(head)).id());
		JsonObject word = JsonParser.parseString("{\"type\":\"library_changed\",\"what\":\"weather\"}").getAsJsonObject();
		assertInstanceOf(Json.Bad.class, Json.read(word));
	}

	private static Wire wire(byte[] bytes, int atOnce) {
		ByteBuffer from = ByteBuffer.wrap(bytes);
		return new Wire(new Wire.Pipe() {
			@Override
			public int read(ByteBuffer into) {
				if (!from.hasRemaining()) return -1;
				int some = Math.min(atOnce, Math.min(from.remaining(), into.remaining()));
				into.put(from.slice(from.position(), some));
				from.position(from.position() + some);
				return some;
			}

			@Override
			public void write(ByteBuffer... all) {}

			@Override
			public void close() {}
		});
	}

	@Test
	void takesConversationsApartAndPutsThemTogether() throws IOException {
		for (String name : List.of("core-talks", "game-talks")) {
			byte[] bytes = Files.readAllBytes(DIR.resolve("wire").resolve(name + ".bin"));
			int at = 0;
			if (name.startsWith("game")) {
				assertEquals("TESERACT", new String(bytes, 0, 8, StandardCharsets.US_ASCII));
				at = 8;
			}
			byte[] rest = java.util.Arrays.copyOfRange(bytes, at, bytes.length);
			for (int atOnce : new int[] {1, 7, 1 << 16}) {
				Wire wire = wire(rest, atOnce);
				ByteBuffer again = ByteBuffer.allocate(rest.length);
				for (JsonElement expected : json(DIR.resolve("wire").resolve(name + ".json")).getAsJsonArray()) {
					Wire.Message message = wire.read();
					assertEquals(expected.getAsJsonObject().get("head"), message.head());
					assertEquals(expected.getAsJsonObject().get("body").getAsString(), HexFormat.of().formatHex(message.body()));
					again.put(Wire.front(message.head().toString().getBytes(StandardCharsets.UTF_8), message.body().length)).put(message.body());
				}
				assertArrayEquals(rest, again.array(), name);
			}
		}
	}

	@Test
	void readsCameras() throws IOException {
		JsonObject example = json(DIR.resolve("bodies/cameras.json")).getAsJsonObject();
		List<Facts.EyeSpan> eyes = new ArrayList<>();
		for (JsonElement one : example.getAsJsonArray("eyes")) {
			JsonObject span = one.getAsJsonObject();
			eyes.add(new Facts.EyeSpan(span.get("from").getAsInt(), span.get("to").getAsInt(), UUID.fromString(span.get("uuid").getAsString()), false));
		}
		Cameras cameras = new Cameras(Files.readAllBytes(DIR.resolve("bodies/cameras.bin")), null, eyes, null, null);
		UUID recorder = UUID.fromString("00000000-0000-4000-8000-000000000060"), zombie = UUID.fromString("00000000-0000-4000-8000-000000000061");
		UUID[] whose = {recorder, recorder, null, zombie};
		assertEquals(example.getAsJsonArray("cameras").size(), cameras.count());
		for (int i = 0; i < cameras.count(); i++) {
			JsonObject one = example.getAsJsonArray("cameras").get(i).getAsJsonObject();
			JsonArray pos = one.getAsJsonArray("pos");
			assertEquals(new Cameras.Camera(pos.get(0).getAsDouble(), pos.get(1).getAsDouble(), pos.get(2).getAsDouble(), one.get("yaw").getAsDouble(),
					one.get("pitch").getAsDouble(), one.get("roll").getAsDouble(), one.get("fov").getAsDouble(), one.get("world_tick").getAsDouble(),
					one.get("time_of_day").getAsDouble(), whose[i], false, null), cameras.get(i));
		}
	}

	/** The numbers of the look lie behind all cameras, and those are what they were. */
	@Test
	void readsHowTheWorldLooks() throws IOException {
		JsonObject example = all("to-game").get("camera-frames-look");
		ToGame.CameraFrames frames = (ToGame.CameraFrames) ((Json.Known) Json.read(example.getAsJsonObject("head"))).message();
		byte[] body = HexFormat.of().parseHex(example.get("body").getAsString());
		Cameras cameras = new Cameras(body, frames.warnings(), frames.eyes(), frames.look(), frames.falls());
		Cameras old = new Cameras(Files.readAllBytes(DIR.resolve("bodies/cameras.bin")), null, null, null, null);
		assertEquals(4, cameras.count());
		assertEquals(4, old.count());
		for (int i = 0; i < 4; i++) {
			Cameras.Camera one = cameras.get(i), before = old.get(i);
			assertEquals(new Cameras.Look(new Cameras.Fog(i, 60.5), new Cameras.Color(200, 210.5, i), new Cameras.Color(0, 177, 64), new Cameras.Weather(1, i / 4.0, Facts.Falls.SNOW), i / 8.0), one.look());
			assertEquals(i == 0, one.aside());
			assertEquals(before, new Cameras.Camera(one.x(), one.y(), one.z(), one.yaw(), one.pitch(), one.roll(), one.fov(), one.worldTick(), one.timeOfDay(), null, false, null));
		}
		assertThrows(IllegalArgumentException.class, () -> new Cameras(body, null, null, List.of(Facts.LookKind.FOG), null));
		ToGame.PreviewRequest asked = (ToGame.PreviewRequest) ((Json.Known) Json.read(all("to-game").get("preview-request-look").getAsJsonObject("head"))).message();
		assertEquals(false, java.util.Objects.requireNonNull(asked.visible()).get("players"));
		assertTrue(asked.showChat() && asked.showHotbar());
	}

	private static byte[] summary() throws IOException {
		SummaryWriter out = new SummaryWriter();
		for (JsonElement one : json(DIR.resolve("bodies/summary.json")).getAsJsonArray()) {
			JsonObject row = one.getAsJsonObject();
			long tick = row.get("tick").getAsLong();
			if (row.has("block")) {
				JsonArray pos = row.getAsJsonArray("pos");
				out.block(tick, pos.get(0).getAsInt(), pos.get(1).getAsInt(), pos.get(2).getAsInt(), row.get("block").getAsString());
				continue;
			}
			JsonObject who = row.getAsJsonObject("recorder"), world = row.getAsJsonObject("world");
			double[] eye = numbers(who, "eye_pos", "yaw", "pitch");
			out.tick(tick, UUID.fromString(who.get("uuid").getAsString()), eye[0], eye[1], eye[2], eye[3], eye[4], world.get("dimension").getAsString(),
					world.get("time_of_day").getAsInt(), SummaryWriter.Weather.valueOf(world.get("weather").getAsString().toUpperCase(java.util.Locale.ROOT)));
			for (JsonElement each : row.getAsJsonArray("entities")) {
				JsonObject entity = each.getAsJsonObject();
				double[] n = numbers(entity, "pos", "yaw", "pitch", "head_yaw", "height", "eye_height");
				out.entity(UUID.fromString(entity.get("uuid").getAsString()), SummaryWriter.Kind.valueOf(entity.get("kind").getAsString().toUpperCase(java.util.Locale.ROOT)),
						entity.get("type").getAsString(), entity.get("name").getAsString(), n[0], n[1], n[2], n[3], n[4], n[5], n[6], n[7]);
			}
		}
		return out.take();
	}

	private static double[] numbers(JsonObject from, String... names) {
		List<Double> all = new ArrayList<>();
		for (String name : names) {
			if (from.get(name) instanceof JsonArray many) many.forEach(one -> all.add(one.getAsDouble()));
			else all.add(from.get(name).getAsDouble());
		}
		return all.stream().mapToDouble(Double::doubleValue).toArray();
	}

	@Test
	void writesASummary() throws IOException {
		assertArrayEquals(Files.readAllBytes(DIR.resolve("bodies/summary.bin")), summary());
	}

	@Test
	void aLongSummaryGrows() {
		SummaryWriter out = new SummaryWriter();
		out.tick(1, id(60), 0, 0, 0, 0, 0, "minecraft:overworld", 0, SummaryWriter.Weather.CLEAR);
		for (int i = 0; i < 1000; i++) out.entity(id(61), SummaryWriter.Kind.MOB, "minecraft:zombie", "가".repeat(30), 1, 2, 3, 4, 5, 6, 7, 8);
		out.entity(id(61), SummaryWriter.Kind.MOB, "x", "가".repeat(30_000), 1, 2, 3, 4, 5, 6, 7, 8);
		byte[] bytes = out.take();
		assertEquals(95 + 1000 * (17 + 18 + 92 + 64) + 17 + 3 + 2 + 65535 + 64, bytes.length);
		assertTrue(out.isEmpty());
	}

	@Test
	void writesPicturesIntoTheSharedFile(@TempDir Path temp) throws Exception {
		JsonObject example = json(DIR.resolve("ring/ring.json")).getAsJsonObject();
		byte[] expected = Files.readAllBytes(DIR.resolve("ring/ring.frames"));
		byte[] empty = new byte[expected.length];
		System.arraycopy(expected, 0, empty, 0, 16);
		Path copy = temp.resolve("ring.frames");
		Files.write(copy, empty);
		JsonObject info = example.getAsJsonObject("info");
		info.addProperty("path", copy.toString());
		PictureRing ring = new PictureRing(Json.GSON.fromJson(info, Facts.RingInfo.class), () -> {});
		for (JsonElement one : example.getAsJsonArray("frames")) {
			JsonObject frame = one.getAsJsonObject();
			int slot = ring.take(0);
			assertEquals(frame.get("slot").getAsInt(), slot);
			assertTrue(ring.write(slot, frame.get("frame").getAsLong(), ByteBuffer.wrap(HexFormat.of().parseHex(frame.get("pixels").getAsString()))));
		}
		assertEquals(-1, ring.take(5), "a slot that is not free");
		assertFalse(ring.awaitAllFree(5));
		ring.freed(1);
		assertEquals(1, ring.take(5));
		ring.freed(0);
		ring.freed(1);
		assertTrue(ring.awaitAllFree(5));
		ring.close();
		assertEquals(-1, ring.take(5));
		assertFalse(ring.write(0, 1, ByteBuffer.allocate(32)));
		assertArrayEquals(expected, Files.readAllBytes(copy));
		// Fails on Windows if the file is still mapped.
		Files.delete(copy);
	}

	@Test
	void refusesAPictureFileThatDoesNotFit(@TempDir Path temp) throws IOException {
		Path copy = temp.resolve("ring.frames");
		byte[] whole = Files.readAllBytes(DIR.resolve("ring/ring.frames"));
		Files.write(copy, java.util.Arrays.copyOf(whole, whole.length - 1));
		JsonObject info = json(DIR.resolve("ring/ring.json")).getAsJsonObject().getAsJsonObject("info");
		info.addProperty("path", copy.toString());
		org.junit.jupiter.api.Assertions.assertThrows(IOException.class, () -> new PictureRing(Json.GSON.fromJson(info, Facts.RingInfo.class), () -> {}));
		assertEquals(whole.length - 1, Files.size(copy), "it must not grow");
		Files.write(copy, whole);
		info.addProperty("generation", 5);
		org.junit.jupiter.api.Assertions.assertThrows(IOException.class, () -> new PictureRing(Json.GSON.fromJson(info, Facts.RingInfo.class), () -> {}));
		Files.delete(copy);
	}

	@Test
	void givesEveryFrameItsSound() throws IOException {
		for (JsonElement one : json(DIR.resolve("sound.json")).getAsJsonArray()) {
			JsonObject example = one.getAsJsonObject();
			int rate = example.get("rate").getAsInt();
			double fps = example.get("fps").getAsDouble();
			JsonArray first = example.getAsJsonArray("first_frames");
			long sum = 0;
			for (int frame = 0; frame < example.get("frames").getAsInt(); frame++) {
				int count = SoundFrames.count(frame, rate, fps);
				if (frame < first.size()) assertEquals(first.get(frame).getAsInt(), count);
				sum += count;
			}
			assertEquals(example.get("samples").getAsLong(), sum);
		}
	}

	@Test
	void nullIsNotWritten() {
		assertEquals(JsonNull.INSTANCE, JsonNull.INSTANCE);
		assertEquals("{\"action\":\"start\",\"by\":\"human\"}", Json.GSON.toJson(new ToGame.RecordingNotice(Facts.RecordAction.START, Actor.HUMAN)));
	}
}
