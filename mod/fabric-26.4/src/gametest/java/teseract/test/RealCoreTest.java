package teseract.test;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import teseract.core.Core;
import teseract.core.CoreProgram;
import teseract.core.Corner;
import teseract.link.InStream;
import teseract.record.RecordKeys;
import teseract.record.Recording;
import teseract.test.player.Recorded;
import teseract.test.player.TestPlayer;
import teseract.test.player.Truth;

/** The mod with the real core: starting, dying, recording, and reading the recording back through the tools an AI uses and as a game that plays it. */
public final class RealCoreTest implements FabricClientGameTest {
	private static final Logger LOG = LoggerFactory.getLogger("teseract-test");
	private static final String GRAPHICS = System.getProperty("teseract.graphics", "vulkan");

	@Override
	public void runTest(ClientGameTestContext context) {
		if (Only.leavesOut(RealCoreTest.class)) return;
		if (!RealCore.isThere()) {
			LOG.warn("RESULT {} real core: NOT CHECKED, there is none. In core/: cargo build -p teseract --release", GRAPHICS);
			return;
		}
		part("joins", () -> joinsAndComesBack(context));
		part("story", () -> tellsAStory(context));
		part("ends", () -> knowsHowGamesEnd(context));
		part("hidden", () -> startsAHiddenGame(context));
		// Some minutes, and only what ends hidden games changes it.
		if (Only.names(RealCoreTest.class, "gentle")) part("gentle", () -> endsHiddenGamesGently(context));
	}

	private static void part(String name, Runnable test) {
		if (!Only.leavesOut(RealCoreTest.class, name)) test.run();
	}

	private static void check(boolean fine, String what) {
		if (!fine) throw new AssertionError(what);
	}

	private static List<String> corner(ClientGameTestContext context) {
		return context.computeOnClient(_ -> Corner.texts());
	}

	private static void joinsAndComesBack(ClientGameTestContext context) {
		try (RealCore core = new RealCore(context, "")) {
			GameCore.until(context, "the core knows this game", () -> !core.ok("status").getAsJsonArray("games").isEmpty());
			JsonObject status = core.ok("status");
			check(status.toString().contains(context.computeOnClient(_ -> Core.client().clientId()).toString()), status.toString());
			GameCore.until(context, "how the game was started", () -> Files.exists(core.data.resolve("game-profiles.json")));
			String profiles = read(core.data.resolve("game-profiles.json"));
			check(!profiles.contains("TeseractTest") && !profiles.toLowerCase(java.util.Locale.ROOT).contains("accesstoken"), "login data in " + profiles);
			check(core.tool("recording_start").get("error").getAsString().equals("not_in_world"), "nothing to record in the menu");
			// The test before this one may have left a notice, which goes by itself.
			GameCore.until(context, "nothing is in the corner", () -> corner(context).isEmpty());
			long first = core.process().pid();
			core.killAndReturn();
			check(core.process().pid() != first && corner(context).isEmpty(), "another core, and not a word about it: " + corner(context));
			// It cannot be started, and later it can.
			String program = System.setProperty(CoreProgram.COMMAND, "/there/is/nothing/here");
			core.kill();
			Core.client().retryNow();
			GameCore.until(context, "the game shows why", () -> corner(context).size() == 2);
			System.setProperty(CoreProgram.COMMAND, program);
			context.runOnClient(_ -> Core.client().retryNow());
			GameCore.until(context, "it is back", () -> context.computeOnClient(_ -> Core.client().isConnected()));
			// The note goes a moment later, when the game's thread hears of it.
			GameCore.until(context, "the problem is solved", () -> corner(context).isEmpty());
			LOG.info("RESULT {} real core: joins, comes back after being killed, and the game says why it cannot start", GRAPHICS);
		}
	}

	/** Recorded by an AI on the command line, with a killed core, a pause and another dimension in between. */
	private static void tellsAStory(ClientGameTestContext context) {
		TreeMap<Long, Truth> truths = new TreeMap<>();
		try (RealCore core = new RealCore(context, "")) {
			String id;
			try (TestSingleplayerContext world = context.worldBuilder().setUseConsistentSettings(false).adjustSettings(settings -> settings.setSeed("20261224")).create()) {
				world.getConnection().waitForChunksRender();
				RecordTest.crowd(world.getServer(), 60);
				context.waitTicks(20);
				context.runOnClient(_ -> RecordWatch.truths = truths);
				JsonObject started = core.ok("recording_start", "--name", "Story");
				id = started.get("recording_id").getAsString();
				check(corner(context).contains("AI(claude-code) started recording"), corner(context).toString());
				check(core.tool("recording_start").get("error").getAsString().equals("recording_active"), "one at a time");
				context.getInput().holdKeyFor(options -> options.keyUp, 60);
				core.ok("marker_add", "--label", "here", "--color", "#00ff00");
				context.getInput().pressKey(RecordKeys.MARKER);
				core.killAndReturn();
				context.waitTicks(60);
				core.kill();
				context.waitTicks(40);
				context.getInput().pressKey(RecordKeys.PAUSE);
				world.getServer().runCommand("tp @p ~300 ~40 ~");
				context.waitTicks(40);
				world.getConnection().waitForChunksRender();
				context.getInput().pressKey(RecordKeys.PAUSE);
				context.waitTicks(40);
				world.getServer().runCommand("execute in minecraft:the_nether run tp @p 0 100 0");
				context.waitTicks(60);
				GameCore.until(context, "the core is back", () -> core.process() != null && context.computeOnClient(_ -> Core.client().isConnected()));
				core.ok("recording_stop");
				context.runOnClient(_ -> RecordWatch.truths = null);
			}
			JsonObject info = core.ok("recording_info", "--recording_id", id);
			check(info.get("state").getAsString().equals("finished") && info.get("name").getAsString().equals("Story") && info.get("duration_ticks").getAsLong() == truths.size()
					&& info.get("world_kind").getAsString().equals("singleplayer") && info.get("adapter").getAsString().equals("fabric-26.4"), truths.size() + " ticks were seen: " + info);
			JsonArray markers = core.ok("markers_list", "--recording_id", id).getAsJsonArray("items");
			check(markers.size() == 3 && markers.toString().contains("\"here\"") && markers.toString().contains("\"Nether\""), markers.toString());
			for (long tick : new long[] {0, 30, 90, truths.size() / 2, truths.lastKey() - 30, truths.lastKey()}) summary(core.ok("summary_at", "--recording_id", id, "--tick", Long.toString(tick)), truths.get(tick), tick);
			play(context, id, truths);
			long size = 0;
			try (var files = Files.walk(core.data.resolve("recordings").resolve(id))) {
				for (Path file : files.filter(Files::isRegularFile).toList()) size += Files.size(file);
			} catch (IOException e) {
				throw new AssertionError(e);
			}
			LOG.info("RESULT {} real core: a story of {} ticks and {} things, {} KB on the disk", GRAPHICS, truths.size(), truths.firstEntry().getValue().count(), size / 1024);
		}
	}

	/** What the tool says about a tick, held against the game. The core rounds places to 1/4096 of a block and angles to 1/1024 degree. */
	private static void summary(JsonObject said, Truth truth, long tick) {
		check(said.get("tick").getAsLong() == tick, said.toString());
		Map<UUID, Recorded.Creature> real = truth.creatures();
		JsonArray all = said.getAsJsonArray("entities");
		check(all.size() == real.size(), "tick " + tick + ": " + all.size() + " things, not " + real.size());
		for (JsonElement one : all) {
			JsonObject thing = one.getAsJsonObject();
			Recorded.Creature creature = real.get(UUID.fromString(thing.get("uuid").getAsString()));
			JsonArray pos = thing.getAsJsonArray("pos");
			check(creature != null && creature.type().equals(thing.get("type").getAsString()) && creature.kind().equals(thing.get("kind").getAsString()) && creature.name().equals(thing.get("name").getAsString())
					&& near(pos.get(0), creature.x(), 0.0002) && near(pos.get(1), creature.y(), 0.0002) && near(pos.get(2), creature.z(), 0.0002) && near(thing.get("yaw"), creature.yaw(), 0.001)
					&& near(thing.get("pitch"), creature.pitch(), 0.001) && near(thing.get("height"), creature.height(), 1e-6), "tick " + tick + ": " + thing + ", not " + creature);
		}
	}

	private static boolean near(JsonElement said, double real, double far) {
		return Math.abs(said.getAsDouble() - real) <= far;
	}

	private static void play(ClientGameTestContext context, String id, TreeMap<Long, Truth> truths) {
		InStream stream = context.computeOnClient(_ -> Core.client().readReplay(UUID.fromString(id), 0));
		List<InStream.Item> items = new ArrayList<>();
		GameCore.until(context, "the recording comes back", () -> {
			try {
				for (InStream.Item item; (item = stream.poll()) != null;) items.add(item);
			} catch (teseract.link.CoreFailure e) {
				throw new AssertionError(e);
			}
			return stream.isOver();
		});
		Recorded recorded = Recorded.ofItems(items);
		check(recorded.ticks() == truths.size(), recorded.ticks() + " ticks came back, not " + truths.size());
		context.runOnClient(game -> {
			TestPlayer player = new TestPlayer(game, recorded);
			player.begin(0);
			int wrong = 0;
			while (player.tick() < recorded.ticks()) {
				player.step();
				String difference = truths.get(player.tick() - 1).difference(player.look(), 0.001);
				if (difference != null && wrong++ < 5) LOG.info("RESULT   real core tick {}: {}", player.tick() - 1, difference.substring(0, Math.min(500, difference.length())));
			}
			player.close();
			check(wrong == 0, wrong + " ticks differ");
			LOG.info("RESULT {} real core: played {} ticks from the core, 0 differ", GRAPHICS, recorded.ticks());
		});
		context.waitTicks(3);
	}

	private static String read(Path file) {
		try {
			return Files.readString(file);
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	/** Other games of this user record and are killed, break down or are closed. */
	private static void knowsHowGamesEnd(ClientGameTestContext context) {
		try (RealCore core = new RealCore(context, "[advanced]\nreconnect_wait_seconds = 3\n")) {
			for (Map.Entry<String, String> end : Map.of("killed", "recovered", "crash", "recovered", "quit", "finished").entrySet()) {
				if (!end.getKey().equals("quit") && !Only.mayEndByForce("real core: a game that is " + end.getKey())) continue;
				List<String> before = ids(core);
				try (WorkerProcess game = WorkerProcess.ofUser(cleaned(context), WorkerTest.development(), core.data, core.data.resolveSibling("real-" + end.getKey()), end.getKey())) {
					String[] id = new String[1];
					GameCore.until(context, "the other game records", GameCore.WITH_ITS_START, () -> {
						check(game.process.isAlive() || end.getKey().equals("quit") || end.getKey().equals("crash"), "it ended: " + game.end());
						id[0] = ids(core).stream().filter(one -> !before.contains(one)).findFirst().orElse(null);
						return id[0] != null;
					});
					if (end.getKey().equals("killed")) {
						GameCore.until(context, "a while of it", () -> core.ok("recording_info", "--recording_id", id[0]).get("duration_ticks").getAsLong() >= 100);
						game.process.destroyForcibly();
					}
					GameCore.until(context, "the recording is over", () -> List.of("finished", "recovered").contains(core.ok("recording_info", "--recording_id", id[0]).get("state").getAsString()));
					JsonObject info = core.ok("recording_info", "--recording_id", id[0]);
					check(info.get("state").getAsString().equals(end.getValue()) && info.get("duration_ticks").getAsLong() >= 100, end + ": " + info);
					LOG.info("RESULT {} real core, game {}: {} with {} ticks", GRAPHICS, end.getKey(), info.get("state").getAsString(), info.get("duration_ticks").getAsLong());
				} catch (IOException e) {
					throw new AssertionError(e);
				}
			}
		}
	}

	private static List<String> ids(RealCore core) {
		return core.ok("recordings_list").getAsJsonArray("items").asList().stream().map(one -> one.getAsJsonObject().get("id").getAsString()).toList();
	}

	/** How this game was started, as a description for others. */
	private static JsonObject cleaned(ClientGameTestContext context) {
		return context.computeOnClient(_ -> new com.google.gson.GsonBuilder().setFieldNamingPolicy(com.google.gson.FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES).create()
				.toJsonTree(teseract.core.LaunchCheck.ofThisGame(GRAPHICS)).getAsJsonObject());
	}

	/** An AI wants a picture, so the core starts a hidden game from what this one told. That game cannot play recordings yet, but it comes, and it goes with its core. */
	private static void startsAHiddenGame(ClientGameTestContext context) {
		try (RealCore core = new RealCore(context, "")) {
			String id;
			try (TestSingleplayerContext world = context.worldBuilder().create()) {
				world.getConnection().waitForChunksRender();
				id = core.ok("recording_start").get("recording_id").getAsString();
				context.waitTicks(40);
				core.ok("recording_stop");
			}
			// What a real installation does not need: Loom's own settings, and nothing of the game tests.
			WatchTest.tellHow(context);
			String scene = core.ok("scene_create", "--recording_id", id).get("id").getAsString();
			JsonObject[] answer = new JsonObject[1];
			boolean[] seen = new boolean[1];
			Thread ask = Thread.ofVirtual().start(() -> answer[0] = plain(core, "preview_frames", "--scene_id", scene, "--t", "0", "--out", core.data.resolveSibling("pictures").toString()));
			GameCore.until(context, "the hidden game", () -> {
				JsonObject background = core.ok("status").getAsJsonObject("background_games");
				if (!seen[0] && !background.getAsJsonArray("games").isEmpty() && background.getAsJsonArray("games").get(0).getAsJsonObject().has("graphics")) {
					seen[0] = true;
					LOG.info("RESULT {} real core: a hidden game came: {}", GRAPHICS, background.getAsJsonArray("games"));
				}
				return !ask.isAlive();
			});
			LOG.info("RESULT {} real core: the answer to the wish for a picture: {}", GRAPHICS, answer[0]);
			check(seen[0], "no hidden game was seen; the answer was " + answer[0]);
		}
	}

	/** How a hidden game comes to its end. */
	private enum End { CORE_ENDS_DURING_PREVIEWS, CORE_ENDS_DURING_A_VIDEO, CORE_ENDS_WHILE_IT_LOADS, NOT_NEEDED, CORE_ENDS_DURING_SERVER_PACKS }

	/**
	 * Ten hidden games, most of them in the middle of drawing. Each has to close by itself when it is asked, as a game that its player closes.
	 */
	private static void endsHiddenGamesGently(ClientGameTestContext context) {
		int forced = 0;
		List<String> all = new ArrayList<>();
		try (RealCore core = new RealCore(context, Film.setting() + "[advanced]\nworker_idle_seconds = 3\n")) {
			String id, withPack;
			try (TestSingleplayerContext world = context.worldBuilder().create()) {
				world.getConnection().waitForChunksRender();
				id = core.ok("recording_start").get("recording_id").getAsString();
				context.waitTicks(100);
				core.ok("recording_stop");
				// The same way in which a server gives its packs. When the world of this recording closes, the game loads its resources anew.
				Path pack = RecordTest.pack(core.data, "gentle");
				context.runOnClient(game -> {
					game.getDownloadedPackSource().allowServerPacks();
					game.getDownloadedPackSource().pushLocalPack(UUID.randomUUID(), pack);
				});
				GameCore.until(context, "the pack", () -> context.computeOnClient(game -> game.gui.overlay() == null && WatchTest.inUse(game) == 1));
				withPack = core.ok("recording_start").get("recording_id").getAsString();
				context.waitTicks(100);
				core.ok("recording_stop");
			}
			GameCore.until(context, "the pack is gone with the world", () -> context.computeOnClient(game -> game.gui.overlay() == null && WatchTest.inUse(game) == 0));
			WatchTest.tellHow(context);
			String packs = core.ok("scene_create", "--recording_id", withPack).get("id").getAsString();
			String scene = core.ok("scene_create", "--recording_id", id).get("id").getAsString();
			// Without keyframes it has no length, and nobody makes a video of that.
			core.ok("turn_take", "--scene_id", scene);
			core.ok("scene_set_range", "--scene_id", scene, "--in_point", "0", "--out_point", "4");
			core.ok("turn_release", "--scene_id", scene);
			Path log = core.data.resolve("workers/1.log"), before = core.data.resolve("workers/1.old.log"), pictures = core.data.resolveSibling("gentle");
			for (int i = 0; i < 10; i++) {
				End end = End.values()[i % End.values().length];
				// Java can only end the core by force there, and that takes the game along.
				if (end != End.NOT_NEEDED && !ProcessHandle.current().supportsNormalTermination() && !Only.mayEndByForce("real core, gentle: " + end)) continue;
				// The last core told it, the next one has it from its file. It takes a moment until it runs.
				GameCore.until(context, "a core without hidden games", () -> core.process() != null && games(core).isEmpty());
				// What the last game said would look like this one's.
				try {
					Files.deleteIfExists(log);
					Files.deleteIfExists(before);
				} catch (IOException e) {
					throw new AssertionError(e);
				}
				boolean[] over = new boolean[1];
				UUID[] video = new UUID[1];
				Thread asks = Thread.ofVirtual().start(() -> {
					if (end == End.CORE_ENDS_DURING_A_VIDEO) return;
					do plain(core, "preview_frames", "--scene_id", end == End.CORE_ENDS_DURING_SERVER_PACKS ? packs : scene, "--t", "0.5,1,1.5,2,2.5,3,3.5,4", "--width", "1920", "--height", "1080", "--out", pictures.toString());
					while (!over[0] && end != End.NOT_NEEDED);
				});
				if (end == End.CORE_ENDS_DURING_A_VIDEO) {
					JsonObject job = core.ok("export_start", "--scene_ids", scene, "--settings", ExportTest.settings(1920, 1080, 60, "png_sequence", "")).getAsJsonArray("items").get(0).getAsJsonObject();
					check(job.has("job_id"), job.toString());
					video[0] = UUID.fromString(job.get("job_id").getAsString());
				}
				ProcessHandle[] game = new ProcessHandle[1];
				String wanted = end == End.CORE_ENDS_WHILE_IT_LOADS ? "Using graphics backend" : end == End.CORE_ENDS_DURING_A_VIDEO ? "Draws a video of" : "Drew ";
				GameCore.until(context, end + ": the hidden game is so far", GameCore.WITH_ITS_START, () -> {
					if (game[0] == null) game[0] = core.process().descendants().filter(one -> one.info().command().orElse("").contains("java")).findFirst().orElse(null);
					return game[0] != null && written(log).contains(wanted);
				});
				ProcessHandle last = core.process();
				over[0] = true;
				long began = System.nanoTime();
				// As the system does it when somebody signs out: the core has the least time then.
				if (end != End.NOT_NEEDED) last.destroy();
				GameCore.until(context, end + ": the hidden game is gone", 60, () -> !game[0].isAlive());
				double seconds = (System.nanoTime() - began) / 1e9;
				boolean isForced = !endedInPeace(context, before, log);
				if (isForced) forced++;
				// Otherwise it closed the graphics device while others may still have used it, and only had luck.
				var waited = java.util.regex.Pattern.compile("waited (\\d+) ms for its background threads").matcher(written(before) + written(log));
				check(isForced || waited.find(), end + ": it did not wait for its background threads");
				String said = written(before) + written(log);
				check(end != End.CORE_ENDS_DURING_SERVER_PACKS || said.indexOf("Reloading ResourceManager", said.indexOf("The hidden game ends")) > 0, "no server pack was taken back at the end, so this looked at nothing");
				all.add(String.format(java.util.Locale.ROOT, "%s %.1f s, %s", end, seconds, isForced ? "BY FORCE" : waited.group(1) + " ms of them for threads"));
				LOG.info("RESULT {} real core, gentle {}: {}", GRAPHICS, i + 1, all.getLast());
				GameCore.until(context, "whoever asked has an answer", 60, () -> !asks.isAlive());
				if (end != End.NOT_NEEDED) {
					GameCore.until(context, "the next core", 60, () -> core.process() != null && core.process().pid() != last.pid() && context.computeOnClient(_ -> Core.client().isConnected()));
					if (video[0] != null) core.tool("export_cancel", "--job_id", video[0].toString());
				}
			}
		}
		LOG.info("RESULT {} real core, gentle: {} of {} hidden games needed force: {}", GRAPHICS, forced, all.size(), all);
		check(forced == 0, forced + " needed force: " + all);
	}

	private static JsonArray games(RealCore core) {
		return core.ok("status").getAsJsonObject("background_games").getAsJsonArray("games");
	}

	/** The core writes down how it ended. If it says nothing, nobody knows, and that does not count as peace. The next core may have begun a new file for a game of its own already. */
	private static boolean endedInPeace(ClientGameTestContext context, Path... logs) {
		String said = "";
		for (int i = 0; i < 100 && !said.contains("The game ended"); i++) {
			context.waitTicks(2);
			for (Path log : logs) {
				said = written(log).stripTrailing();
				if (said.contains("The game ended")) break;
			}
		}
		if (said.endsWith("The game ended by itself with 0 (0x00000000).")) return true;
		LOG.warn("RESULT {} real core, gentle: the last words: {}", GRAPHICS, said.substring(Math.max(0, said.length() - 400)));
		return false;
	}

	/** What is in the file by now, or nothing as long as it is not there. */
	private static String written(Path file) {
		try {
			return Files.exists(file) ? Files.readString(file) : "";
		} catch (IOException e) {
			return "";
		}
	}

	/** On another thread, while the game goes on. */
	private static JsonObject plain(RealCore core, String... words) {
		try {
			List<String> command = new ArrayList<>(List.of(System.getProperty("teseract.test.core")));
			command.addAll(List.of(words));
			command.addAll(List.of("--data", core.data.toString(), "--as", "claude-code", "--json"));
			Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
			String text = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
			JsonObject answer = new JsonObject();
			answer.addProperty("said", text);
			return answer;
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}
}
