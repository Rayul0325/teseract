package teseract.link;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import teseract.test.StandInCore;

/** The client against the stand-in core, a real program over a real connection. */
@Timeout(60)
class CoreClientTest {
	private static final UUID SCENE = UUID.fromString("00000000-0000-4000-8000-000000000010");

	@TempDir
	private Path data;
	private String name = "";
	private final List<AutoCloseable> open = new ArrayList<>();
	private final BlockingQueue<String> news = new LinkedBlockingQueue<>();
	private @Nullable Thread gameThread;
	private final ExecutorService game = Executors.newSingleThreadExecutor(work -> gameThread = Thread.ofPlatform().daemon().name("game").unstarted(work));

	@BeforeEach
	void begin(TestInfo info) {
		name = info.getTestMethod().orElseThrow().getName();
	}

	@AfterEach
	void end() throws Exception {
		for (AutoCloseable one : open.reversed()) one.close();
		game.shutdownNow();
	}

	private StandInCore core(String script) {
		StandInCore core = new StandInCore(data, name, script);
		open.add(core);
		return core;
	}

	private CoreClient client(CoreClient.@Nullable Starter starter, Facts.Role role, String version) {
		CoreClient client = new CoreClient(data, new Handshake.Hello("26.4.1", "fabric-26.4", "0.1.0", version, role, UUID.randomUUID()), starter, game);
		client.addListener(new CoreClient.Listener() {
			@Override
			public void connected(Handshake.Welcome welcome, @Nullable CoreError outdated) {
				news.add("connected" + (outdated == null ? "" : " " + outdated.error()));
			}

			@Override
			public void disconnected() {
				news.add("disconnected");
			}

			@Override
			public void refused(CoreError error, boolean forGood) {
				assertFalse(error.message().isBlank() || error.hint().isBlank());
				news.add("refused " + error.error() + (forGood ? " for good" : ""));
			}

			@Override
			public void trouble(String reason) {
				news.add("trouble " + reason);
			}

			@Override
			public void gone() {
				news.add("gone");
			}
		});
		open.add(client::close);
		return client;
	}

	/** Starts the stand-in like the mod starts the core. */
	private static CoreClient.Starter starting(StandInCore core, AtomicInteger starts) {
		return () -> {
			starts.incrementAndGet();
			core.start();
			return OptionalInt::empty;
		};
	}

	private CoreClient started(StandInCore core) throws InterruptedException {
		CoreClient client = client(starting(core, new AtomicInteger()), Facts.Role.MAIN, "0.1.0");
		client.start();
		expect("connected");
		return client;
	}

	private void expect(String what) throws InterruptedException {
		assertEquals(what, news.poll(20, TimeUnit.SECONDS));
	}

	private static void until(BooleanSupplier fine, String what) {
		long end = System.nanoTime() + 20_000_000_000L;
		while (!fine.getAsBoolean()) {
			if (System.nanoTime() > end) throw new AssertionError(what);
			StandInCore.sleep(5);
		}
	}

	@Test
	void startsTheCoreAndSaysHello() throws Exception {
		StandInCore core = core("");
		AtomicInteger starts = new AtomicInteger();
		CoreClient client = client(starting(core, starts), Facts.Role.MAIN, "0.1.0");
		assertEquals(CoreClient.State.LOOKING, client.state());
		client.start();
		expect("connected");
		assertTrue(client.isConnected());
		StandInCore.Heard hello = core.await("hello", one -> one.what().equals("connected"));
		assertEquals("main", hello.role());
		assertEquals(client.clientId().toString(), hello.clientId());
		assertEquals(1, starts.get());
		client.close();
		core.await("goodbye", one -> one.is("goodbye"));
		assertEquals(CoreClient.State.CLOSED, client.state());
	}

	@Test
	void usesToolsAndHearsErrors() throws Exception {
		StandInCore core = core("""
				{"rules": [
					{"on": "tool_call", "where": {"tool": "settings_get"}, "do": [{"reply": {"auto_record": true}}]},
					{"on": "tool_call", "where": {"tool": "scene_get"}, "do": [{"reply_error": {"error": "taken_over", "message": "되찾았어요", "hint": "기다려 주세요"}}]},
					{"on": "tool_call", "where": {"tool": "status"}, "do": [{"wait_ms": 300}, "cut"]}
				]}""");
		CoreClient client = client(starting(core, new AtomicInteger()), Facts.Role.MAIN, "0.1.0");
		// Nobody is there yet.
		assertEquals(CoreFailure.NO_LINK, failure(client.tool("settings_get", new JsonObject())).code());
		client.start();
		expect("connected");
		CompletableFuture<Thread> where = client.tool("settings_get", new JsonObject()).thenApply(result -> {
			assertTrue(result.getAsJsonObject().get("auto_record").getAsBoolean());
			return Thread.currentThread();
		});
		assertEquals(gameThread, where.get(10, TimeUnit.SECONDS));
		CoreFailure taken = failure(client.tool("scene_get", Map.of("scene_id", SCENE.toString())));
		assertEquals("taken_over", taken.code());
		assertEquals("되찾았어요", taken.error().message());
		assertEquals("not_found", failure(client.tool("no_such_tool", new JsonObject())).code());
		assertEquals("not_found", failure(client.openReplay(SCENE)).code());
		assertEquals(0, client.thumbnails(SCENE).get(10, TimeUnit.SECONDS));
		assertEquals(CoreFailure.NO_LINK, failure(client.tool("status", new JsonObject())).code(), "the link broke before the answer");
	}

	private static CoreFailure failure(CompletableFuture<?> future) throws Exception {
		Throwable why = assertThrows(ExecutionException.class, () -> future.get(20, TimeUnit.SECONDS)).getCause();
		return assertInstanceOf(CoreFailure.class, why);
	}

	@Test
	void tellsTheCoreThatAnAnswerIsNotNeeded() throws Exception {
		StandInCore core = core("{\"rules\": [{\"on\": \"tool_call\", \"do\": [{\"wait_ms\": 500}, {\"reply\": {}}]}]}");
		CoreClient client = started(core);
		client.tool("settings_get", new JsonObject()).cancel(true);
		assertEquals(1, core.await("cancel", one -> one.is("cancel")).head().get("request").getAsInt());
	}

	@Test
	void hearsNewsInOrderOnTheGamesThread() throws Exception {
		StandInCore core = core("");
		CoreClient client = client(starting(core, new AtomicInteger()), Facts.Role.MAIN, "0.1.0");
		BlockingQueue<Object> heard = new LinkedBlockingQueue<>();
		client.on(ToGame.LibraryChanged.class, change -> heard.add(change.what()));
		client.on(ToGame.RecordingNotice.class, notice -> {
			assertEquals(gameThread, Thread.currentThread());
			heard.add(notice.by().aiName());
			throw new IllegalStateException("a mistake in one part of the mod does not stop the others");
		});
		client.onWithBody(ToGame.Thumbnail.class, (thumbnail, png) -> heard.add(HexFormat.of().formatHex(png)));
		client.start();
		expect("connected");
		core.send("{\"type\": \"recording_notice\", \"action\": \"start\", \"by\": \"ai:claude-code\"}");
		core.send("{\"type\": \"hologram\"}");
		core.act("{\"send\": {\"head\": {\"type\": \"thumbnail\", \"scene_id\": \"" + SCENE + "\"}, \"body\": \"8950\"}}");
		core.send("{\"type\": \"library_changed\", \"what\": \"scenes\"}");
		assertEquals("claude-code", heard.poll(10, TimeUnit.SECONDS));
		assertEquals("8950", heard.poll(10, TimeUnit.SECONDS));
		assertEquals(Facts.Library.SCENES, heard.poll(10, TimeUnit.SECONDS));
	}

	@Test
	@DisabledOnOs(OS.WINDOWS)
	void answersRequests() throws Exception {
		try (ByHand core = new ByHand(data)) {
			CoreClient client = client(() -> OptionalInt::empty, Facts.Role.MAIN, "0.1.0");
			BlockingQueue<Incoming<ToGame.OpenRecording>> later = new LinkedBlockingQueue<>();
			client.onRequest(ToGame.RecordingControl.class, request -> {
				switch (request.message().action()) {
					case START -> request.reply(Map.of("recording_id", SCENE.toString(), "tick", 0));
					case STOP -> request.fail(GameFault.NOT_RECORDING);
					default -> throw new IllegalStateException("oops");
				}
			});
			client.onRequest(ToGame.OpenRecording.class, later::add);
			client.start();
			core.welcome();
			expect("connected");
			core.say("{'type': 'recording_control', 'id': 1, 'action': 'start', 'by': 'ai:x'}");
			assertEquals(SCENE.toString(), core.answer(1).getAsJsonObject("result").get("recording_id").getAsString());
			core.say("{'type': 'recording_control', 'id': 2, 'action': 'stop', 'by': 'ai:x'}");
			assertEquals("not_recording", core.error(2));
			core.say("{'type': 'recording_control', 'id': 3, 'action': 'pause', 'by': 'ai:x'}");
			assertEquals("internal", core.error(3));
			core.say("{'type': 'recording_control', 'id': 4, 'action': 'dance', 'by': 'ai:x'}");
			assertEquals("internal", core.error(4));
			core.say("{'type': 'hologram', 'id': 5}");
			assertEquals("unsupported", core.error(5));
			core.say("{'type': 'close_recording', 'id': 6, 'by': 'human'}");
			assertEquals("unsupported", core.error(6), "nobody answers it yet");
			// An AI may never open anything in the user's game, whoever let it through.
			core.say("{'type': 'open_recording', 'id': 7, 'recording_id': '" + SCENE + "', 'by': 'ai:x'}");
			assertEquals("unsupported", core.error(7));
			core.say("{'type': 'preview_request', 'id': 8, 'recording_id': '" + SCENE + "', 'count': 0, 'width': 2, 'height': 2, 'show_hud': false, 'show_hand': false, 'show_nametags': false}");
			assertEquals("unsupported", core.error(8));
			core.say("{'type': 'open_recording', 'id': 9, 'recording_id': '" + SCENE + "', 'by': 'human'}");
			Incoming<ToGame.OpenRecording> open = later.poll(10, TimeUnit.SECONDS);
			assertEquals(9, open.message().id());
			CompletableFuture<Void> cancelled = new CompletableFuture<>();
			open.onCancel(() -> cancelled.complete(null));
			core.say("{'type': 'cancel', 'request': 9}");
			cancelled.get(10, TimeUnit.SECONDS);
			assertTrue(open.isCancelled());
			open.reply(null);
			open.reply(null);
			assertEquals(new JsonObject(), core.answer(9).getAsJsonObject("result"));
			client.close();
			assertEquals("goodbye", core.heard().get("type").getAsString(), "the second answer was not sent");
		}
	}

	/** The last thing a core says still counts, even if it no longer reads what the game writes. */
	@Test
	@DisabledOnOs(OS.WINDOWS)
	void hearsWhatACoreSaidBeforeItLeft() throws Exception {
		try (ByHand core = new ByHand(data)) {
			CoreClient client = client(() -> OptionalInt::empty, Facts.Role.MAIN, "0.1.0");
			CompletableFuture<Facts.Library> last = new CompletableFuture<>();
			client.on(ToGame.LibraryChanged.class, change -> last.complete(change.what()));
			client.start();
			core.welcome();
			expect("connected");
			core.say("{'type': 'library_changed', 'what': 'trash'}");
			core.say("{'type': 'goodbye', 'reason': 'replace_core'}");
			core.close();
			for (int i = 0; i < 20; i++) client.send(new ToCore.GameState(Facts.Place.MENU, null, null, i, null), new byte[1 << 20]);
			assertEquals(Facts.Library.TRASH, last.get(10, TimeUnit.SECONDS));
			expect("disconnected");
		}
	}

	/** A core that this test plays itself, for things the stand-in would never say. Mac and Linux. */
	private static final class ByHand implements AutoCloseable {
		private final java.nio.channels.ServerSocketChannel door = java.nio.channels.ServerSocketChannel.open(java.net.StandardProtocolFamily.UNIX);
		private final Path place = Files.createTempDirectory(Path.of("/tmp"), "tsr").resolve("s");
		private java.nio.channels.@Nullable SocketChannel channel;

		ByHand(Path data) throws IOException {
			door.bind(java.net.UnixDomainSocketAddress.of(place));
			Files.createDirectories(data.resolve("link"));
			Files.writeString(data.resolve("link/address"), place + "\n");
		}

		void welcome() throws IOException {
			channel = door.accept();
			bytes(8);
			assertEquals("hello", heard().get("type").getAsString());
			say("{'type': 'welcome', 'protocol': 1, 'core_version': '0.1.0', 'reconnect_wait_seconds': 60}");
		}

		void say(String head) throws IOException {
			byte[] json = head.replace('\'', '"').getBytes(java.nio.charset.StandardCharsets.UTF_8);
			java.nio.ByteBuffer out = Wire.front(json, 0);
			while (out.hasRemaining()) channel.write(out);
		}

		private java.nio.ByteBuffer bytes(int size) throws IOException {
			java.nio.ByteBuffer into = java.nio.ByteBuffer.allocate(size).order(java.nio.ByteOrder.LITTLE_ENDIAN);
			while (into.hasRemaining()) if (channel.read(into) < 0) throw new IOException("the game is gone");
			return into.flip();
		}

		JsonObject heard() throws IOException {
			java.nio.ByteBuffer sizes = bytes(8);
			int head = sizes.getInt(), body = sizes.getInt();
			JsonObject json = Json.parse(new String(bytes(head).array(), java.nio.charset.StandardCharsets.UTF_8));
			bytes(body);
			return json;
		}

		JsonObject answer(int id) throws IOException {
			JsonObject answer = heard();
			assertEquals("reply", answer.get("type").getAsString());
			assertEquals(id, answer.get("id").getAsInt());
			return answer;
		}

		String error(int id) throws IOException {
			return answer(id).getAsJsonObject("error").get("error").getAsString();
		}

		@Override
		public void close() throws IOException {
			if (channel != null) channel.close();
			door.close();
			Files.deleteIfExists(place);
			Files.deleteIfExists(place.getParent());
		}
	}

	/** The way later tests ask the game something and read the answer. */
	@Test
	void theStandInWritesDownAnswers() throws Exception {
		StandInCore core = core("");
		CoreClient client = client(starting(core, new AtomicInteger()), Facts.Role.MAIN, "0.1.0");
		client.onRequest(ToGame.RecordingControl.class, request -> request.fail(GameFault.NOT_IN_WORLD));
		client.start();
		expect("connected");
		JsonObject answer = core.ask("{\"type\": \"recording_control\", \"action\": \"start\", \"by\": \"ai:x\"}");
		assertEquals("not_in_world", answer.getAsJsonObject("error").get("error").getAsString());
	}

	@Test
	void aHiddenGameSaysAndHearsOnlyWhatItMay() throws Exception {
		StandInCore core = core("").start();
		CoreClient client = client(null, Facts.Role.WORKER, "0.1.0");
		CompletableFuture<Void> stop = new CompletableFuture<>();
		client.on(ToGame.WorkerStop.class, _ -> stop.complete(null));
		client.start();
		expect("connected");
		assertThrows(IllegalArgumentException.class, () -> client.send(new ToCore.LaunchProfile(new ToCore.Launch("", List.of(), List.of(), "", List.of(), "", 0))));
		// It makes a recording only out of one of another mod, and the core takes no other.
		assertThrows(IllegalArgumentException.class, () -> client.send(new ToCore.RecordingContinue(SCENE)));
		assertTrue(client.send(new ToCore.WorkerState(Facts.WorkerState.READY, "vulkan")));
		assertEquals("vulkan", core.await("the state", one -> one.is("worker_state")).head().get("graphics").getAsString());
		core.send("{\"type\": \"worker_stop\"}");
		stop.get(10, TimeUnit.SECONDS);
		core.kill();
		expect("disconnected");
		// It never starts a core.
		expect("gone");
	}

	private static class Quiet implements RecordingOutbox.Listener {
		@Override
		public void full() {}

		@Override
		public void ended(Facts.RecordingState state) {}
	}

	private static RecordingEvent.Started begun() {
		return new RecordingEvent.Started(null, Facts.WorldKind.SINGLEPLAYER, null, Instant.now(), Actor.HUMAN);
	}

	/** The steps as the core has them in the end: number, event and size of the body. */
	private static List<String> kept(StandInCore core, UUID recording) throws IOException {
		java.nio.ByteBuffer file = java.nio.ByteBuffer.wrap(Files.readAllBytes(core.out.resolve("recording-" + recording + ".steps"))).order(java.nio.ByteOrder.LITTLE_ENDIAN);
		List<String> steps = new ArrayList<>();
		while (file.remaining() >= 8) {
			byte[] head = new byte[file.getInt()];
			int body = file.getInt();
			file.get(head).position(file.position() + body);
			JsonObject json = Json.parse(new String(head, java.nio.charset.StandardCharsets.UTF_8));
			steps.add(json.get("event").getAsString() + (json.has("from_tick") ? json.get("from_tick").getAsString() : "") + ":" + body);
		}
		return steps;
	}

	/** The core is killed twice in the middle, once while a large body is under way. The recording goes on all the while and nothing is missing. */
	@Test
	void aRecordingSurvivesTheDeathOfTheCore() throws Exception {
		StandInCore core = core("{\"ack_every\": 7}");
		AtomicInteger starts = new AtomicInteger();
		CoreClient client = client(starting(core, starts), Facts.Role.MAIN, "0.1.0");
		client.start();
		expect("connected");
		UUID id = UUID.randomUUID();
		RecordingOutbox out = client.record(id, new Quiet());
		List<String> expected = new ArrayList<>();
		assertTrue(out.add(begun(), 0));
		expected.add("started:0");
		byte[] state = new byte[5 << 20];
		assertTrue(out.add(new RecordingEvent.StartState(0), state, 0));
		expected.add("start_state:" + state.length);
		long slowest = 0;
		for (int tick = 0; tick < 400; tick++) {
			long before = System.nanoTime();
			assertTrue(out.add(new RecordingEvent.Packets(tick, tick), new byte[1000 + tick], tick));
			slowest = Math.max(slowest, System.nanoTime() - before);
			expected.add("packets" + tick + ":" + (1000 + tick));
			if (tick == 100 || tick == 250) core.kill();
			if (tick == 249) {
				before = System.nanoTime();
				out.add(new RecordingEvent.StartState(tick), state, tick);
				slowest = Math.max(slowest, System.nanoTime() - before);
				expected.add("start_state:" + state.length);
			}
			StandInCore.sleep(2);
		}
		out.add(new RecordingEvent.Stopped(400, Actor.HUMAN, true), 400);
		expected.add("stopped:0");
		assertTrue(out.isClosed());
		until(out::isDone, "everything is safe");
		assertEquals(0, out.bytes());
		assertEquals(expected, kept(core, id));
		assertEquals(3, starts.get());
		assertTrue(slowest < 50_000_000, "the game waited " + slowest / 1e6 + " ms");
		assertFalse(Files.exists(core.out.resolve("recording-" + id + ".recovered")));
	}

	@Test
	void recordsBeforeAnyCoreIsThere() throws Exception {
		StandInCore core = core("");
		CoreClient client = client(starting(core, new AtomicInteger()), Facts.Role.MAIN, "0.1.0");
		UUID id = UUID.randomUUID();
		RecordingOutbox out = client.record(id, new Quiet());
		out.add(begun(), 0);
		out.add(new RecordingEvent.Packets(0, 0), new byte[10], 0);
		client.start();
		expect("connected");
		until(() -> out.bytes() == 0, "the first steps are safe");
		out.add(new RecordingEvent.Cancelled(1, Actor.HUMAN), 1);
		until(out::isDone, "all is safe");
		assertEquals(List.of("started:0", "packets0:10", "cancelled:0"), kept(core, id));
	}

	@Test
	void aRecordingThatDoesNotFitIntoMemoryEnds() throws Exception {
		StandInCore core = core("");
		CoreClient client = client(starting(core, new AtomicInteger()), Facts.Role.MAIN, "0.1.0");
		BlockingQueue<String> told = new LinkedBlockingQueue<>();
		UUID id = UUID.randomUUID();
		RecordingOutbox out = client.record(id, 100_000, new RecordingOutbox.Listener() {
			@Override
			public void full() {
				told.add("full");
			}

			@Override
			public void ended(Facts.RecordingState state) {
				told.add("ended " + state);
			}
		});
		out.add(begun(), 0);
		int fit = 0;
		while (out.add(new RecordingEvent.Packets(fit, fit), new byte[1000], fit)) fit++;
		assertTrue(out.bytes() <= 101_000);
		assertEquals("full", told.poll(5, TimeUnit.SECONDS));
		assertTrue(out.isClosed());
		client.start();
		until(out::isDone, "what was there is safe");
		List<String> kept = kept(core, id);
		assertEquals(fit + 2, kept.size());
		assertEquals("stopped:0", kept.getLast());
	}

	@Test
	void hearsThatTheCoreEndedARecording() throws Exception {
		StandInCore core = core("");
		CoreClient client = started(core);
		CompletableFuture<Facts.RecordingState> ended = new CompletableFuture<>();
		UUID id = UUID.randomUUID();
		RecordingOutbox out = client.record(id, new Quiet() {
			@Override
			public void ended(Facts.RecordingState state) {
				ended.complete(state);
			}
		});
		out.add(begun(), 0);
		core.await("the start", one -> one.is("recording"));
		core.send("{\"type\": \"recording_ended\", \"recording_id\": \"" + id + "\", \"state\": \"recovered\"}");
		assertEquals(Facts.RecordingState.RECOVERED, ended.get(10, TimeUnit.SECONDS));
		assertTrue(out.isDone());
	}

	@Test
	void hearsThatTheDiskIsFull() throws Exception {
		StandInCore core = core("");
		CoreClient client = started(core);
		BlockingQueue<String> told = new LinkedBlockingQueue<>();
		UUID id = UUID.randomUUID();
		client.on(ToGame.RecordingProblem.class, about -> told.add(!about.recordingId().equals(id) ? "another" : about.problem() == null ? "solved" : about.problem().error()));
		core.send("{\"type\": \"recording_problem\", \"recording_id\": \"" + id + "\", \"problem\": {\"error\": \"disk_full\", \"message\": \"No room.\", \"hint\": \"Free some.\"}}");
		assertEquals("disk_full", told.poll(10, TimeUnit.SECONDS));
		core.send("{\"type\": \"recording_problem\", \"recording_id\": \"" + id + "\"}");
		assertEquals("solved", told.poll(10, TimeUnit.SECONDS));
	}

	@Test
	void quittingWaitsForTheLastStep() throws Exception {
		StandInCore core = core("{\"rules\": [{\"on\": \"recording\", \"where\": {\"event\": \"packets\"}, \"times\": 1, \"do\": [{\"wait_ms\": 700}]}]}");
		CoreClient client = started(core);
		UUID id = UUID.randomUUID();
		RecordingOutbox out = client.record(id, new Quiet());
		out.add(begun(), 0);
		out.add(new RecordingEvent.Packets(0, 0), new byte[3000], 0);
		out.add(new RecordingEvent.Stopped(1, Actor.HUMAN, true), 1);
		long before = System.nanoTime();
		client.close();
		long took = (System.nanoTime() - before) / 1_000_000;
		assertTrue(out.isDone());
		assertTrue(took >= 300 && took < 9_000, took + " ms");
		core.await("goodbye", one -> one.is("goodbye"));
		assertFalse(Files.exists(core.out.resolve("recording-" + id + ".recovered")));
	}

	@Test
	void quittingWithNothingToDoIsQuick() throws Exception {
		CoreClient client = started(core(""));
		long before = System.nanoTime();
		client.close();
		assertTrue(System.nanoTime() - before < 500_000_000L);
		CoreClient never = client(() -> {
			throw new CoreClient.CannotStart("cannot_run", "no", null);
		}, Facts.Role.MAIN, "0.1.0");
		before = System.nanoTime();
		never.close();
		assertTrue(System.nanoTime() - before < 500_000_000L);
	}

	@Test
	void sendsAPackPieceByPieceAndAgainAfterABreak() throws Exception {
		String sha = "ab".repeat(32);
		StandInCore core = core("""
				{"rules": [
					{"on": "pack_offer", "times": 1, "do": ["cut"]},
					{"on": "pack_offer", "times": 2, "do": [{"send": {"head": {"type": "pack_next", "sha256": "%1$s", "offset": 0, "done": false}}}]},
					{"on": "pack_part", "where": {"offset": 0}, "do": [{"send": {"head": {"type": "pack_next", "sha256": "%1$s", "offset": 1048576, "done": false}}}]},
					{"on": "pack_part", "where": {"offset": 1048576}, "do": [{"send": {"head": {"type": "pack_next", "sha256": "%1$s", "offset": 1048579, "done": true}}}]}
				]}""".formatted(sha));
		CoreClient client = started(core);
		Path pack = data.resolve("pack.zip");
		byte[] bytes = new byte[(1 << 20) + 3];
		bytes[1 << 20] = 7;
		Files.write(pack, bytes);
		client.offerPack(sha, bytes.length, pack);
		core.await("the last piece", one -> one.is("pack_part") && one.head().get("offset").getAsInt() == 1 << 20 && one.bodyBytes() == 3 && one.body().equals("070000"));
		assertTrue(core.heard("pack_offer").size() >= 2);
		long before = System.nanoTime();
		client.close();
		assertTrue(System.nanoTime() - before < 2_000_000_000L, "nothing is left to wait for");
	}

	@Test
	void readsAStreamAndPutsPiecesTogether() throws Exception {
		StandInCore core = core("""
				{"rules": [{"on": "replay_read", "do": [
					{"send": {"head": {"type": "stream_data", "stream": 99, "item": "packets", "from_tick": 0, "to_tick": 9, "more": false}, "body": "ff"}},
					{"send": {"head": {"type": "stream_data", "stream": 1, "item": "start_state", "tick": 100, "more": true}, "body": "0102"}},
					{"send": {"head": {"type": "stream_data", "stream": 1, "item": "start_state", "tick": 100, "more": false}, "body": "03"}},
					{"send": {"head": {"type": "stream_data", "stream": 1, "item": "packets", "from_tick": 100, "to_tick": 119, "more": false}, "body": "04"}},
					{"send": {"head": {"type": "stream_end", "stream": 1}}}
				]}, {"on": "pack_read", "do": [
					{"send": {"head": {"type": "stream_data", "stream": 2, "item": "pack", "offset": 0, "more": true}, "body": "0102"}},
					{"send": {"head": {"type": "stream_data", "stream": 2, "item": "pack", "offset": 0, "more": false}, "body": "03"}},
					{"send": {"head": {"type": "stream_end", "stream": 2, "error": {"error": "not_found", "message": "m", "hint": "h"}}}}
				]}]}""");
		CoreClient client = started(core);
		InStream stream = client.readReplay(SCENE, 130);
		InStream.Item first = stream.take(10_000);
		assertEquals(new Facts.StreamItem.StartState(100), first.what());
		assertArrayEquals(new byte[] {1, 2, 3}, first.bytes());
		assertEquals(new Facts.StreamItem.Packets(100, 119), stream.take(10_000).what());
		assertNull(stream.take(10_000));
		assertTrue(stream.isOver());
		InStream pack = client.readPack("ab".repeat(32));
		assertEquals(new Facts.StreamItem.Pack(0), pack.take(10_000).what());
		assertEquals(new Facts.StreamItem.Pack(2), pack.take(10_000).what());
		assertEquals("not_found", assertThrows(CoreFailure.class, () -> pack.take(10_000)).code());
		// Stopping early.
		InStream unwanted = client.readReplay(SCENE, 0);
		unwanted.close();
		assertNull(unwanted.take(10_000));
		InStream broken = client.readReplay(SCENE, 0);
		core.kill();
		assertEquals(CoreFailure.NO_LINK, assertThrows(CoreFailure.class, () -> broken.take(10_000)).code());
	}

	private static byte[] cameraBody(int count) {
		return new byte[count * Cameras.SIZE];
	}

	@Test
	void camerasFollowTheRangeAndComeBackAfterABreak() throws Exception {
		StandInCore core = core("");
		CoreClient client = started(core);
		BlockingQueue<String> seen = new LinkedBlockingQueue<>();
		CompletableFuture<CameraWatch> made = new CompletableFuture<>();
		game.execute(() -> {
			CameraWatch watch = client.watchCamera(Facts.CameraSource.scene(SCENE), new CameraWatch.Listener() {
				@Override
				public void cameras(int first, Cameras cameras) {
					seen.add(first + "+" + cameras.count() + (cameras.warnings().isEmpty() ? "" : " " + cameras.warnings().getFirst().kind()));
				}

				@Override
				public void ended(CoreError error) {
					seen.add(error.error());
				}
			});
			watch.range(0, 60, 2);
			watch.range(1.5, 60, 2);
			made.complete(watch);
		});
		long number = made.get(10, TimeUnit.SECONDS).number;
		core.await("the second range", one -> one.is("camera_watch") && one.head().get("range").getAsInt() == 2);
		frames(core, number, 1, 5, 0);
		frames(core, number, 2, 5, 0);
		frames(core, number, 2, 4, 1);
		frames(core, number, 2, 5, 1);
		assertEquals("0+1", seen.poll(10, TimeUnit.SECONDS));
		assertEquals("1+1", seen.poll(10, TimeUnit.SECONDS));
		core.kill();
		expect("disconnected");
		expect("connected");
		StandInCore.Heard again = core.await("the range again", one -> one.is("camera_watch") && one.head().get("range").getAsInt() == 1 && one.head().get("start").getAsDouble() == 1.5);
		assertEquals(number, again.head().get("watch").getAsLong());
		frames(core, number, 1, 1, 0);
		assertEquals("0+1", seen.poll(10, TimeUnit.SECONDS), "another core counts from the beginning");
		core.send("{\"type\": \"camera_end\", \"watch\": " + number + ", \"range\": 1, \"error\": {\"error\": \"not_found\", \"message\": \"m\", \"hint\": \"h\"}}");
		assertEquals("not_found", seen.poll(10, TimeUnit.SECONDS));
		assertTrue(seen.isEmpty());
	}

	private static void frames(StandInCore core, long watch, int range, int revision, int first) {
		core.act("{\"send\": {\"head\": {\"type\": \"camera_frames\", \"watch\": " + watch + ", \"range\": " + range + ", \"revision\": " + revision + ", \"first\": " + first
				+ ", \"count\": 1}, \"body\": \"" + HexFormat.of().formatHex(cameraBody(1)) + "\"}}");
	}

	@Test
	void slotsOfThePictureFileComeBack() throws Exception {
		StandInCore core = core("");
		CoreClient client = started(core);
		Path examples = Path.of(System.getProperty("teseract.examples")).resolve("ring"), copy = data.resolve("ring.frames");
		Files.copy(examples.resolve("ring.frames"), copy);
		JsonObject info = com.google.gson.JsonParser.parseString(Files.readString(examples.resolve("ring.json"))).getAsJsonObject().getAsJsonObject("info");
		info.addProperty("path", copy.toString());
		PictureRing ring = client.openRing(Json.GSON.fromJson(info, Facts.RingInfo.class));
		assertEquals(0, ring.take(0));
		assertEquals(1, ring.take(0));
		core.send("{\"type\": \"export_slot_free\", \"job_id\": \"" + SCENE + "\", \"generation\": 1234567890123456, \"slot\": 1}");
		// The game's own thread may wait here: slots are freed on the link's thread.
		assertEquals(1, game.submit(() -> ring.take(10_000)).get());
		CompletableFuture<Integer> waits = CompletableFuture.supplyAsync(() -> {
			try {
				return ring.take(20_000);
			} catch (InterruptedException e) {
				throw new AssertionError(e);
			}
		});
		core.kill();
		assertEquals(-1, waits.get(10, TimeUnit.SECONDS));
		assertTrue(ring.isLost());
		ring.close();
		Files.delete(copy);
	}

	@Test
	void anOldCoreMakesRoom() throws Exception {
		StandInCore old = core("{\"version\": \"0.1.0\"}").start();
		StandInCore fresh = new StandInCore(data, name + "-new", "{\"version\": \"0.2.0\"}");
		open.add(fresh);
		old.await("its start", one -> one.what().equals("started"));
		until(() -> Files.exists(data.resolve("link/address")), "it listens");
		AtomicInteger starts = new AtomicInteger();
		client(starting(fresh, starts), Facts.Role.MAIN, "0.2.0").start();
		expect("connected");
		assertEquals(1, starts.get());
		assertEquals(1, old.count(one -> one.what().equals("gave_way")));
		assertEquals(1, fresh.count(one -> one.what().equals("connected")));
	}

	@Test
	void aBusyOldCoreIsUsedAndNamed() throws Exception {
		CoreClient client = client(starting(core("{\"version\": \"0.1.0\", \"busy\": true}"), new AtomicInteger()), Facts.Role.MAIN, "0.2.0");
		client.start();
		expect("connected core_outdated");
	}

	@Test
	void comesBackLaterWhenAskedTo() throws Exception {
		CoreClient client = client(starting(core("{\"version\": \"0.0.1\", \"busy\": true, \"protocol_min\": 0, \"protocol_max\": 0}"), new AtomicInteger()), Facts.Role.MAIN, "0.2.0");
		client.start();
		expect("refused core_outdated");
		assertEquals(CoreClient.State.TROUBLE, client.state());
		assertNull(news.poll(1, TimeUnit.SECONDS), "it waits as long as the core said");
		client.retryNow();
		expect("refused core_outdated");
	}

	@Test
	void aModThatIsTooOldStopsTrying() throws Exception {
		StandInCore core = core("{\"version\": \"0.9.0\", \"protocol_min\": 3, \"protocol_max\": 4}");
		AtomicInteger starts = new AtomicInteger();
		CoreClient client = client(starting(core, starts), Facts.Role.MAIN, "0.1.0");
		client.start();
		expect("refused unsupported for good");
		until(() -> client.state() == CoreClient.State.REFUSED, "it gave up");
		core.kill();
		assertNull(news.poll(500, TimeUnit.MILLISECONDS));
		assertEquals(1, starts.get(), "it starts nothing any more");
	}

	@Test
	void saysWhyACoreDoesNotStart() throws Exception {
		CoreClient client = client(() -> {
			throw new CoreClient.CannotStart("cannot_run", "blocked", null);
		}, Facts.Role.MAIN, "0.1.0");
		client.start();
		expect("trouble cannot_run");
		client.retryNow();
		expect("trouble cannot_run");
		CoreClient dies = client(() -> () -> OptionalInt.of(1), Facts.Role.MAIN, "0.1.0");
		dies.start();
		String what;
		do what = news.poll(10, TimeUnit.SECONDS); while ("trouble cannot_run".equals(what));
		assertEquals("trouble " + CoreClient.ENDS_AT_ONCE, what);
	}

	/** The program that is started only starts the real core and ends with 0. That is no trouble, even if this thread sees the end first. */
	@Test
	void theStarterMayEndBeforeItsCoreIsFound() throws Exception {
		StandInCore core = core("");
		AtomicInteger starts = new AtomicInteger();
		CoreClient client = client(() -> {
			if (starts.incrementAndGet() == 1) Thread.ofVirtual().start(() -> {
				StandInCore.sleep(300);
				core.start();
			});
			return () -> OptionalInt.of(0);
		}, Facts.Role.MAIN, "0.1.0");
		client.start();
		expect("connected");
		assertEquals(1, starts.get());
	}

	/** An old core that is still closing holds its lock: the new one ends with code 3, and nobody answers. */
	@Test
	void triesAgainSoonWhileAnOldCoreIsClosing() throws Exception {
		StandInCore core = core("");
		AtomicInteger starts = new AtomicInteger();
		CoreClient client = client(() -> {
			if (starts.incrementAndGet() < 3) return () -> OptionalInt.of(3);
			core.start();
			return OptionalInt::empty;
		}, Facts.Role.MAIN, "0.1.0");
		long before = System.nanoTime();
		client.start();
		expect("connected");
		long took = (System.nanoTime() - before) / 1_000_000;
		assertTrue(took >= 1_500 && took < 5_000, took + " ms");
		assertEquals(3, starts.get());
	}

	@Test
	void saysSoIfTheOldCoreNeverEnds() throws Exception {
		AtomicInteger starts = new AtomicInteger();
		client(() -> {
			starts.incrementAndGet();
			return () -> OptionalInt.of(3);
		}, Facts.Role.MAIN, "0.1.0").start();
		expect("trouble " + CoreClient.DOES_NOT_ANSWER);
		assertTrue(starts.get() >= 5 && starts.get() <= 12, starts.get() + " starts");
	}

	/** A core that breaks at once every time is not started a thousand times. */
	@Test
	void doesNotRunInCircles() throws Exception {
		StandInCore core = core("{\"rules\": [{\"on\": \"connected\", \"do\": [\"cut\"]}]}");
		client(starting(core, new AtomicInteger()), Facts.Role.MAIN, "0.1.0").start();
		List<String> all = new ArrayList<>();
		String one;
		while ((one = news.poll(1500, TimeUnit.MILLISECONDS)) != null) all.add(one);
		assertTrue(all.contains("trouble " + CoreClient.KEEPS_BREAKING), all.toString());
		assertTrue(all.size() < 20, all.toString());
	}
}
