package teseract.test;

import com.google.gson.JsonObject;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.TestInput;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerConnection;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import teseract.core.Corner;
import teseract.record.RecordKeys;
import teseract.record.Recording;
import teseract.test.player.Recorded;
import teseract.test.player.TestPlayer;
import teseract.test.player.Truth;

/** Records the real game with the stand-in core, compares the summary with the game, and plays every recording again without a server. */
public final class RecordTest implements FabricClientGameTest {
	private static final Logger LOG = LoggerFactory.getLogger("teseract-test");
	private static final String GRAPHICS = System.getProperty("teseract.graphics", "vulkan");
	/** What a place may be off in a replay. The game's own packets are no finer. */
	private static final double FAR = 0.001;

	private final TreeMap<Long, Truth> truths = new TreeMap<>();

	@Override
	public void runTest(ClientGameTestContext context) {
		if (Only.leavesOut(RecordTest.class)) return;
		part("menu", () -> refusesOutsideOfWorlds(context));
		part("life", () -> recordsALife(context));
		part("pause", () -> pausesAndGoesOnFarAway(context));
		part("light", () -> knowsLightThatIsOnItsWay(context));
		part("points", () -> copiesTheLandLittleByLittle(context));
		part("numbers", () -> outlivesOtherNumbers(context));
		part("next", () -> recordsTheNextServer(context));
		part("refused", () -> seesWhatTheServerRefuses(context));
		part("twins", () -> copiesWhatIsOnItsWay(context));
		part("unlisted", () -> keepsPlayersWhoAreNotListed(context));
		part("mark", () -> looksAsBefore(context));
		part("leaves", () -> leavesABoat(context));
		part("keys", () -> keepsNoKeys(context));
		part("dimension", () -> followsIntoOtherDimensions(context));
		part("crowd", () -> goesOnWhileTheCoreIsKilled(context));
		part("ai", () -> doesWhatAnAiAsks(context));
		part("menu-buttons", () -> hasButtonsAndNoMarkInPictures(context));
		part("auto", () -> recordsByItself(context));
		part("pack", () -> keepsServerPacks(context));
		part("server", () -> recordsOnAServer(context));
		part("killed", () -> livesOnAfterTheGame(context));
		part("mistakes", () -> survivesMistakes(context));
		part("slow", () -> saysThatItIsNotReady(context));
		part("disk", () -> saysThatTheDiskIsFull(context));
		part("misfit", () -> isOffBesideAModInTheWay(context));
		if (!failed.isEmpty()) throw new AssertionError(failed.size() + " parts failed: " + failed);
	}

	private static final List<String> failed = new ArrayList<>();

	private static void part(String name, Runnable test) {
		if (Only.leavesOut(RecordTest.class, name)) return;
		try {
			test.run();
		} catch (AssertionError e) {
			// The others still tell something.
			LOG.error("RESULT {} {} FAILED: {}", GRAPHICS, name, e.getMessage(), e);
			failed.add(name);
		}
	}

	private static void check(boolean fine, String what) {
		if (!fine) throw new AssertionError(what);
	}

	static List<String> corner(ClientGameTestContext context) {
		return context.computeOnClient(_ -> Corner.texts());
	}

	private static Path shot(ClientGameTestContext context, String name) {
		return context.takeScreenshot(TestScreenshotOptions.of(GRAPHICS + "-" + name).disableCounterPrefix());
	}

	// ---- helpers

	private void watch(ClientGameTestContext context) {
		context.runOnClient(_ -> {
			truths.clear();
			RecordWatch.truths = truths;
		});
	}

	private static UUID id(ClientGameTestContext context) {
		return context.computeOnClient(_ -> Recording.id());
	}

	/** Waits until the core has the last step, and takes the recording apart. */
	private static Recorded finished(GameCore core, UUID id) {
		core.await("the last step", heard -> heard.is("recording") && heard.head().get("recording_id").getAsString().equals(id.toString())
				&& List.of("stopped", "cancelled").contains(heard.head().get("event").getAsString()));
		Recorded recorded = Recorded.ofStandIn(core.core.out, id);
		check(recorded.problem() == null, recorded.problem());
		return recorded;
	}

	/** The summary says for every tick what the game said, and names every block that changed. */
	private void compareSummary(String name, Recorded recorded) {
		check(truths.size() == recorded.ticks(), truths.size() + " ticks were seen, " + recorded.ticks() + " recorded");
		Map<String, String> named = new HashMap<>();
		for (Recorded.Block one : recorded.blocks) named.put(one.tick() + " " + one.x() + " " + one.y() + " " + one.z(), one.block());
		int blocks = 0;
		Truth before = null;
		for (Map.Entry<Long, Truth> one : truths.entrySet()) {
			String wrong = one.getValue().differenceFrom(recorded.rows.get(one.getKey()));
			check(wrong == null, name + ", summary of tick " + one.getKey() + ": " + wrong);
			// What changed in a pause is in the new start state.
			if (before != null && !recorded.starts.containsKey(one.getKey())) {
				for (Recorded.Block changed : one.getValue().changedSince(before, one.getKey())) {
					String said = named.get(changed.tick() + " " + changed.x() + " " + changed.y() + " " + changed.z());
					check(changed.block().equals(said), name + ": " + changed + " but the summary says " + said);
					blocks++;
				}
			}
			before = one.getValue();
		}
		LOG.info("RESULT {} {}: the summary is right for {} ticks and {} changed blocks ({} rows of blocks)", GRAPHICS, name, truths.size(), blocks, recorded.blocks.size());
	}

	/** Plays it from the first tick to the last and from some ticks in between. */
	private Map<String, Integer> compareReplay(ClientGameTestContext context, String name, Recorded recorded) {
		return context.computeOnClient(game -> {
			check(truths.firstEntry().getValue().difference(truths.lastEntry().getValue(), FAR) != null, "nothing happens in this recording, so it proves nothing");
			Truth.forget();
			TestPlayer player = new TestPlayer(game, recorded);
			Map<Long, String> wrong = new TreeMap<>();
			long since = System.nanoTime();
			player.begin(0);
			while (player.tick() < recorded.ticks()) {
				player.step();
				long tick = player.tick() - 1;
				String difference = truths.get(tick).difference(player.look(), FAR);
				if (difference != null) wrong.put(tick, difference);
			}
			LOG.info("RESULT {} {}: played {} ticks in {} ms, {} differ; farthest {} blocks, most turned {} degrees, legs {}; {} things at the end; passed over {}", GRAPHICS, name, recorded.ticks(),
					(System.nanoTime() - since) / 1_000_000, wrong.size(), String.format(Locale.ROOT, "%.5f", Truth.farthest), String.format(Locale.ROOT, "%.2f", Truth.mostTurned), String.format(Locale.ROOT, "%.3f", Truth.mostStepped),
					truths.lastEntry().getValue().count(), player.passedOver);
			wrong.entrySet().stream().limit(15).forEach(one -> LOG.info("RESULT   {} tick {}: {}", name, one.getKey(), one.getValue().substring(0, Math.min(600, one.getValue().length()))));
			// The first thing that is off, and what was said about it.
			if (!wrong.isEmpty()) {
				Map.Entry<Long, String> first = wrong.entrySet().iterator().next();
				java.util.regex.Matcher id = java.util.regex.Pattern.compile("#(\\d+)").matcher(first.getValue());
				if (id.find()) player.about(Integer.parseInt(id.group(1)), first.getKey() - 12, first.getKey()).forEach(one -> LOG.info("RESULT     {}", one));
			}
			player.close();
			LOG.info("RESULT   {} own actions {}", name, player.own);
			check(wrong.isEmpty(), name + ": " + wrong.size() + " ticks differ, the first " + wrong.entrySet().stream().findFirst().orElse(null));
			return player.own;
		});
	}

	private static void size(String name, Recorded recorded) {
		long start = recorded.starts.values().stream().mapToLong(one -> one.length).sum(), rest = recorded.size - start;
		LOG.info("RESULT {} {}: {} ticks, start states {} KB, the rest {} KB before the core packs it", GRAPHICS, name, recorded.ticks(), start / 1024, rest / 1024);
	}

	private static void cost(ClientGameTestContext context, String name) {
		long[] cost = context.computeOnClient(_ -> Recording.cost());
		long ticks = context.computeOnClient(_ -> Recording.ticks());
		LOG.info("RESULT {} {}: game thread {} us per tick, start state {} ms; writer {} us per tick", GRAPHICS, name, cost[0] / 1000 / Math.max(1, ticks), cost[1] / 1_000_000, cost[2] / 1000 / Math.max(1, ticks));
	}

	// ---- the tests

	private static void refusesOutsideOfWorlds(ClientGameTestContext context) {
		try (GameCore core = GameCore.start(context, "record-menu", "")) {
			for (String action : List.of("start", "pause", "marker")) {
				JsonObject answer = core.ask("{\"type\": \"recording_control\", \"action\": \"" + action + "\", \"by\": \"ai:test\"}");
				String error = answer.getAsJsonObject("error").get("error").getAsString();
				check(error.equals(action.equals("start") ? "not_in_world" : "not_recording"), action + ": " + answer);
			}
			check(corner(context).isEmpty(), "nothing happened, so nothing is said: " + corner(context));
		}
	}

	/** Thirty seconds in a world of one's own, begun after walking around, with everything the recorder cannot learn from packets. */
	private void recordsALife(ClientGameTestContext context) {
		try (GameCore core = GameCore.start(context, "record-life", "")) {
			Recorded recorded;
			UUID id;
			try (TestSingleplayerContext world = context.worldBuilder().create()) {
				world.getConnection().waitForChunksRender();
				prepare(context, world.getServer());
				LOG.info("RESULT {} life: {} chunks are written as the game writes them", GRAPHICS, context.computeOnClient(game -> teseract.record.ChunkCheck.compare(game, 6)));
				playMusic(world.getServer());
				context.waitTicks(20);
				openLids(world.getServer());
				context.waitTicks(4);
				watch(context);
				context.getInput().pressKey(RecordKeys.START);
				id = id(context);
				check(id != null, "the key starts a recording");
				check(corner(context).size() == 1 && corner(context).getFirst().startsWith("Recording 0:0"), "the mark: " + corner(context));
				live(context, world.getServer(), world.getConnection());
				cost(context, "life");
				context.getInput().pressKey(RecordKeys.START);
				check(id(context) == null, "the key ends it");
				check(corner(context).stream().noneMatch(text -> text.startsWith("Recording 0")), "the mark is gone: " + corner(context));
			}
			recorded = finished(core, id);
			check(recorded.steps.getLast().head().get("complete").getAsBoolean() && recorded.ticks() >= 600, recorded.ticks() + " ticks");
			check(recorded.steps.stream().filter(step -> step.event().equals("marker")).count() == 2, "two markers");
			size("life", recorded);
			teseract.record.StartState state = teseract.record.StartState.read(recorded.starts.firstEntry().getValue());
			check(state.lids().size() == 3, "three open lids: " + state.lids());
			check(state.songs().size() == 1 && state.songs().getFirst().ticks() >= 20, "a jukebox that has played for a while: " + state.songs());
			String boards = truths.firstEntry().getValue().boards;
			for (String one : List.of("team red", "objective points", "score points", "shown", "boss Boss", "map ", "lid ")) check(boards.contains(one), "there is no " + one + " to compare in " + boards);
			compareSummary("life", recorded);
			Map<String, Integer> own = compareReplay(context, "life", recorded);
			for (String kind : List.of("SwingAnimation", "BlockDestruction", "LevelEvent", "BlockUpdate", "Sound", "SetEquipment", "SetHeldSlot", "SetPlayerInventory"))
				check(own.containsKey("Clientbound" + kind + "Packet"), "no " + kind + " among " + own);
		}
	}

	private static void playMusic(TestServerContext server) {
		server.runOnServer(running -> {
			var player = running.getPlayerList().getPlayers().getFirst();
			var pos = player.blockPosition().offset(-3, 0, -3);
			player.level().setBlock(pos, net.minecraft.world.level.block.Blocks.JUKEBOX.defaultBlockState(), 3);
			((net.minecraft.world.level.block.entity.JukeboxBlockEntity) player.level().getBlockEntity(pos)).setTheItem(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.MUSIC_DISC_CAT));
		});
	}

	/** Three boxes that open just before the recording begins. */
	private static void openLids(TestServerContext server) {
		server.runOnServer(running -> {
			var player = running.getPlayerList().getPlayers().getFirst();
			var pos = player.blockPosition().offset(2, 0, 4);
			for (var block : List.of(net.minecraft.world.level.block.Blocks.CHEST, net.minecraft.world.level.block.Blocks.ENDER_CHEST, net.minecraft.world.level.block.Blocks.SHULKER_BOX)) {
				player.level().setBlock(pos, block.defaultBlockState(), 3);
				player.level().blockEvent(pos, block, 1, 1);
				pos = pos.east(2);
			}
		});
	}

	/** Whatever moves goes on in a copy as it does in the original, at whatever moment the copy was made. */
	private static void copiesWhatIsOnItsWay(ClientGameTestContext context) {
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			world.getConnection().waitForChunksRender();
			for (String line : context.computeOnClient(teseract.record.TwinCheck::all)) LOG.info("RESULT {} twins: {}", GRAPHICS, line);
		}
	}

	/** A place with company, and everything a game holds that nobody sends again. */
	static void prepare(ClientGameTestContext context, TestServerContext server) {
		for (String command : new String[] {"gamerule keep_inventory true", "time set 3000", "kill @e[type=!player]",
			"team add red {\"text\":\"The Reds\"}", "team modify red color red", "team join red @p", "scoreboard objectives add points dummy {\"text\":\"Points\"}",
			"scoreboard objectives setdisplay sidebar points", "scoreboard players set @p points 7", "bossbar add test:boss {\"text\":\"Boss\"}", "bossbar set test:boss players @a", "bossbar set test:boss value 40",
			"effect give @p minecraft:speed infinite 1", "effect give @p minecraft:resistance infinite 4 true", "give @p minecraft:diamond_pickaxe", "give @p minecraft:stone 64", "give @p minecraft:golden_apple 8",
			"give @p minecraft:map", "execute at @p run summon minecraft:cow ~3 ~ ~8", "execute at @p run summon minecraft:sheep ~-3 ~ ~8", "execute at @p run summon minecraft:pig ~2 ~ ~12",
			"execute at @p run summon minecraft:armor_stand ~-2 ~ ~5 {equipment:{head:{id:\"minecraft:diamond_helmet\"}}}",
			"execute at @p run summon minecraft:oak_boat ~4 ~ ~4 {Passengers:[{id:\"minecraft:chicken\"}]}", "execute at @p run setblock ~3 ~ ~3 minecraft:chest", "execute at @p run setblock ~-4 ~ ~3 minecraft:campfire",
			"execute at @p run setblock ~-5 ~ ~5 minecraft:oak_sign{front_text:{messages:[\"hello\",\"\",\"\",\"\"]}}"}) server.runCommand(command);
		TestInput input = context.getInput();
		input.holdKeyFor(options -> options.keyUp, 40);
		// Draws a map, which the server tells once.
		input.lookAt(0, -80);
		input.pressKey(options -> options.keyHotbarSlots[3]);
		input.pressKey(options -> options.keyUse);
		context.waitTicks(10);
		input.pressKey(options -> options.keyHotbarSlots[0]);
		input.lookAt(0, 0);
	}

	/** At least 600 ticks. */
	static void live(ClientGameTestContext context, TestServerContext server, TestServerConnection connection) {
		TestInput input = context.getInput();
		input.holdKey(options -> options.keyUp);
		for (int i = 0; i < 60; i++) {
			input.lookAt(i * 3F, 10);
			if (i == 30) input.pressKey(options -> options.keyJump);
			context.waitTick();
		}
		input.pressKey(RecordKeys.MARKER);
		input.holdKeyFor(options -> options.keyShift, 20);
		input.holdKeyFor(options -> options.keySprint, 30);
		input.releaseKey(options -> options.keyUp);
		// Break a block, put one down, eat.
		input.lookAt(0, 60);
		input.pressKey(options -> options.keyHotbarSlots[0]);
		input.holdKeyFor(options -> options.keyAttack, 25);
		input.pressKey(options -> options.keyHotbarSlots[1]);
		input.pressKey(options -> options.keyUse);
		context.waitTicks(10);
		input.pressKey(options -> options.keyHotbarSlots[2]);
		input.holdKeyFor(options -> options.keyUse, 40);
		input.pressKey(options -> options.keyHotbarSlots[3]);
		context.waitTicks(20);
		for (String command : new String[] {"execute at @p run summon minecraft:falling_block ~2 ~8 ~4 {BlockState:{Name:\"minecraft:sand\"},Time:1}", "execute at @p run summon minecraft:arrow ~ ~6 ~6 {Motion:[0.4d,0.3d,0.2d]}",
			"scoreboard players set @p points 9", "bossbar set test:boss color blue", "team modify red displayName {\"text\":\"Crimson\"}", "execute at @p run setblock ~1 ~ ~6 minecraft:torch",
			"execute at @p run fill ~-3 ~ ~9 ~3 ~2 ~9 minecraft:oak_planks", "weather rain", "effect give @p minecraft:glowing 10"}) {
			server.runCommand(command);
			context.waitTicks(7);
		}
		input.pressKey(RecordKeys.MARKER);
		// Row a boat.
		server.runCommand("execute at @p run summon minecraft:birch_boat ~ ~1 ~-3 {Tags:[\"mine\"]}");
		context.waitTicks(10);
		server.runCommand("ride @p mount @e[tag=mine,limit=1]");
		context.waitTicks(5);
		input.holdKeyFor(options -> options.keyUp, 40);
		input.holdKeyFor(options -> options.keyLeft, 10);
		input.holdKeyFor(options -> options.keyShift, 3);
		context.waitTicks(10);
		// Fall and glide.
		server.runCommand("item replace entity @p armor.chest with minecraft:elytra");
		server.runCommand("execute at @p run tp @p ~ ~40 ~");
		context.waitTicks(8);
		input.pressKey(options -> options.keyJump);
		context.waitTicks(60);
		input.holdKeyFor(options -> options.keyShift, 5);
		while (context.computeOnClient(_ -> Recording.ticks()) < 600) context.waitTick();
	}

	/** A pause, a long way, and on again: the second half stands alone too. */
	private void pausesAndGoesOnFarAway(ClientGameTestContext context) {
		try (GameCore core = GameCore.start(context, "record-pause", "")) {
			UUID id;
			try (TestSingleplayerContext world = context.worldBuilder().create()) {
				world.getConnection().waitForChunksRender();
				prepare(context, world.getServer());
				watch(context);
				context.getInput().pressKey(RecordKeys.START);
				id = id(context);
				context.getInput().holdKeyFor(options -> options.keyUp, 50);
				context.getInput().pressKey(RecordKeys.PAUSE);
				long ticks = context.computeOnClient(_ -> Recording.ticks());
				check(context.computeOnClient(_ -> Recording.state()) == Recording.State.PAUSED && corner(context).getFirst().startsWith("Recording paused"), corner(context).toString());
				world.getServer().runCommand("tp @p 3000 -60 -2000");
				world.getServer().runCommand("team modify red displayName {\"text\":\"Meanwhile\"}");
				context.waitTicks(3);
				check(context.computeOnClient(_ -> Recording.ticks()) == ticks, "a pause has no ticks");
				// The land there is still arriving.
				context.getInput().pressKey(RecordKeys.PAUSE);
				context.waitTicks(20);
				world.getServer().runCommand("execute at @p run summon minecraft:pig ~2 ~ ~5");
				context.getInput().holdKeyFor(options -> options.keyUp, 50);
				// Somebody plays with the key.
				for (int i = 0; i < 20; i++) context.getInput().pressKey(RecordKeys.PAUSE);
				context.waitTicks(20);
				context.getInput().pressKey(RecordKeys.START);
			}
			Recorded recorded = finished(core, id);
			check(recorded.starts.size() >= 2 && recorded.steps.stream().anyMatch(step -> step.event().equals("paused")) && recorded.steps.stream().anyMatch(step -> step.event().equals("resumed")), "a second start state");
			size("pause", recorded);
			compareSummary("pause", recorded);
			compareReplay(context, "pause", recorded);
			// The second start state alone.
			context.runOnClient(game -> {
				TestPlayer player = new TestPlayer(game, recorded);
				player.begin(recorded.starts.lastKey());
				player.step();
				String difference = truths.get(player.tick() - 1).difference(player.look(), FAR);
				player.close();
				check(difference == null, "played from the second start state: " + difference);
			});
			context.waitTicks(3);
		}
	}

	private static void knowsLightThatIsOnItsWay(ClientGameTestContext context) {
		try (TestSingleplayerContext world = context.worldBuilder().setUseConsistentSettings(false).adjustSettings(settings -> settings.setSeed("20261224")).create()) {
			world.getConnection().waitForChunksRender();
			int wrong = context.computeOnClient(teseract.record.LightCheck::wrongChunks);
			check(wrong == 0, wrong + " chunks that had just arrived have a wrong light");
			LOG.info("RESULT {} light: chunks that have just arrived are lit", GRAPHICS);
			LOG.info("RESULT {} registries: {} of them are written as the game writes them, and one bad entry does not move the others", GRAPHICS, context.computeOnClient(teseract.record.RegistryCheck::compare));
		}
	}

	/** While the land of a restart point is copied, much of it changes, and then the player goes away from it. */
	private static void copiesTheLandLittleByLittle(ClientGameTestContext context) {
		try (TestSingleplayerContext world = context.worldBuilder().setUseConsistentSettings(false).adjustSettings(settings -> settings.setSeed("20261224")).create()) {
			world.getConnection().waitForChunksRender();
			var server = world.getServer();
			crowd(server, 60);
			for (String command : List.of("gamemode creative @p", "execute at @p run setblock ~2 ~1 ~2 minecraft:chest{Items:[{Slot:0b,id:\"minecraft:stone\",count:1}]}", "execute at @p run setblock ~-2 ~1 ~2 minecraft:furnace")) server.runCommand(command);
			context.waitTicks(20);
			context.runOnClient(teseract.record.PointCheck::begin);
			String[] changes = {"execute at @p run fill ~-12 ~-2 ~-12 ~12 ~-1 ~12 minecraft:glowstone", "execute at @p run fill ~-30 ~6 ~-30 ~30 ~6 ~-28 minecraft:stone", "execute at @p run fillbiome ~-40 ~ ~-40 ~-8 ~8 ~-8 minecraft:desert",
					"execute at @p run setblock ~2 ~1 ~2 minecraft:air", "execute at @p run fill ~20 ~-3 ~20 ~40 ~3 ~40 minecraft:air", "execute at @p run setblock ~50 ~20 ~50 minecraft:sea_lantern", "execute at @p run fill ~-3 ~8 ~-3 ~3 ~14 ~3 minecraft:water"};
			for (int i = 0; i < changes.length * 3; i++) {
				if (i % 3 == 0) server.runCommand(changes[i / 3]);
				context.waitTick();
				check(!context.computeOnClient(teseract.record.PointCheck::tick), "it was done before anything changed");
			}
			int changed = context.computeOnClient(teseract.record.PointCheck::changed);
			check(changed > 20, "only " + changed + " packets of the world changed");
			server.runCommand("tp @p 5000 120 5000");
			int ticks = 0;
			for (boolean done = false; !done; ticks++) {
				check(ticks < 2_000, "the land is never whole");
				context.waitTick();
				done = context.computeOnClient(teseract.record.PointCheck::tick);
			}
			String difference = context.computeOnClient(_ -> teseract.record.PointCheck.difference());
			check(difference == null, "a restart point copied over " + ticks + " ticks is not the world of its moment: " + difference);
			LOG.info("RESULT {} points: the world of a moment, copied over {} ticks while {} parts of it changed and the player left it, is the same in every byte", GRAPHICS, ticks + changes.length * 3, changed);
		}
	}

	/** Tells what Fabric tells when it gives the game the numbers of a server, or takes them back. */
	private static void otherNumbers() {
		var none = new it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap();
		net.fabricmc.fabric.api.event.registry.RegistryIdRemapCallback.event(net.minecraft.core.registries.BuiltInRegistries.ITEM).invoker().onRemap(new net.fabricmc.fabric.api.event.registry.RegistryIdRemapCallback.RemapState<>() {
			@Override
			public it.unimi.dsi.fastutil.ints.Int2IntMap getRawIdChangeMap() {
				return none;
			}

			@Override
			public net.minecraft.resources.@Nullable Identifier getIdFromOld(int number) {
				return null;
			}

			@Override
			public net.minecraft.resources.@Nullable Identifier getIdFromNew(int number) {
				return null;
			}
		});
	}

	/** How many ticks there were when the recorder let go of the world. */
	private static volatile long atTheEnd;

	/** The next time that the world goes, the server has other numbers at once, before anything else of the game can run. With {@code millis}, the last ticks can only be written so long after the world begins to go. */
	private static void othersNext(ClientGameTestContext context, int millis) {
		if (millis > 0) {
			Boom.held = true;
			context.waitTicks(3);
		}
		context.runOnClient(_ -> {
			Boom.before = () -> {
				Boom.before = null;
				atTheEnd = Recording.ticks();
				if (millis > 0) Thread.ofPlatform().daemon().start(() -> {
					StandInCore.sleep(millis);
					Boom.held = false;
				});
			};
			Boom.after = () -> {
				Boom.after = null;
				otherNumbers();
			};
		});
	}

	private static void toAnotherServer(ClientGameTestContext context, TestSingleplayerContext world) {
		world.getServer().runOnServer(running -> running.getPlayerList().getPlayers().getFirst().connection.switchToConfig());
		GameCore.until(context, "the player is between two servers", () -> context.computeOnClient(game -> game.level == null));
		check(Boom.after == null, "nobody told the recorder that the world goes");
	}

	private static void back(ClientGameTestContext context, TestSingleplayerContext world) {
		world.getServer().runOnServer(running -> {
			for (net.minecraft.network.Connection one : running.getConnection().getConnections())
				if (one.getPacketListener() instanceof net.minecraft.server.network.ServerConfigurationPacketListenerImpl between) between.returnToWorld();
		});
		GameCore.until(context, "the player is back", () -> context.computeOnClient(game -> game.level != null && game.player != null));
	}

	/** The game stands still for a moment then, and nobody may notice. */
	private static double stoodStill(ClientGameTestContext context, String when) {
		double millis = context.computeOnClient(_ -> teseract.record.PointCheck.stoodStill()) / 1e6;
		LOG.info("RESULT {} numbers: {}, the game stood still for {} ms", GRAPHICS, when, String.format(Locale.ROOT, "%.1f", millis));
		check(millis < 400, when + ": the game stood still for " + millis + " ms");
		return millis;
	}

	private static boolean saysWhy(ClientGameTestContext context) {
		return corner(context).stream().anyMatch(text -> text.contains("The server changed before everything was written"));
	}

	/** Fabric gives the game other numbers for the blocks when a proxy moves the player to another server, and when the player leaves. Nearly always all is written before that, and a short wait helps where it is not. If the computer is too slow, the recording ends and says so, and has nothing that is about other blocks. */
	private void outlivesOtherNumbers(ClientGameTestContext context) {
		try (GameCore core = GameCore.start(context, "record-numbers", "")) {
			UUID quick, moved, begun, left, slow;
			long before, last;
			try (TestSingleplayerContext world = context.worldBuilder().create()) {
				world.getConnection().waitForChunksRender();
				for (boolean others : new boolean[] {false, true}) {
					context.runOnClient(_ -> teseract.record.PointCheck.holds());
					context.runOnClient(teseract.record.PointCheck::begin);
					GameCore.until(context, "the land is copied", () -> context.computeOnClient(teseract.record.PointCheck::tick));
					check(context.computeOnClient(_ -> teseract.record.PointCheck.writes(others)) != others, "a restart point " + (others ? "was made out of two kinds of numbers" : "was not made"));
				}
				// What still waits is written before the numbers change.
				quick = begun(context);
				context.waitTicks(30);
				othersNext(context, 80);
				toAnotherServer(context, world);
				check(stoodStill(context, "to another server, 80 ms behind") > 60, "nothing had to wait");
				before = atTheEnd;
				back(context, world);
				GameCore.until(context, "it goes on", () -> context.computeOnClient(_ -> Recording.ticks()) > before + 20);
				check(quick.equals(id(context)), "the same recording goes on: " + corner(context));
				othersNext(context, 0);
				toAnotherServer(context, world);
				check(stoodStill(context, "to another server") < 60, "it waits for nothing");
				back(context, world);
				context.waitTicks(10);
				check(quick.equals(id(context)), "the same recording goes on: " + corner(context));
				context.getInput().pressKey(RecordKeys.START);

				moved = begun(context);
				context.waitTicks(20);
				Boom.ticks = 90;
				context.waitTicks(25);
				othersNext(context, 0);
				toAnotherServer(context, world);
				stoodStill(context, "to another server, with a slow computer");
				GameCore.until(context, "it has ended", () -> id(context) == null);
				check(saysWhy(context), "said: " + corner(context));
				Boom.ticks = 0;
				back(context, world);
				context.waitTicks(10);
				check(id(context) == null, "nobody asked for another one");

				// The start state after a change is written with yet other numbers. Then the ticks before it are all there is.
				begun = begun(context);
				check(!saysWhy(context), "whoever begins anew has read it: " + corner(context));
				GameCore.until(context, "some ticks that are no whole second", () -> context.computeOnClient(_ -> Recording.ticks()) % 20 == 8);
				Boom.heldWorld = true;
				othersNext(context, 0);
				toAnotherServer(context, world);
				last = atTheEnd;
				back(context, world);
				GameCore.until(context, "it goes on", () -> context.computeOnClient(_ -> Recording.ticks()) > last);
				context.runOnClient(_ -> otherNumbers());
				Boom.heldWorld = false;
				GameCore.until(context, "it has ended", () -> id(context) == null);
				check(saysWhy(context), "said: " + corner(context));

				left = begun(context);
				context.waitTicks(30);
				othersNext(context, 80);
			} finally {
				settle();
			}
			check(stoodStill(context, "out of the world, 80 ms behind") > 60, "nothing had to wait");
			long atLeaving = atTheEnd;
			try (TestSingleplayerContext world = context.worldBuilder().create()) {
				world.getConnection().waitForChunksRender();
				slow = begun(context);
				context.waitTicks(20);
				Boom.ticks = 90;
				context.waitTicks(25);
				othersNext(context, 0);
			} finally {
				settle();
			}
			stoodStill(context, "out of the world, with a slow computer");
			GameCore.until(context, "the player reads it", () -> saysWhy(context));

			Recorded all = finished(core, quick);
			check(isWhole(all) && all.starts.size() == 3 && all.starts.containsKey(before), "it is whole: " + all.steps.getLast().head() + ", " + all.starts.keySet() + ", " + all.ticks() + " ticks, " + before + " before the first change");
			Recorded gone = finished(core, left);
			check(isWhole(gone) && gone.ticks() == atLeaving, "it is whole: " + gone.steps.getLast().head() + ", " + gone.ticks() + " of " + atLeaving + " ticks");
			for (UUID one : List.of(moved, slow)) {
				Recorded recorded = finished(core, one);
				check(!recorded.steps.getLast().head().get("complete").getAsBoolean(), "what was written with two kinds of numbers counts: " + recorded.steps.getLast().head() + " of " + recorded.ticks() + " ticks");
				check(recorded.ticks() >= 20, "only " + recorded.ticks() + " ticks are left");
				LOG.info("RESULT {} numbers: with a slow computer {} ticks are left of {}", GRAPHICS, recorded.ticks(), recorded.steps.getLast().number("tick"));
			}
			Recorded first = finished(core, begun);
			check(first.starts.size() == 1 && first.ticks() == last && !first.steps.getLast().head().get("complete").getAsBoolean(), first.ticks() + " of " + last + " ticks, " + first.starts.keySet());
		}
	}

	private static boolean isWhole(Recorded one) {
		return one.steps.getLast().head().get("complete").getAsBoolean() && one.steps.getLast().number("tick") == one.ticks();
	}

	private static void settle() {
		Boom.ticks = 0;
		Boom.held = Boom.heldWorld = false;
	}

	/** Whoever records everything also gets the server that took too long to go to, and still reads why the recording before ended. */
	private static void recordsTheNextServer(ClientGameTestContext context) {
		String script = "{\"rules\": [{\"on\": \"tool_call\", \"where\": {\"tool\": \"settings_get\"}, \"do\": [{\"reply\": {\"auto_record\": true}}]}]}";
		try (GameCore core = GameCore.start(context, "record-next", script)) {
			core.await("the question for the settings", heard -> heard.is("tool_call"));
			context.waitTicks(5);
			try (TestSingleplayerContext world = context.worldBuilder().create()) {
				world.getConnection().waitForChunksRender();
				UUID first = id(context);
				check(first != null, "it began by itself");
				context.waitTicks(20);
				Boom.ticks = 90;
				context.waitTicks(25);
				othersNext(context, 0);
				toAnotherServer(context, world);
				GameCore.until(context, "it has ended", () -> !first.equals(id(context)));
				Boom.ticks = 0;
				back(context, world);
				GameCore.until(context, "the next one begins by itself", () -> id(context) != null);
				UUID next = id(context);
				check(!next.equals(first) && saysWhy(context), "said: " + corner(context));
				context.waitTicks(20);
				check(next.equals(id(context)), "it goes on");
				// It is not started again and again: the one who stops it has decided.
				context.getInput().pressKey(RecordKeys.START);
				othersNext(context, 0);
				world.getServer().runOnServer(running -> running.getPlayerList().getPlayers().getFirst().connection.switchToConfig());
				GameCore.until(context, "the player is between two servers", () -> context.computeOnClient(game -> game.level == null));
				back(context, world);
				context.waitTicks(20);
				check(id(context) == null, "once stopped, it stays so");
				check(finished(core, next).ticks() >= 20, "the next one is there");
			} finally {
				settle();
				Boom.before = Boom.after = null;
			}
			// Whoever has paused does not come back to a recording that runs.
			try (TestSingleplayerContext world = context.worldBuilder().create()) {
				world.getConnection().waitForChunksRender();
				UUID paused = id(context);
				check(paused != null, "it began by itself");
				context.waitTicks(20);
				Boom.ticks = 90;
				context.waitTicks(25);
				context.runOnClient(_ -> {
					try {
						Recording.pause(teseract.link.Actor.HUMAN);
					} catch (Recording.Refused e) {
						throw new AssertionError(e);
					}
				});
				othersNext(context, 0);
				toAnotherServer(context, world);
				GameCore.until(context, "it has ended", () -> id(context) == null);
				Boom.ticks = 0;
				back(context, world);
				context.waitTicks(20);
				check(id(context) == null && saysWhy(context), "said: " + corner(context));
				check(finished(core, paused).ticks() >= 20, "what was recorded until then is there");
			} finally {
				settle();
				Boom.before = Boom.after = null;
			}
		}
	}

	private static boolean refuses;

	/** As in the protected land around a server's spawn: the player's game puts both halves of a door there, and the server speaks only about the lower one. */
	private void seesWhatTheServerRefuses(ClientGameTestContext context) {
		net.fabricmc.fabric.api.event.player.UseBlockCallback.EVENT.register((_, level, _, _) -> refuses && !level.isClientSide() ? net.minecraft.world.InteractionResult.FAIL : net.minecraft.world.InteractionResult.PASS);
		try (GameCore core = GameCore.start(context, "record-refused", "")) {
			UUID id;
			try (TestSingleplayerContext world = context.worldBuilder().create()) {
				world.getConnection().waitForChunksRender();
				world.getServer().runCommand("item replace entity @p hotbar.5 with minecraft:oak_door 8");
				TestInput input = context.getInput();
				input.pressKey(options -> options.keyHotbarSlots[5]);
				input.lookAt(0, 50);
				context.waitTicks(10);
				refuses = true;
				watch(context);
				input.pressKey(RecordKeys.START);
				id = id(context);
				context.waitTicks(10);
				for (int i = 0; i < 3; i++) {
					input.pressKey(options -> options.keyUse);
					context.waitTicks(10);
				}
				// And with a door that nobody has answered yet when it goes on.
				for (int i = 0; i < 3; i++) {
					input.pressKey(RecordKeys.PAUSE);
					context.waitTicks(5);
					context.runOnClient(game -> {
						net.minecraft.client.KeyMapping.click(net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper.getBoundKeyOf(game.options.keyUse));
						net.minecraft.client.KeyMapping.click(net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper.getBoundKeyOf(RecordKeys.PAUSE));
					});
					context.waitTicks(15);
				}
				refuses = false;
				input.pressKey(options -> options.keyUse);
				context.waitTicks(10);
				input.pressKey(RecordKeys.START);
			} finally {
				refuses = false;
			}
			Recorded recorded = finished(core, id);
			long doors = recorded.blocks.stream().filter(one -> one.block().equals("minecraft:oak_door")).count();
			check(doors >= 8, "only " + doors + " halves of doors");
			compareSummary("refused", recorded);
			compareReplay(context, "refused", recorded);
		}
	}

	/** The recording begins when the server has not said yet who the player is, as after the way to another server, and beside a figure that it has taken off its list again. */
	private void keepsPlayersWhoAreNotListed(ClientGameTestContext context) {
		try (GameCore core = GameCore.start(context, "record-unlisted", "")) {
			UUID id;
			try (TestSingleplayerContext world = context.worldBuilder().create()) {
				world.getConnection().waitForChunksRender();
				world.getServer().runOnServer(server -> {
					var player = server.getPlayerList().getPlayers().getFirst();
					var figure = net.fabricmc.fabric.api.entity.FakePlayer.get(player.level(), new com.mojang.authlib.GameProfile(UUID.fromString("00000000-0000-4000-8000-000000000099"), "Figure"));
					player.connection.send(net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket.createPlayerInitializing(List.of(figure)));
					player.connection.send(new net.minecraft.network.protocol.game.ClientboundAddEntityPacket(9_999, figure.getUUID(), player.getX() + 2, player.getY(), player.getZ() + 4, 0, 0, net.minecraft.world.entity.EntityTypes.PLAYER, 0,
							net.minecraft.world.phys.Vec3.ZERO, 0));
					player.connection.send(new net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket(List.of(figure.getUUID(), player.getUUID())));
				});
				context.waitTicks(10);
				check(context.computeOnClient(game -> game.level.players().size() == 2 && game.getConnection().getOnlinePlayers().isEmpty()), "two players should be there, and none on the list");
				watch(context);
				context.getInput().pressKey(RecordKeys.START);
				id = id(context);
				context.waitTicks(10);
				world.getServer().runOnServer(server -> {
					var player = server.getPlayerList().getPlayers().getFirst();
					player.connection.send(net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket.createPlayerInitializing(List.of(player)));
				});
				context.getInput().holdKeyFor(options -> options.keyUp, 20);
				context.getInput().pressKey(RecordKeys.START);
			}
			compareReplay(context, "unlisted", finished(core, id));
		}
	}

	/** The mark in the corner is drawn in another way than at first, which costs less. Every pixel is the same. */
	private static void looksAsBefore(ClientGameTestContext context) {
		int scale = context.computeOnClient(game -> game.options.guiScale().get());
		GameCore.until(context, "what the last test had to say is gone", () -> corner(context).isEmpty());
		try {
			for (int one : new int[] {1, 2}) {
				context.runOnClient(game -> {
					game.options.guiScale().set(one);
					game.resizeGui();
				});
				context.setScreen(() -> new net.minecraft.client.gui.screens.Screen(net.minecraft.network.chat.Component.literal("plain")) {
					@Override
					public void extractBackground(net.minecraft.client.gui.GuiGraphicsExtractor graphics) {
						graphics.fill(0, 0, width, height, 0xFF3A6EA5);
					}
				});
				context.waitTicks(3);
				Path without = shot(context, "mark-none-" + one);
				context.runOnClient(_ -> Corner.mark("test", net.minecraft.network.chat.Component.literal("Recording 0:07"), 0xE5484D));
				context.waitTicks(3);
				Path now = shot(context, "mark-now-" + one);
				RecordParts.asBefore = true;
				context.waitTicks(3);
				Path before = shot(context, "mark-before-" + one);
				RecordParts.asBefore = false;
				context.runOnClient(_ -> Corner.unmark("test"));
				int others = others(now, before), seen = others(now, without);
				check(seen > 500, "no mark is seen: " + seen);
				check(others == 0, others + " pixels of the mark are not as before at the scale " + one);
				LOG.info("RESULT {} mark: {} pixels at the scale {}, all as before", GRAPHICS, seen, one);
			}
		} finally {
			RecordParts.asBefore = false;
			context.runOnClient(game -> {
				Corner.unmark("test");
				game.options.guiScale().set(scale);
				game.resizeGui();
			});
			context.setScreen(net.minecraft.client.gui.screens.TitleScreen::new);
		}
	}

	private static int others(Path a, Path b) {
		try {
			var one = javax.imageio.ImageIO.read(a.toFile());
			var two = javax.imageio.ImageIO.read(b.toFile());
			int count = 0;
			for (int y = 0; y < one.getHeight(); y++) for (int x = 0; x < one.getWidth(); x++) if (one.getRGB(x, y) != two.getRGB(x, y)) count++;
			return count;
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	/** Whoever rows a boat does not listen to where the server thinks it is, until in the same moment it is left. */
	private void leavesABoat(ClientGameTestContext context) {
		try (GameCore core = GameCore.start(context, "record-leaves", "")) {
			UUID id;
			try (TestSingleplayerContext world = context.worldBuilder().create()) {
				world.getConnection().waitForChunksRender();
				world.getServer().runCommand("execute at @p run summon minecraft:birch_boat ~ ~1 ~-3");
				context.waitTicks(10);
				watch(context);
				context.getInput().pressKey(RecordKeys.START);
				id = id(context);
				for (int i = 0; i < 3; i++) {
					world.getServer().runCommand("ride @p mount @e[type=minecraft:birch_boat,limit=1]");
					context.waitTicks(5);
					context.getInput().holdKeyFor(options -> options.keyUp, 15);
					world.getServer().runOnServer(server -> {
						var player = server.getPlayerList().getPlayers().getFirst();
						var boat = player.getVehicle();
						float yaw = boat.getYRot();
						boat.setYRot(yaw + 20);
						player.connection.send(net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket.of(boat));
						boat.setYRot(yaw);
						player.stopRiding();
						player.connection.send(new net.minecraft.network.protocol.game.ClientboundSetPassengersPacket(boat));
					});
					context.waitTicks(30);
				}
				context.getInput().pressKey(RecordKeys.START);
			}
			compareReplay(context, "leaves", finished(core, id));
		}
	}

	private static void keepsNoKeys(ClientGameTestContext context) {
		try (GameCore core = GameCore.start(context, "record-keys", ""); TestSingleplayerContext world = context.worldBuilder().create()) {
			world.getConnection().waitForChunksRender();
			context.getInput().pressKey(RecordKeys.START);
			UUID id = id(context);
			context.waitTicks(5);
			String key = new String(context.computeOnClient(_ -> teseract.record.KeyCheck.somebodyJoins()), java.nio.charset.StandardCharsets.ISO_8859_1);
			context.waitTicks(5);
			context.getInput().pressKey(RecordKeys.START);
			Recorded recorded = finished(core, id);
			check(recorded.steps.stream().anyMatch(step -> contains(step.body(), "Visitor")), "the visitor is not in the recording");
			check(recorded.steps.stream().noneMatch(step -> contains(step.body(), key)), "the key of the chat is in the recording");
			LOG.info("RESULT {} keys: a visitor is recorded without the key of the chat", GRAPHICS);
		}
	}

	/** Errors, not exceptions, as other mods and a full memory cause them. The game goes on; the recording goes on or ends at once and says so. */
	private static void survivesMistakes(ClientGameTestContext context) {
		try (GameCore core = GameCore.start(context, "record-mistakes", ""); TestSingleplayerContext world = context.worldBuilder().create()) {
			world.getConnection().waitForChunksRender();
			Boom.packetClass = net.minecraft.network.protocol.game.ClientboundSwingAnimationPacket.class;
			UUID id = begun(context);
			Boom.packet = new StackOverflowError("a test: one packet");
			context.getInput().pressKey(options -> options.keyAttack);
			context.waitTicks(25);
			check(Boom.packet == null && id.equals(id(context)), "one packet of another mod does not end a recording");
			Boom.packet = new NoSuchMethodError("a test: one packet of a bundle");
			context.runOnClient(game -> teseract.record.KeyCheck.bundle(game.player));
			context.waitTicks(5);
			context.getInput().pressKey(RecordKeys.START);
			Recorded whole = finished(core, id);
			check(whole.steps.getLast().head().get("complete").getAsBoolean(), "it is whole");
			check(Boom.packet == null && whole.steps.stream().anyMatch(step -> contains(step.body(), "InABundle")), "the rest of the bundle is lost");
			Boom.chunk = new NoSuchMethodError("a test: one chunk");
			id = begun(context);
			context.waitTicks(10);
			check(Boom.chunk == null && id.equals(id(context)), "one chunk of another mod does not end a recording");
			context.getInput().pressKey(RecordKeys.START);
			teseract.record.StartState.read(finished(core, id).starts.firstEntry().getValue());
			// A restart point is only good if it is whole.
			teseract.record.PointCheck.every(60);
			id = begun(context);
			context.waitTicks(30);
			Boom.chunk = new NoSuchMethodError("a test: one chunk of a restart point");
			context.waitTicks(200);
			check(Boom.chunk == null && id.equals(id(context)), "a restart point that breaks does not end a recording");
			context.getInput().pressKey(RecordKeys.START);
			List<Long> points = finished(core, id).steps.stream().filter(step -> step.event().equals("restart_point")).map(step -> step.number("tick")).toList();
			check(points.size() >= 2 && points.getFirst() == 120, "the first one is left out, the others are there: " + points);
			// What fails beside a restart point is not missing in it.
			teseract.record.PointCheck.breaks = true;
			id = begun(context);
			context.waitTicks(150);
			context.getInput().pressKey(RecordKeys.START);
			points = finished(core, id).steps.stream().filter(step -> step.event().equals("restart_point")).map(step -> step.number("tick")).toList();
			check(!points.isEmpty() && points.getFirst() == 60, "a creature that fails in every tick leaves no restart points: " + points);
			teseract.record.PointCheck.breaks = false;
			missesWhatTheRecordingMisses(context, core, world);
			teseract.record.PointCheck.every(0);
			Boom.tick = new NoSuchMethodError("a test: a tick");
			ends(context, core, begun(context), "Something unexpected went wrong");
			Boom.world = new OutOfMemoryError("a test: the world");
			ends(context, core, begun(context), "ran out of memory");
			LOG.info("RESULT {} mistakes: the game goes on, and recordings end at once and say so", GRAPHICS);
		} finally {
			teseract.record.PointCheck.every(0);
			teseract.record.PointCheck.breaks = false;
			Boom.creature = null;
			Boom.block = null;
			Boom.world = Boom.tick = Boom.chunk = Boom.packet = null;
		}
	}

	/** A creature and a sign of another mod that can never be copied. Who plays the recording does not see them either, until the server tells of them again. */
	private static void missesWhatTheRecordingMisses(ClientGameTestContext context, GameCore core, TestSingleplayerContext world) {
		var server = world.getServer();
		for (String command : List.of("execute at @p run summon minecraft:pig ~3 ~ ~3 {NoAI:1b}", "execute at @p run setblock ~4 ~ ~2 minecraft:oak_sign{front_text:{messages:[\"hello\",\"\",\"\",\"\"]}}")) server.runCommand(command);
		context.waitTicks(20);
		Boom.creature = net.minecraft.world.entity.EntityTypes.PIG;
		Boom.block = net.minecraft.world.level.block.entity.BlockEntityTypes.SIGN;
		// Each of these comes as a packet and is in the recording from then on.
		for (String command : List.of("execute at @p run summon minecraft:pig ~5 ~ ~3 {NoAI:1b}", "execute at @p run data merge block ~4 ~ ~2 {front_text:{messages:[\"bye\",\"\",\"\",\"\"]}}")) {
			UUID id = begun(context);
			context.waitTicks(130);
			server.runCommand(command);
			context.waitTicks(130);
			context.getInput().pressKey(RecordKeys.START);
			List<Long> points = finished(core, id).steps.stream().filter(step -> step.event().equals("restart_point")).map(step -> step.number("tick")).toList();
			check(points.stream().filter(tick -> tick <= 130).count() == 2, "a recording without a pig and a text has restart points without them: " + points);
			check(points.stream().noneMatch(tick -> tick > 135), "a restart point is without what the recording has: " + points);
			LOG.info("RESULT {} mistakes: restart points at {}, and none after the server told of what cannot be copied", GRAPHICS, points);
		}
		Boom.creature = null;
		Boom.block = null;
	}

	/** The last world is still being written, so nothing can be recorded yet, neither after a pause nor in another recording. */
	private void saysThatItIsNotReady(ClientGameTestContext context) {
		try (GameCore core = GameCore.start(context, "record-slow", ""); TestSingleplayerContext world = context.worldBuilder().create()) {
			world.getConnection().waitForChunksRender();
			Boom.slow = true;
			UUID first = begun(context);
			check(corner(context).getFirst().startsWith("Recording 0:0"), "the first one runs: " + corner(context));
			context.getInput().pressKey(RecordKeys.PAUSE);
			context.getInput().pressKey(RecordKeys.PAUSE);
			waits(context, "after a pause");
			context.getInput().pressKey(RecordKeys.START);
			UUID second = begun(context);
			waits(context, "in the next recording");
			Boom.slow = false;
			GameCore.until(context, "it records", () -> context.computeOnClient(_ -> Recording.ticks()) > 5);
			check(second.equals(id(context)) && corner(context).stream().anyMatch(text -> text.startsWith("Recording 0:0")) && corner(context).stream().noneMatch(text -> text.contains("not recording yet")), "said: " + corner(context));
			context.getInput().pressKey(RecordKeys.START);
			check(finished(core, first).starts.size() == 1 && finished(core, second).starts.size() == 1, "each has the worlds it needs");
			LOG.info("RESULT {} slow: while the last world is written, the corner says that nothing is recorded yet", GRAPHICS);
		} finally {
			Boom.slow = false;
		}
	}

	private static void waits(ClientGameTestContext context, String when) {
		long ticks = context.computeOnClient(_ -> Recording.ticks());
		context.waitTicks(10);
		check(context.computeOnClient(_ -> Recording.ticks()) == ticks, when + ": a second world was copied");
		check(corner(context).getFirst().contains("not recording yet"), when + ": " + corner(context));
	}

	private static void saysThatTheDiskIsFull(ClientGameTestContext context) {
		try (GameCore core = GameCore.start(context, "record-disk", ""); TestSingleplayerContext world = context.worldBuilder().create()) {
			world.getConnection().waitForChunksRender();
			core.until("the notes of the test before are gone", () -> corner(context).isEmpty());
			UUID id = begun(context);
			String about = "\"recording_id\": \"" + id + "\"", problem = "{\"type\": \"recording_problem\", " + about + ", \"problem\": {\"error\": \"disk_full\", \"message\": \"No room.\", \"hint\": \"Free some.\"}}";
			core.core.send(problem);
			core.until("the player reads it", () -> corner(context).contains("The disk is full, so the recording cannot be saved now."));
			check(id.equals(id(context)), "it goes on");
			shot(context, "record-disk");
			core.core.send("{\"type\": \"recording_problem\", " + about + "}");
			core.until("it is over", () -> corner(context).stream().noneMatch(text -> text.contains("disk")));
			core.core.send(problem);
			core.until("the player reads it again", () -> corner(context).stream().anyMatch(text -> text.contains("disk")));
			context.getInput().pressKey(RecordKeys.START);
			check(corner(context).stream().anyMatch(text -> text.contains("not saved yet")) && corner(context).stream().noneMatch(text -> text.startsWith("Recording finished")), "said: " + corner(context));
			// Another one cannot even begin. The first one still waits for room.
			UUID other = begun(context);
			String aboutOther = "\"recording_id\": \"" + other + "\"";
			core.core.send(problem.replace(id.toString(), other.toString()));
			core.core.send("{\"type\": \"recording_ended\", " + aboutOther + ", \"state\": \"recovered\"}");
			core.until("the other one is over", () -> id(context) == null);
			context.waitTicks(3);
			check(corner(context).stream().anyMatch(text -> text.contains("leave the game open")), "the first one is forgotten: " + corner(context));
			core.core.send("{\"type\": \"recording_problem\", " + about + "}");
			core.until("both are over", () -> corner(context).stream().noneMatch(text -> text.contains("leave the game open")));
			LOG.info("RESULT {} disk: the player reads at once that the disk is full, and not that the recording is finished", GRAPHICS);
		}
	}

	/** Another mod has changed the game so that one of our mixins finds nothing. The game starts and says why it does not record. */
	private static void isOffBesideAModInTheWay(ClientGameTestContext context) {
		try (GameCore core = GameCore.start(context, "record-misfit", "")) {
			JsonObject profile = core.await("how this game was started", heard -> heard.is("launch_profile")).head().getAsJsonObject("profile");
			for (String which : List.of("misfit", "misfit-late")) {
				try (WorkerProcess game = WorkerProcess.ofUser(profile, WorkerTest.development(), core.core.data, core.core.data.resolveSibling("second-" + which), which)) {
					GameCore.until(context, "the other game has ended", GameCore.WITH_ITS_START, () -> !game.process.isAlive());
					check(game.log().contains("RESULT misfit: OTHER_MOD: Another mod changes the same part of the game"), which + " said:\n" + game.end());
					check(game.process.exitValue() == 0, which + " did not end by itself:\n" + game.end());
					LOG.info("RESULT {} {}: beside a mod in its way the game runs and only recording is off", GRAPHICS, which);
				} catch (IOException e) {
					throw new AssertionError(e);
				}
			}
		}
	}

	private static UUID begun(ClientGameTestContext context) {
		UUID id = context.computeOnClient(_ -> {
			try {
				return Recording.start(null, teseract.link.Actor.HUMAN).recordingId();
			} catch (Recording.Refused e) {
				throw new AssertionError(e);
			}
		});
		context.waitTicks(5);
		return id;
	}

	private static void ends(ClientGameTestContext context, GameCore core, UUID id, String text) {
		context.waitTicks(40);
		check(context.computeOnClient(game -> game.level != null), "the player was thrown out of the world");
		check(id(context) == null, "two seconds later it still seems to record");
		check(corner(context).stream().anyMatch(one -> one.contains(text)), "said: " + corner(context));
		core.await("the end", heard -> heard.is("recording") && heard.head().get("recording_id").getAsString().equals(id.toString()) && heard.head().get("event").getAsString().equals("stopped")
				&& !heard.head().get("complete").getAsBoolean());
	}

	/** Into the nether, a death there, and back. */
	private void followsIntoOtherDimensions(ClientGameTestContext context) {
		try (GameCore core = GameCore.start(context, "record-dimension", "")) {
			UUID id;
			try (TestSingleplayerContext world = context.worldBuilder().create()) {
				world.getConnection().waitForChunksRender();
				prepare(context, world.getServer());
				world.getServer().runCommand("gamerule immediate_respawn true");
				watch(context);
				context.getInput().pressKey(RecordKeys.START);
				id = id(context);
				context.waitTicks(20);
				world.getServer().runCommand("execute in minecraft:the_nether run tp @p 0 100 0");
				world.getServer().runCommand("execute in minecraft:the_nether run fill -2 98 -2 2 98 2 minecraft:stone");
				context.waitTicks(60);
				context.getInput().pressKey(options -> options.keyHotbarSlots[1]);
				context.waitTicks(20);
				world.getServer().runCommand("execute in minecraft:overworld run tp @p 20 -60 20");
				context.waitTicks(50);
				world.getServer().runCommand("kill @p");
				context.waitTicks(60);
				context.getInput().pressKey(RecordKeys.START);
			}
			Recorded recorded = finished(core, id);
			List<String> labels = recorded.steps.stream().filter(step -> step.event().equals("marker")).map(step -> step.head().getAsJsonObject("marker").get("label").getAsString()).toList();
			check(labels.equals(List.of("Nether", "Overworld")), "markers " + labels);
			for (Recorded.Step step : recorded.steps) {
				if (!step.event().equals("marker")) continue;
				long at = step.head().getAsJsonObject("marker").get("tick").getAsLong();
				check(!recorded.rows.get(at).dimension().equals(recorded.rows.get(at - 1).dimension()), "the marker is not at the change");
			}
			size("dimension", recorded);
			compareSummary("dimension", recorded);
			compareReplay(context, "dimension", recorded);
		}
	}

	/** Many creatures on real land with its own, and a core that dies twice. */
	private void goesOnWhileTheCoreIsKilled(ClientGameTestContext context) {
		try (GameCore core = GameCore.start(context, "record-crowd", "{\"ack_every\": 5}")) {
			UUID id;
			try (TestSingleplayerContext world = context.worldBuilder().setUseConsistentSettings(false).adjustSettings(settings -> settings.setSeed("20261224")).create()) {
				world.getConnection().waitForChunksRender();
				crowd(world.getServer(), 200);
				context.waitTicks(20);
				LOG.info("RESULT {} crowd: inner states: {}", GRAPHICS, context.computeOnClient(teseract.record.InsidesCheck::added));
				LOG.info("RESULT {} crowd: inner states: {}", GRAPHICS, context.computeOnClient(teseract.record.InsidesCheck::cost));
				LOG.info("RESULT {} crowd: {} chunks of real land are written as the game writes them", GRAPHICS, context.computeOnClient(game -> teseract.record.ChunkCheck.compare(game, 6)));
				watch(context);
				context.getInput().pressKey(RecordKeys.START);
				id = id(context);
				context.getInput().holdKey(options -> options.keyUp);
				for (int i = 0; i < 300; i++) {
					if (i % 20 == 0) context.getInput().pressKey(options -> options.keyJump);
					context.waitTick();
					if (i == 80 || i == 200) core.kill();
				}
				context.getInput().releaseKey(options -> options.keyUp);
				cost(context, "crowd");
				context.getInput().pressKey(RecordKeys.START);
				check(corner(context).stream().noneMatch(text -> text.contains("ended early") || text.contains("could not")), corner(context).toString());
			}
			Recorded recorded = finished(core, id);
			check(recorded.ticks() >= 300 && recorded.steps.getLast().head().get("complete").getAsBoolean(), "nothing is missing: " + recorded.ticks());
			size("crowd", recorded);
			compareSummary("crowd", recorded);
			compareReplay(context, "crowd", recorded);
		}
	}

	static void crowd(TestServerContext server, int count) {
		server.runCommand("effect give @p minecraft:resistance infinite 5 true");
		String[] kinds = {"cow", "sheep", "pig", "chicken", "villager", "zombie", "item"};
		for (int i = 0; i < count; i++) {
			String kind = kinds[i % kinds.length], more = kind.equals("item") ? " {Item:{id:\"minecraft:diamond\",count:3}}" : kind.equals("zombie") ? " {equipment:{head:{id:\"minecraft:iron_helmet\"}}}" : "";
			server.runCommand("execute at @p run summon minecraft:" + kind + " ~" + (i % 20 - 10) + " ~1 ~" + (i / 20 * 2 + 4) + more);
		}
	}

	private static JsonObject ask(GameCore core, String action, String more) {
		return core.ask("{\"type\": \"recording_control\", \"action\": \"" + action + "\", \"by\": \"ai:claude-code\"" + more + "}");
	}

	private static void doesWhatAnAiAsks(ClientGameTestContext context) {
		try (GameCore core = GameCore.start(context, "record-ai", ""); TestSingleplayerContext world = context.worldBuilder().create()) {
			world.getConnection().waitForChunksRender();
			core.until("the core knows the world", () -> core.core.count(heard -> heard.is("game_state") && heard.head().get("place").getAsString().equals("world")) > 0);
			JsonObject started = ask(core, "start", ", \"name\": \"Test\"").getAsJsonObject("result");
			String id = started.get("recording_id").getAsString();
			check(started.get("tick").getAsLong() == 0 && id.equals(String.valueOf(id(context))), started.toString());
			check(corner(context).contains("AI(claude-code) started recording"), corner(context).toString());
			shot(context, "record-ai");
			JsonObject again = ask(core, "start", "").getAsJsonObject("error");
			check(again.get("error").getAsString().equals("recording_active") && again.get("detail").getAsString().equals("Test"), again.toString());
			context.waitTicks(30);
			JsonObject marker = ask(core, "marker", ", \"label\": \"here\", \"color\": \"#00ff00\"").getAsJsonObject("result");
			check(marker.has("marker_id") && marker.get("tick").getAsLong() >= 25, marker.toString());
			long paused = ask(core, "pause", "").getAsJsonObject("result").get("tick").getAsLong();
			context.waitTicks(20);
			check(ask(core, "pause", "").getAsJsonObject("result").get("tick").getAsLong() == paused, "a second pause changes nothing");
			check(ask(core, "resume", "").getAsJsonObject("result").get("tick").getAsLong() == paused, "it goes on where it was");
			context.waitTicks(20);
			check(ask(core, "stop", "").getAsJsonObject("result").get("tick").getAsLong() > paused, "it went on");
			check(ask(core, "stop", "").getAsJsonObject("error").get("error").getAsString().equals("not_recording"), "nothing to stop");
			Recorded recorded = finished(core, UUID.fromString(id));
			List<String> events = recorded.steps.stream().map(Recorded.Step::event).filter(event -> !List.of("packets", "own_actions", "summary").contains(event)).toList();
			check(events.equals(List.of("started", "start_state", "marker", "paused", "resumed", "start_state", "stopped")), events.toString());
			check(recorded.steps.stream().filter(step -> step.head().has("by")).allMatch(step -> step.head().get("by").getAsString().equals("ai:claude-code")), "by whom");
			String other = ask(core, "start", "").getAsJsonObject("result").get("recording_id").getAsString();
			context.waitTicks(10);
			check(ask(core, "cancel", "").has("result"), "cancelled at once, nobody is asked");
			check(finished(core, UUID.fromString(other)).steps.getLast().event().equals("cancelled"), "cancelled");
			// A replay is open.
			context.runOnClient(_ -> teseract.core.Core.play().opened(UUID.randomUUID(), null));
			check(ask(core, "start", "").getAsJsonObject("error").get("error").getAsString().equals("client_busy"), "a replay is open");
			context.getInput().pressKey(RecordKeys.START);
			check(corner(context).stream().anyMatch(text -> text.startsWith("You cannot record while you watch")), corner(context).toString());
			context.runOnClient(_ -> teseract.core.Core.play().opened(null, null));
		}
	}

	private static void hasButtonsAndNoMarkInPictures(ClientGameTestContext context) {
		try (GameCore core = GameCore.start(context, "record-buttons", ""); TestSingleplayerContext world = context.worldBuilder().create()) {
			world.getConnection().waitForChunksRender();
			for (String language : List.of("ko_kr", "en_us")) {
				context.runOnClient(game -> {
					game.getLanguageManager().setSelected(language);
					game.options.languageCode = language;
					game.reloadResourcePacks();
				});
				GameCore.until(context, "the language", () -> context.computeOnClient(game -> game.gui.overlay() == null));
				menu(context);
				fits(context, "not recording");
				shot(context, "record-menu-" + language);
				large(context, "record-menu-large-" + language);
				begin(context);
				check(context.computeOnClient(game -> game.gui.screen()) == null, "back in the game");
				context.waitTicks(20);
				menu(context);
				context.waitTicks(10);
				long ticks = context.computeOnClient(_ -> Recording.ticks());
				context.waitTicks(10);
				check(context.computeOnClient(_ -> Recording.ticks()) == ticks, "while the world stands still, so does the recording");
				fits(context, "recording");
				shot(context, "record-menu-running-" + language);
				large(context, "record-menu-running-large-" + language);
				context.clickScreenButton("teseract.record.button.marker");
				context.clickScreenButton("teseract.record.button.pause");
				context.clickScreenButton("teseract.record.button.resume");
				context.waitTicks(20);
				check(context.computeOnClient(_ -> Recording.ticks()) > ticks, "it goes on");
				menu(context);
				context.clickScreenButton("teseract.record.button.cancel");
				context.waitForScreen(ConfirmScreen.class);
				shot(context, "record-ask-" + language);
				context.clickScreenButton("teseract.record.ask_cancel.no");
				check(id(context) != null, "it was not cancelled");
				if (language.equals("ko_kr")) stop(context);
				else {
					context.clickScreenButton("teseract.record.button.cancel");
					context.waitForScreen(ConfirmScreen.class);
					context.clickScreenButton("teseract.record.ask_cancel.yes");
				}
				check(id(context) == null, "it is over");
				context.runOnClient(game -> game.gui.setScreen(null));
			}
			UUID last = UUID.fromString(core.core.heard("recording").getLast().head().get("recording_id").getAsString());
			check(finished(core, last).steps.getLast().event().equals("cancelled"), "cancelled");
			picture(context);
			// While the question is open, an AI ends this recording and begins another one, which nobody was asked about.
			context.getInput().pressKey(RecordKeys.START);
			UUID asked = id(context);
			menu(context);
			context.clickScreenButton("teseract.record.button.cancel");
			context.waitForScreen(ConfirmScreen.class);
			check(ask(core, "stop", "").has("result"), "the AI stops it");
			UUID other = UUID.fromString(ask(core, "start", "").getAsJsonObject("result").get("recording_id").getAsString());
			context.clickScreenButton("teseract.record.ask_cancel.yes");
			context.waitTicks(3);
			check(!asked.equals(other) && other.equals(id(context)), "the new recording was cancelled");
			context.runOnClient(game -> game.gui.setScreen(null));
			check(ask(core, "stop", "").has("result"), "it can still be stopped");
		}
	}

	/** These two say more than a word: a dot, and how long it has been. */
	private static void stop(ClientGameTestContext context) {
		click(context, "teseract.record.button.stop.time", "0:0");
	}

	private static void begin(ClientGameTestContext context) {
		click(context, "teseract.record.button.start", "");
	}

	private static void click(ClientGameTestContext context, String text, String with) {
		context.waitTick();
		int[] at = context.computeOnClient(game -> {
			String wanted = net.minecraft.network.chat.Component.translatable(text, with).getString().replace(")", "");
			for (net.minecraft.client.gui.components.events.GuiEventListener one : java.util.Objects.requireNonNull(game.gui.screen()).children()) {
				if (one instanceof net.minecraft.client.gui.components.Button button && button.getMessage().getString().contains(wanted)) {
					double scale = game.getWindow().getGuiScale();
					return new int[] {(int) ((button.getX() + button.getWidth() / 2) * scale), (int) ((button.getY() + button.getHeight() / 2) * scale)};
				}
			}
			throw new AssertionError("no button for " + wanted);
		});
		context.getInput().setCursorPos(at[0], at[1]);
		context.waitTick();
		context.getInput().pressMouse(1);
		context.waitTick();
	}

	/** The same menu in a large window. The usual one is the smallest that the game begins with, at its largest scale. */
	private static void large(ClientGameTestContext context, String name) {
		int[] size = context.computeOnClient(game -> new int[] {game.getWindow().getWidth(), game.getWindow().getHeight()});
		context.getInput().resizeWindow(1920, 1080);
		context.waitTicks(3);
		fits(context, name);
		shot(context, name);
		context.getInput().resizeWindow(size[0], size[1]);
		context.waitTicks(3);
	}

	/** Nothing of ours lies on anything else, and all of it is on the screen. */
	private static void fits(ClientGameTestContext context, String what) {
		context.runOnClient(game -> {
			var screen = java.util.Objects.requireNonNull(game.gui.screen());
			List<net.minecraft.client.gui.components.AbstractWidget> all = net.fabricmc.fabric.api.client.screen.v1.Screens.getWidgets(screen);
			for (int i = 0; i < all.size(); i++) for (int j = 0; j < i; j++) {
				var a = all.get(i);
				var b = all.get(j);
				check(a.getX() >= b.getX() + b.getWidth() || b.getX() >= a.getX() + a.getWidth() || a.getY() >= b.getY() + b.getHeight() || b.getY() >= a.getY() + a.getHeight(), what + ": " + a.getMessage().getString() + " lies on " + b.getMessage().getString());
				check(a.getX() >= 0 && a.getY() >= 0 && a.getX() + a.getWidth() <= screen.width && a.getY() + a.getHeight() <= screen.height, what + ": " + a.getMessage().getString() + " is not on the screen");
			}
		});
	}

	private static void menu(ClientGameTestContext context) {
		context.setScreen(() -> new PauseScreen(true));
		context.waitForScreen(PauseScreen.class);
	}

	/** The mark is on the screen but not on a picture the player takes. */
	private static void picture(ClientGameTestContext context) {
		context.getInput().pressKey(RecordKeys.START);
		context.waitTicks(3);
		check(red(shot(context, "record-mark")) >= 20, "the mark is on the screen");
		Path folder = context.computeOnClient(game -> game.gameDirectory.toPath().resolve("screenshots"));
		List<Path> before = pictures(folder);
		context.getInput().pressKey(options -> options.keyScreenshot);
		GameCore.until(context, "the picture", () -> pictures(folder).size() > before.size());
		context.waitTicks(20);
		Path taken = pictures(folder).stream().filter(one -> !before.contains(one)).findFirst().orElseThrow();
		check(red(taken) == 0, "the mark is on " + taken);
		check(red(shot(context, "record-mark-again")) >= 20, "the mark is on the screen again");
		context.getInput().pressKey(RecordKeys.START);
		context.waitTicks(2);
	}

	/** The ones that F2 makes begin with the date. */
	private static List<Path> pictures(Path folder) {
		if (!Files.isDirectory(folder)) return List.of();
		try (var all = Files.list(folder)) {
			return all.filter(one -> one.getFileName().toString().startsWith("20")).toList();
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	private static int red(Path picture) {
		for (int tries = 0;; tries++) {
			try {
				BufferedImage image = ImageIO.read(picture.toFile());
				if (image == null) throw new IOException("half a picture");
				int count = 0;
				for (int y = 0; y < 60; y++) for (int x = 0; x < 60; x++) if ((image.getRGB(x, y) & 0xFFFFFF) == 0xE5484D) count++;
				return count;
			} catch (IOException e) {
				if (tries == 50) throw new AssertionError(e);
				StandInCore.sleep(100);
			}
		}
	}

	private static void recordsByItself(ClientGameTestContext context) {
		String script = "{\"rules\": [{\"on\": \"tool_call\", \"where\": {\"tool\": \"settings_get\"}, \"do\": [{\"reply\": {\"auto_record\": true, \"marker_on_dimension_change\": false}}]}]}";
		try (GameCore core = GameCore.start(context, "record-auto", script)) {
			core.await("the question for the settings", heard -> heard.is("tool_call"));
			context.waitTicks(5);
			UUID first;
			try (TestSingleplayerContext world = context.worldBuilder().create()) {
				first = id(context);
				check(first != null, "it began by itself");
				world.getConnection().waitForChunksRender();
				world.getServer().runCommand("execute in minecraft:the_nether run tp @p 0 100 0");
				context.waitTicks(40);
			}
			check(id(context) == null, "leaving the world ends it");
			Recorded recorded = finished(core, first);
			check(recorded.steps.getLast().head().get("complete").getAsBoolean() && recorded.ticks() > 40, "it is whole");
			check(recorded.steps.stream().noneMatch(step -> step.event().equals("marker")), "no markers were wanted");
			try (TestSingleplayerContext world = context.worldBuilder().create()) {
				world.getConnection().waitForChunksRender();
				check(id(context) != null && !id(context).equals(first), "again");
				context.getInput().pressKey(RecordKeys.START);
				context.waitTicks(20);
				check(id(context) == null, "once stopped, it stays so in this world");
			}
		}
	}

	/** A pack that is in use at the start, and one that comes later. */
	private static void keepsServerPacks(ClientGameTestContext context) {
		try (GameCore core = GameCore.start(context, "record-pack", ""); TestSingleplayerContext world = context.worldBuilder().create()) {
			world.getConnection().waitForChunksRender();
			Path one = pack(core.core.out, "one"), two = pack(core.core.out, "two");
			UUID a = UUID.randomUUID();
			context.runOnClient(game -> {
				game.getDownloadedPackSource().allowServerPacks();
				game.getDownloadedPackSource().pushLocalPack(a, one);
			});
			GameCore.until(context, "the first pack", () -> context.computeOnClient(game -> game.gui.overlay() == null && inUse(game) == 1));
			context.getInput().pressKey(RecordKeys.START);
			UUID id = id(context);
			context.waitTicks(10);
			context.runOnClient(game -> game.getDownloadedPackSource().pushLocalPack(UUID.randomUUID(), two));
			GameCore.until(context, "the second pack", () -> context.computeOnClient(game -> game.gui.overlay() == null && inUse(game) == 2));
			context.waitTicks(10);
			context.runOnClient(game -> game.getDownloadedPackSource().popPack(a));
			GameCore.until(context, "only the second", () -> context.computeOnClient(game -> game.gui.overlay() == null && inUse(game) == 1));
			context.waitTicks(10);
			context.getInput().pressKey(RecordKeys.START);
			Recorded recorded = finished(core, id);
			String first = sha256(one), second = sha256(two);
			check(teseract.record.StartState.read(recorded.starts.firstEntry().getValue()).packs().equals(List.of(first)), "the pack at the start");
			List<List<String>> later = recorded.own.entrySet().stream().sorted(Map.Entry.comparingByKey()).flatMap(tick -> tick.getValue().stream()).filter(own -> own.kind() == teseract.record.Bodies.PACKS)
					.map(own -> teseract.record.Bodies.readPacks(own.bytes())).toList();
			check(later.equals(List.of(List.of(first, second), List.of(second))), "the packs later: " + later);
			core.await("the offer of the first", heard -> heard.is("pack_offer") && heard.head().get("sha256").getAsString().equals(first));
			core.await("the offer of the second", heard -> heard.is("pack_offer") && heard.head().get("sha256").getAsString().equals(second));
		}
	}

	private static int inUse(Minecraft game) {
		return ((teseract.record.PacksInUse) game.getDownloadedPackSource()).teseract$inUse().size();
	}

	static Path pack(Path folder, String name) {
		Path file = folder.resolve(name + ".zip");
		try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
			zip.putNextEntry(new ZipEntry("pack.mcmeta"));
			int format = net.minecraft.SharedConstants.getCurrentVersion().packVersion(net.minecraft.server.packs.PackType.CLIENT_RESOURCES).major();
			zip.write(("{\"pack\": {\"description\": \"" + name + "\", \"min_format\": " + format + ", \"max_format\": " + format + "}}").getBytes(java.nio.charset.StandardCharsets.UTF_8));
			zip.closeEntry();
			return file;
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	private static String sha256(Path file) {
		try {
			return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
		} catch (IOException | java.security.NoSuchAlgorithmException e) {
			throw new AssertionError(e);
		}
	}

	/** A real server with a real connection, on this computer only, and thirty seconds on it. Then it throws the player out. */
	private void recordsOnAServer(ClientGameTestContext context) {
		if (!Boolean.getBoolean("teseract.test.eula")) {
			LOG.warn("RESULT {} server: NOT CHECKED, nobody has agreed to the Minecraft EULA for this computer (see build.gradle)", GRAPHICS);
			return;
		}
		Properties settings = new Properties();
		// Nobody else can reach it. It knows no accounts.
		settings.setProperty("server-ip", "127.0.0.1");
		settings.setProperty("server-port", Integer.toString(freePort()));
		settings.setProperty("online-mode", "false");
		settings.setProperty("spawn-protection", "0");
		settings.setProperty("view-distance", "8");
		try (GameCore core = GameCore.start(context, "record-server", ""); TestDedicatedServerContext server = context.worldBuilder().createServer(settings)) {
			TestDedicatedServerConnection connection = server.connect();
			connection.waitForChunksRender();
			prepare(context, server);
			watch(context);
			context.getInput().pressKey(RecordKeys.START);
			UUID id = id(context);
			live(context, server, connection);
			cost(context, "server");
			// As networks of servers do it when a player goes from one server to the next: everything is new, but nobody left.
			long before = context.computeOnClient(_ -> Recording.ticks());
			server.runOnServer(running -> running.getPlayerList().getPlayers().getFirst().connection.switchToConfig());
			GameCore.until(context, "the player is between two servers", () -> context.computeOnClient(game -> game.level == null));
			server.runOnServer(running -> {
				for (net.minecraft.network.Connection one : running.getConnection().getConnections())
					if (one.getPacketListener() instanceof net.minecraft.server.network.ServerConfigurationPacketListenerImpl between) between.returnToWorld();
			});
			GameCore.until(context, "the player is back", () -> context.computeOnClient(_ -> Recording.ticks()) > before + 40);
			check(id.equals(id(context)), "the same recording goes on");
			server.runCommand("kick @p test");
			GameCore.until(context, "the player is out", () -> context.computeOnClient(game -> game.level == null));
			check(id(context) == null, "being thrown out ends it");
			context.setScreen(net.minecraft.client.gui.screens.TitleScreen::new);
			Recorded recorded = finished(core, id);
			JsonObject started = recorded.steps.getFirst().head();
			check(started.get("world_kind").getAsString().equals("multiplayer") && started.get("server_address").getAsString().startsWith("localhost"), started.toString());
			check(recorded.steps.getLast().head().get("complete").getAsBoolean() && recorded.ticks() >= 600, recorded.ticks() + " ticks");
			check(recorded.starts.size() == 2 && recorded.steps.stream().noneMatch(step -> step.event().equals("paused")), "a second start state after the change of servers");
			String secret = context.computeOnClient(game -> game.getUser().getAccessToken());
			check(secret.length() > 3 && recorded.steps.stream().noneMatch(step -> contains(step.body(), secret) || step.head().toString().contains(secret)), "login data in the recording");
			size("server", recorded);
			compareSummary("server", recorded);
			compareReplay(context, "server", recorded);
		}
	}

	private static boolean contains(byte[] all, String text) {
		return new String(all, java.nio.charset.StandardCharsets.ISO_8859_1).contains(text);
	}

	static int freePort() {
		try (java.net.ServerSocket socket = new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
			return socket.getLocalPort();
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	/** Another game records and is killed, one breaks down, one is closed. What they had sent is there. */
	private static void livesOnAfterTheGame(ClientGameTestContext context) {
		try (GameCore core = GameCore.start(context, "record-killed", "{\"reconnect_wait_seconds\": 2}")) {
			JsonObject profile = core.await("how this game was started", heard -> heard.is("launch_profile")).head().getAsJsonObject("profile");
			for (String end : List.of("killed", "crash", "quit")) {
				if (!end.equals("quit") && !Only.mayEndByForce("record: a game that is " + end)) continue;
				try (WorkerProcess game = WorkerProcess.ofUser(profile, WorkerTest.development(), core.core.data, core.core.data.resolveSibling("second-" + end), end)) {
					StandInCore.Heard start = await(core, game, "the other game records", GameCore.WITH_ITS_START, heard -> heard.is("recording") && heard.head().get("event").getAsString().equals("started") && !seen.contains(id(heard)));
					UUID id = UUID.fromString(id(start));
					seen.add(id.toString());
					await(core, game, "a while of it", 60, heard -> heard.is("recording") && id(heard).equals(id.toString()) && heard.head().get("event").getAsString().equals("packets") && heard.head().get("to_tick").getAsLong() >= 100);
					if (end.equals("killed")) game.process.destroyForcibly();
					core.until("it has ended", () -> !game.process.isAlive());
					if (end.equals("killed")) core.until("the core gives up waiting", () -> Files.exists(core.core.out.resolve("recording-" + id + ".recovered")));
					Recorded recorded = Recorded.ofStandIn(core.core.out, id);
					Recorded.Step last = recorded.steps.getLast();
					check(recorded.ticks() >= 100, end + ": " + recorded.ticks() + " ticks");
					check(end.equals("killed") ? !last.event().equals("stopped") : last.event().equals("stopped") && last.head().get("complete").getAsBoolean() == end.equals("quit"), end + ": the last step is " + last.head());
					context.runOnClient(client -> {
						TestPlayer player = new TestPlayer(client, recorded);
						player.begin(recorded.ticks());
						int things = player.look().count();
						player.close();
						check(things > 3, "only " + things + " things");
						LOG.info("RESULT {} game {}: {} ticks are there and can be played, {} things at the end, last step {}", GRAPHICS, end, recorded.ticks(), things, last.head());
					});
					context.waitTicks(3);
				} catch (IOException e) {
					throw new AssertionError(e);
				}
			}
		}
	}

	private static final List<String> seen = new ArrayList<>();

	private static String id(StandInCore.Heard heard) {
		return heard.head().get("recording_id").getAsString();
	}

	private static StandInCore.Heard await(GameCore core, WorkerProcess game, String what, int seconds, java.util.function.Predicate<StandInCore.Heard> which) {
		try {
			return core.await(what, seconds, which);
		} catch (AssertionError e) {
			throw new AssertionError(e.getMessage() + "\nThe other game said:\n" + game.end(), e);
		}
	}
}
