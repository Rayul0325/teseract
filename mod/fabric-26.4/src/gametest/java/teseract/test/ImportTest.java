package teseract.test;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.UUID;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import teseract.core.Core;
import teseract.editor.EditorHands;
import teseract.link.InStream;
import teseract.record.FlashbackFile;
import teseract.record.RecordKeys;
import teseract.replay.Replay;
import teseract.replay.ReplayCheck;
import teseract.test.player.Recorded;
import teseract.test.player.Truth;

/**
 * One of our own recordings, written in the form of Flashback and brought in again by a hidden game, is the same in every tick: where everybody is and looks, the time, the weather.
 * {@link ImportCheck} does the same with real files of Flashback, which are not in the repository.
 */
public final class ImportTest implements FabricClientGameTest {
	private static final Logger LOG = LoggerFactory.getLogger("teseract-test");
	private static final String GRAPHICS = System.getProperty("teseract.graphics", "vulkan");

	@Override
	public void runTest(ClientGameTestContext context) {
		if (Only.leavesOut(ImportTest.class)) return;
		if (!RealCore.isThere()) {
			LOG.warn("RESULT {} import: NOT CHECKED, there is no core. In core/: cargo build -p teseract --release", GRAPHICS);
			return;
		}
		try (RealCore core = new RealCore(context, "")) {
			Path file = core.data.resolveSibling("flashback-made.zip");
			String ours = record(context, core, file);
			WatchTest.tellHow(context);
			byte[] before = Files.readAllBytes(file);
			String id = core.ok("recording_import", "--path", file.toString(), "--name", "Brought").get("recording_id").getAsString();
			if (listed(core, id)) throw new AssertionError("it is in the list before it is there");
			// One that is called off at any moment leaves nothing, and does not disturb the others.
			String away = core.ok("recording_import", "--path", file.toString()).get("recording_id").getAsString();
			JsonObject[] status = new JsonObject[1];
			GameCore.until(context, "it is brought in", GameCore.WITH_ITS_START, () -> {
				status[0] = core.tool("import_status", "--recording_id", id);
				return !List.of("waiting", "running").contains(status[0].get("state").getAsString());
			});
			LOG.info("RESULT {} import: {}", GRAPHICS, status[0]);
			core.ok("import_cancel", "--recording_id", away);
			JsonObject[] gone = new JsonObject[1];
			GameCore.until(context, "the other one is called off", () -> {
				gone[0] = core.tool("import_status", "--recording_id", away);
				return !List.of("waiting", "running").contains(gone[0].get("state").getAsString());
			});
			LOG.info("RESULT {} import, called off: {}", GRAPHICS, gone[0]);
			boolean late = gone[0].get("state").getAsString().equals("done");
			if (gone[0].has("error") || listed(core, away) != late) throw new AssertionError(gone[0].toString());
			try (var left = Files.list(core.data.resolve("recordings"))) {
				if (left.anyMatch(one -> one.getFileName().toString().startsWith(".tmp-"))) throw new AssertionError("something is left");
			}
			// It has one note that nobody knows, and says so.
			String without = status[0].getAsJsonArray("without").toString();
			if (!status[0].get("state").getAsString().equals("done") || !without.contains("\"unknown\"") || without.contains("\"packets\"")) throw new AssertionError(status[0].toString());
			if (!listed(core, id)) throw new AssertionError("it is not in the list");
			if (!java.util.Arrays.equals(before, Files.readAllBytes(file))) throw new AssertionError("the file is another one");
			if (!ImportCheck.compare(core.data, GRAPHICS + " import", id, ours)) throw new AssertionError("it is not the same, see above");
			keepsItsLand(read(context, id, 0));
			spoiled(context, core, file, ours);
			leaps(context, id);
			dropped(context, core, file);
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	private static Path spoiled(Path file) {
		return file.resolveSibling("flashback-spoiled.zip");
	}

	/** What came before the damage is kept, every tick of it, and it says how much that is. */
	private static void spoiled(ClientGameTestContext context, RealCore core, Path file, String ours) {
		long ticks = core.ok("recording_info", "--recording_id", ours).get("duration_ticks").getAsLong();
		String id = core.ok("recording_import", "--path", spoiled(file).toString()).get("recording_id").getAsString();
		JsonObject[] status = new JsonObject[1];
		GameCore.until(context, "the damaged one is brought in", () -> {
			status[0] = core.tool("import_status", "--recording_id", id);
			return !List.of("waiting", "running").contains(status[0].get("state").getAsString());
		});
		LOG.info("RESULT {} import, damaged: {}", GRAPHICS, status[0]);
		boolean says = status[0].getAsJsonArray("without").asList().stream().map(one -> one.getAsJsonObject()).anyMatch(one -> one.get("what").getAsString().equals("end") && one.get("count").getAsLong() == ticks);
		if (!says || core.ok("recording_info", "--recording_id", id).get("duration_ticks").getAsLong() != ticks) throw new AssertionError(ticks + " ticks were good: " + status[0]);
	}

	/** Somebody drops the file on the list of recordings, sees how far it is, and then it is there and picked. */
	private static void dropped(ClientGameTestContext context, RealCore core, Path file) {
		EditorHands hands = new EditorHands(context);
		context.runOnClient(_ -> EditorHands.toRecordings());
		hands.until("the list", hands::isAtRecordings);
		List<UUID> before = hands.recordings().stream().map(one -> one.id()).toList();
		hands.drop(file, file, file);
		hands.until("its line", () -> !hands.arrivals().isEmpty());
		picture(context, "arrival");
		hands.until("all are there", () -> hands.recordings().size() == before.size() + 3 && hands.arrivals().isEmpty());
		hands.until("the last one is picked", () -> hands.picked() != null && !before.contains(hands.picked()));
		context.waitTicks(20);
		picture(context, "arrived");
		if (!hands.said().isEmpty()) throw new AssertionError(hands.said());
		context.setScreen(net.minecraft.client.gui.screens.TitleScreen::new);
	}

	private static void picture(ClientGameTestContext context, String name) {
		LOG.info("RESULT {} import, picture: {}", GRAPHICS, context.takeScreenshot(TestScreenshotOptions.of(GRAPHICS + "-" + name).disableCounterPrefix()));
	}

	private static boolean listed(RealCore core, String id) {
		return core.ok("recordings_list").toString().contains(id);
	}

	/** It has a restart point, and whoever begins there is in the same world as somebody who came all the way. */
	private static void leaps(ClientGameTestContext context, String id) {
		Recorded from = read(context, id, 630);
		long point = from.starts.firstKey();
		if (point != 600) throw new AssertionError("the best place to begin before 630 is " + point);
		byte[] body = from.starts.firstEntry().getValue();
		Replay replay = ReplayTest.open(context, UUID.fromString(id));
		context.runOnClient(_ -> {
			replay.viewer().fly();
			TreeMap<Long, Truth> looks = new TreeMap<>();
			for (long tick = 0; tick < point + 60; tick++) {
				ReplayCheck.go(replay, tick);
				if (tick >= point) looks.put(tick, ReplayCheck.look(replay));
			}
			long land = ReplayCheck.digest(replay);
			ReplayCheck.begin(replay, point, body);
			int wrong = 0;
			for (var look : looks.entrySet()) {
				ReplayCheck.go(replay, look.getKey());
				String difference = look.getValue().difference(ReplayCheck.look(replay), ReplayTest.FAR);
				if (difference != null && wrong++ < 5) LOG.info("RESULT   from the restart point, tick {}: {}", look.getKey(), difference.substring(0, Math.min(500, difference.length())));
			}
			LOG.info("RESULT {} import: {} ticks from the restart point at {}, {} differ; it has {} KB", GRAPHICS, looks.size(), point, wrong, body.length / 1024);
			if (wrong > 0 || ReplayCheck.digest(replay) != land) throw new AssertionError("the restart point leads somewhere else");
		});
		ReplayTest.close(context);
	}

	private static Recorded read(ClientGameTestContext context, String id, long tick) {
		InStream stream = context.computeOnClient(_ -> Core.client().readReplay(UUID.fromString(id), tick));
		List<InStream.Item> items = new ArrayList<>();
		GameCore.until(context, "the recording comes back", () -> {
			try {
				for (InStream.Item item; (item = stream.poll()) != null;) items.add(item);
			} catch (teseract.link.CoreFailure e) {
				throw new AssertionError(e);
			}
			return stream.isOver();
		});
		return Recorded.ofItems(items);
	}

	/** During the pause the player went far away. The land stays until the cut. */
	private static void keepsItsLand(Recorded recorded) {
		long cut = recorded.starts.lastKey();
		if (cut < 20) throw new AssertionError("there is no pause in it");
		long gone = recorded.packets.getOrDefault(cut - 1, List.of()).stream().filter(FlashbackFile::takesLand).count();
		if (gone > 0) throw new AssertionError(gone + " pieces of land go in the last tick before the pause");
	}

	/** Records a walk and writes the file. Gives the number of the recording. */
	private static String record(ClientGameTestContext context, RealCore core, Path file) {
		try (TestSingleplayerContext world = context.worldBuilder().setUseConsistentSettings(false).adjustSettings(settings -> settings.setSeed("20261224")).create()) {
			world.getConnection().waitForChunksRender();
			RecordTest.crowd(world.getServer(), 40);
			context.waitTicks(20);
			String id = core.ok("recording_start").get("recording_id").getAsString();
			// Long enough for a restart point.
			context.waitTicks(560);
			context.getInput().holdKeyFor(options -> options.keyUp, 50);
			context.getInput().moveCursor(120, 30);
			world.getServer().runCommand("execute at @p run setblock ~ ~3 ~2 minecraft:gold_block");
			context.getInput().holdKeyFor(options -> options.keyShift, 15);
			world.getServer().runCommand("weather rain");
			context.getInput().holdKeyFor(options -> options.keyLeft, 40);
			world.getServer().runCommand("execute in minecraft:the_nether run tp @p 0 100 0");
			context.waitTicks(40);
			world.getServer().runCommand("execute in minecraft:overworld run tp @p 8 90 8");
			context.waitTicks(30);
			context.getInput().pressKey(RecordKeys.PAUSE);
			world.getServer().runCommand("execute in minecraft:overworld run tp @p 508 90 8");
			context.waitTicks(30);
			context.getInput().pressKey(RecordKeys.PAUSE);
			context.waitTicks(40);
			core.ok("recording_stop");
			GameCore.until(context, "it is saved", () -> core.ok("recording_info", "--recording_id", id).get("state").getAsString().equals("finished"));
			Recorded recorded = read(context, id, 0);
			context.runOnClient(game -> {
				try {
					FlashbackFile.write(file, recorded, game.level.registryAccess(), false);
					FlashbackFile.write(spoiled(file), recorded, game.level.registryAccess(), true);
				} catch (IOException e) {
					throw new AssertionError(e);
				}
			});
			return id;
		}
	}
}
