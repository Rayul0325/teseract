package teseract.test;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Random;
import java.util.TreeMap;
import java.util.UUID;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import teseract.record.RecordKeys;
import teseract.record.PointCheck;
import teseract.record.Recording;
import teseract.record.TwinCheck;
import teseract.replay.Replay;
import teseract.replay.ReplayCheck;
import teseract.replay.Replays;
import teseract.test.player.Truth;

/** Records stories with the real core and plays them with the real player of the mod: tick by tick, by leaps, and in every way somebody may look at them. */
public final class ReplayTest implements FabricClientGameTest {
	private static final Logger LOG = LoggerFactory.getLogger("teseract-test");
	static final String GRAPHICS = System.getProperty("teseract.graphics", "vulkan");
	static final double FAR = 0.001;

	/** One recording and how the game really was. */
	record Story(String name, UUID id, TreeMap<Long, Truth> truths) {}

	@Override
	public void runTest(ClientGameTestContext context) {
		if (Only.leavesOut(ReplayTest.class)) return;
		if (!RealCore.isThere()) {
			LOG.warn("RESULT {} replay: NOT CHECKED, there is no real core. In core/: cargo build -p teseract --release", GRAPHICS);
			return;
		}
		part("life", () -> plays(context, core -> life(context, core), 40, 40, 200, 330, 480));
		part("pause", () -> plays(context, core -> pause(context, core), 30, 60, 160, 260));
		part("dimension", () -> plays(context, core -> dimension(context, core), 30, 60, 160, 200, 250));
		if (Boolean.getBoolean("teseract.test.eula")) part("server", () -> plays(context, core -> server(context), 30, 60, 400, 640));
		else LOG.warn("RESULT {} replay server: NOT CHECKED, nobody has agreed to the Minecraft EULA for this computer (see build.gradle)", GRAPHICS);
		part("middle", () -> plays(context, core -> middle(context, core), 30, 12, 60, 95));
		part("rest", () -> plays(context, core -> rest(context, core), 30, 5, 24, 43, 62, 72, 91, 110));
		part("boss", () -> boss(context));
		part("lines", () -> remembersWhatWasSaid(context));
		part("crowd", () -> plays(context, core -> crowd(context, core), 30, 100, 250));
	}

	private static void part(String name, Runnable test) {
		if (!Only.leavesOut(ReplayTest.class, name)) test.run();
	}

	static void check(boolean fine, String what) {
		if (!fine) throw new AssertionError(what);
	}

	static void say(String text, Object... with) {
		LOG.info("RESULT {} replay {}", GRAPHICS, String.format(Locale.ROOT, text, with));
	}

	// ---- recording

	interface Doing {
		void run(TestSingleplayerContext world);
	}

	/** Records in a new world and waits until the core has all of it. */
	static Story record(ClientGameTestContext context, RealCore core, String name, Doing doing) {
		TreeMap<Long, Truth> truths = new TreeMap<>();
		UUID id;
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			world.getConnection().waitForChunksRender();
			RecordTest.prepare(context, world.getServer());
			context.runOnClient(_ -> RecordWatch.truths = truths);
			context.getInput().pressKey(RecordKeys.START);
			id = context.computeOnClient(_ -> Recording.id());
			doing.run(world);
			context.getInput().pressKey(RecordKeys.START);
			context.runOnClient(_ -> RecordWatch.truths = null);
		}
		GameCore.until(context, "the recording is saved", () -> core.ok("recording_info", "--recording_id", id.toString()).get("state").getAsString().equals("finished"));
		return new Story(name, id, truths);
	}

	// ---- playing

	static Replay open(ClientGameTestContext context, UUID id) {
		var opened = context.computeOnClient(_ -> Replays.open(id, null));
		GameCore.until(context, "the recording opens", opened::isDone);
		return opened.join();
	}

	/** Every recording of these tests is a real one. If a limit for made up ones changes any of them, it is too low. */
	static void close(ClientGameTestContext context) {
		check(context.computeOnClient(_ -> Replays.current() == null || !ReplayCheck.isCut(Replays.current())), "something of a real recording was left out or made smaller, see the log");
		closeSpoiled(context);
	}

	/** After a recording that was made to do harm. */
	static void closeSpoiled(ClientGameTestContext context) {
		context.runOnClient(_ -> Replays.close());
		context.waitTicks(2);
		check(context.computeOnClient(game -> game.level == null && game.player == null && game.gui.screen() instanceof TitleScreen && Replays.current() == null), "back at the title screen");
	}

	/** Every tick in a row, against the recording game. Gives how the replay looked. */
	static TreeMap<Long, Truth> straight(ClientGameTestContext context, Replay replay, Story story) {
		return context.computeOnClient(_ -> straight(replay, story));
	}

	static TreeMap<Long, Truth> straight(Replay replay, Story story) {
		check(replay.info().durationTicks() == story.truths.size(), replay.info().durationTicks() + " ticks, " + story.truths.size() + " seen");
		TreeMap<Long, Truth> looks = new TreeMap<>();
		Truth.forget();
		int wrong = 0;
		long since = System.nanoTime();
		for (long tick = 0; tick < story.truths.size(); tick++) {
			ReplayCheck.go(replay, tick);
			Truth look = ReplayCheck.look(replay);
			looks.put(tick, look);
			String difference = story.truths.get(tick).difference(look, FAR);
			if (difference != null && wrong++ < 10) say("  %s tick %d: %s", story.name, tick, difference.substring(0, Math.min(700, difference.length())));
		}
		say("%s: %d ticks in a row in %d ms, %d differ from the recording game; farthest %.5f blocks, most turned %.2f degrees", story.name, looks.size(), (System.nanoTime() - since) / 1_000_000, wrong, Truth.farthest, Truth.mostTurned);
		Truth.odd.forEach((key, how) -> say("  %s inside: %s %s", story.name, key, how));
		check(wrong == 0, story.name + ": " + wrong + " ticks differ");
		return looks;
	}

	/** To and fro, against the same replay played in a row. */
	static void leaps(ClientGameTestContext context, Replay replay, String name, Map<Long, Truth> looks, int count) {
		context.runOnClient(_ -> leaps(replay, name, looks, count));
	}

	static void leaps(Replay replay, String name, Map<Long, Truth> looks, int count) {
		Random random = new Random(20261224);
		List<Long> millis = new ArrayList<>();
		int wrong = 0;
		for (int i = 0; i < count; i++) {
			long tick = random.nextLong(looks.size()), from = ReplayCheck.ticks(replay) - 1, since = System.nanoTime();
			ReplayCheck.go(replay, tick);
			millis.add((System.nanoTime() - since) / 1_000_000);
			String difference = looks.get(tick).difference(ReplayCheck.look(replay), FAR);
			if (difference != null && wrong++ < 10) say("  %s leap %d from %d to %d: %s", name, i, from, tick, difference.substring(0, Math.min(700, difference.length())));
		}
		millis.sort(null);
		say("%s: %d leaps, %d differ from playing in a row; median %d ms, longest %d ms", name, count, wrong, millis.get(count / 2), millis.getLast());
		check(wrong == 0, name + ": " + wrong + " leaps differ");
	}

	/** The whole world, now and then on the way, and again by leaps. */
	static void everywhere(Replay replay, String name, int count) {
		replay.viewer().fly();
		TreeMap<Long, Long> digests = new TreeMap<>();
		long last = (long) replay.last();
		ReplayCheck.go(replay, 0);
		for (int i = 0; i <= count; i++) {
			long tick = last * i / count;
			ReplayCheck.go(replay, tick);
			digests.put(tick, ReplayCheck.digest(replay));
		}
		int wrong = 0;
		for (long tick : digests.descendingKeySet()) {
			ReplayCheck.go(replay, tick);
			if (ReplayCheck.digest(replay) != digests.get(tick)) wrong++;
		}
		say("%s: all blocks, light and block entities of the whole land at %d moments, %d differ after going back", name, digests.size(), wrong);
		check(wrong == 0, name + ": the land differs");
	}

	/** Whoever looks through the player's eyes sees the item up in the hand from the first tick on, also after a restart point. */
	private static void hands(net.minecraft.client.Minecraft game, Replay replay) {
		replay.viewer().through(replay.viewer().players().getFirst().id());
		StringBuilder wrong = new StringBuilder();
		ReplayCheck.go(replay, 0);
		byte[] body = ReplayCheck.restartPoint(replay, 40);
		for (boolean restart : new boolean[] {false, true}) {
			if (restart) ReplayCheck.begin(replay, 40, body);
			for (long tick = restart ? 40 : 0; tick < (restart ? 70 : 30); tick++) {
				ReplayCheck.go(replay, tick);
				double[] hand = TwinCheck.hand(game);
				if (hand[0] < 0.999 || hand[1] > 0.01) wrong.append(String.format(Locale.ROOT, " %d:%.2f/%.1f", tick, hand[0], hand[1]));
			}
		}
		check(wrong.isEmpty(), "the item is not up in the hand, or the hand not where the player looks, at tick:height/degrees" + wrong);
		say("rest: the item in the hand is up from the first tick on, and after a restart point");
	}

	/** A boss darkens the sky, slowly. After a leap it is as dark as when one comes there tick by tick, whether the boss was there before the leap or not. */
	private static void boss(ClientGameTestContext context) {
		try (RealCore core = new RealCore(context, "")) {
			Story story = record(context, core, "boss", world -> {
				context.waitTicks(40);
				world.getServer().runCommand("execute at @p run summon minecraft:wither ~ ~3 ~12 {NoAI:1b,Silent:1b}");
				context.waitTicks(60);
				world.getServer().runCommand("kill @e[type=minecraft:wither]");
				context.waitTicks(160);
			});
			GameCore.until(context, "the recording is saved", () -> core.ok("recording_info", "--recording_id", story.id.toString()).get("state").getAsString().equals("finished"));
			Replay replay = open(context, story.id);
			context.runOnClient(game -> {
				float[] dark = new float[240];
				int darkest = 0;
				for (int tick = 0; tick < dark.length; tick++) {
					ReplayCheck.go(replay, tick);
					dark[tick] = game.gameRenderer.bossOverlayWorldDarkening(1);
					if (dark[tick] > dark[darkest]) darkest = tick;
				}
				check(dark[10] == 0 && dark[darkest] == 1 && dark[dark.length - 1] <= 0, "the wither does not darken the sky, or for ever: " + java.util.Arrays.toString(dark));
				StringBuilder wrong = new StringBuilder();
				for (int[] leap : new int[][] {{darkest, 10}, {10, darkest}, {darkest, 30}, {10, darkest + 40}, {dark.length - 1, darkest + 40}, {darkest, dark.length - 1}}) {
					ReplayCheck.go(replay, leap[0]);
					ReplayCheck.go(replay, leap[1]);
					float now = game.gameRenderer.bossOverlayWorldDarkening(1);
					if (Math.abs(now - dark[leap[1]]) > 0.001) wrong.append(String.format(Locale.ROOT, " from %d to %d: %.3f, not %.3f", leap[0], leap[1], now, dark[leap[1]]));
				}
				check(wrong.isEmpty(), "the sky is as dark as before the leap" + wrong);
				say("boss: after six leaps around a wither the sky is as dark as without a leap; darkest at tick %d", darkest);
			});
			close(context);
		}
	}

	/** The game darkens the corners of the screen slowly where it is dark. That must not depend on what was shown before, or on who looks. */
	private static void corners(net.minecraft.client.Minecraft game, Replay replay) {
		float[] dark = new float[4];
		for (int way = 0; way < dark.length; way++) {
			ReplayCheck.go(replay, 60);
			if (way % 2 == 0) replay.viewer().through(replay.viewer().players().getFirst().id());
			else replay.viewer().fly();
			game.gui.hud.vignetteBrightness = way < 2 ? 0 : 1;
			ReplayCheck.go(replay, 0);
			ReplayCheck.go(replay, 40);
			dark[way] = game.gui.hud.vignetteBrightness;
		}
		for (float one : dark) check(one == dark[0], "the corners are as dark as something else left them: " + java.util.Arrays.toString(dark));
		say("life: the corners of the screen are equally dark (%.3f) whatever was shown before and whoever looks", dark[0]);
	}

	/** Start states made in the middle by the replay itself lead to the same world. */
	private static void restarts(ClientGameTestContext context, Replay replay, String name, Map<Long, Truth> looks, long... ticks) {
		context.runOnClient(_ -> {
			int wrong = 0, compared = 0;
			long bytes = 0;
			for (long tick : ticks) {
				ReplayCheck.go(replay, 0);
				byte[] body = ReplayCheck.restartPoint(replay, tick);
				bytes += body.length;
				ReplayCheck.go(replay, Math.min(looks.size() - 1, tick + 119));
				long there = ReplayCheck.digest(replay);
				ReplayCheck.begin(replay, tick, body);
				for (long at = tick; at < Math.min(looks.size(), tick + 120); at++) {
					ReplayCheck.go(replay, at);
					compared++;
					String difference = looks.get(at).difference(ReplayCheck.look(replay), FAR);
					if (difference != null && wrong++ < 12) say("  %s from a restart point at %d, tick %d: %s", name, tick, at, difference.substring(0, Math.min(600, difference.length())));
				}
				check(ReplayCheck.digest(replay) == there, name + ": the land differs after the restart point at " + tick);
			}
			say("%s: %d ticks after %d restart points, %d differ, the whole land is the same; one has %d KB", name, compared, ticks.length, wrong, bytes / ticks.length / 1024);
			check(wrong == 0, name + ": the restart points lead somewhere else");
		});
	}

	// ---- the stories

	static Story life(ClientGameTestContext context, RealCore core) {
		return record(context, core, "life", world -> RecordTest.live(context, world.getServer(), world.getConnection()));
	}

	/** A pause far away, and a chest that stays open. */
	private static Story pause(ClientGameTestContext context, RealCore core) {
		return record(context, core, "pause", world -> {
			context.getInput().holdKeyFor(options -> options.keyUp, 90);
			context.getInput().pressKey(RecordKeys.PAUSE);
			world.getServer().runCommand("tp @p 3000 -60 -2000");
			context.waitTicks(40);
			world.getConnection().waitForChunksRender();
			for (String command : List.of("execute at @p run summon minecraft:pig ~2 ~ ~5", "execute at @p run setblock ~ ~ ~2 minecraft:chest", "execute at @p run setblock ~3 ~ ~2 minecraft:jukebox"))
				world.getServer().runCommand(command);
			context.waitTicks(20);
			context.getInput().pressKey(RecordKeys.PAUSE);
			context.waitTicks(10);
			context.getInput().lookAt(0, 35);
			context.getInput().pressKey(options -> options.keyUse);
			context.waitTicks(130);
			context.setScreen(() -> null);
			context.waitTicks(30);
			context.getInput().holdKeyFor(options -> options.keyUp, 50);
		});
	}

	/** Into the nether, back, and a death. */
	static Story dimension(ClientGameTestContext context, RealCore core) {
		return record(context, core, "dimension", world -> {
			var server = world.getServer();
			server.runCommand("gamerule immediate_respawn true");
			// Whoever comes before the floor is there falls into lava.
			server.runCommand("execute in minecraft:the_nether run forceload add -20 -20 19 19");
			PreviewTest.waitFor(context, server, "the land in the nether", game -> game.getLevel(Level.NETHER).isLoaded(new BlockPos(-1, 98, -1)) && game.getLevel(Level.NETHER).isLoaded(new BlockPos(1, 98, 1))
					&& game.getLevel(Level.NETHER).isLoaded(new BlockPos(-1, 98, 1)) && game.getLevel(Level.NETHER).isLoaded(new BlockPos(1, 98, -1)));
			server.runCommand("execute in minecraft:the_nether run fill -3 98 -3 3 102 3 minecraft:air");
			server.runCommand("execute in minecraft:the_nether run fill -3 98 -3 3 98 3 minecraft:stone");
			PreviewTest.waitFor(context, server, "the floor", game -> game.getLevel(Level.NETHER).getBlockState(new BlockPos(3, 98, 3)).is(Blocks.STONE));
			server.runCommand("execute in minecraft:the_nether run tp @p 0 99 0");
			GameCore.until(context, "the player is there", () -> context.computeOnClient(game -> game.level != null && game.level.dimension() == Level.NETHER && game.level.getBlockState(new BlockPos(3, 98, 3)).is(Blocks.STONE)));
			context.waitTicks(60);
			check(Math.abs(context.computeOnClient(game -> game.player.getY()) - 99) < 0.01, "the player does not stand on the floor");
			context.getInput().pressKey(options -> options.keyHotbarSlots[1]);
			context.waitTicks(100);
			world.getServer().runCommand("execute in minecraft:overworld run tp @p 20 -60 20");
			context.waitTicks(50);
			world.getServer().runCommand("kill @p");
			context.waitTicks(60);
		});
	}

	/** Everything is in the middle of something: at the start, after a pause, and wherever a restart point is. */
	private static Story middle(ClientGameTestContext context, RealCore core) {
		TreeMap<Long, Truth> truths = new TreeMap<>();
		UUID id;
		Truth.deep = true;
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			world.getConnection().waitForChunksRender();
			world.getServer().runCommand("time set 18000");
			world.getServer().runCommand("item replace entity @p weapon.offhand with minecraft:shield");
			Zoo.summon(world.getServer());
			context.waitTicks(30);
			Zoo.begin(world.getServer());
			context.getInput().holdKey(options -> options.keyUse);
			context.waitTicks(6);
			Zoo.walk(world.getServer(), true);
			context.waitTick();
			context.runOnClient(_ -> RecordWatch.truths = truths);
			context.getInput().pressKey(RecordKeys.START);
			id = context.computeOnClient(_ -> Recording.id());
			for (int i = 0; i < 20; i++) {
				Zoo.walk(world.getServer(), i % 8 == 7);
				context.waitTicks(2);
			}
			context.getInput().pressKey(RecordKeys.PAUSE);
			context.waitTicks(10);
			Zoo.begin(world.getServer());
			context.waitTicks(4);
			Zoo.walk(world.getServer(), true);
			context.waitTick();
			context.getInput().pressKey(RecordKeys.PAUSE);
			for (int i = 0; i < 40; i++) {
				Zoo.walk(world.getServer(), i % 9 == 8);
				context.waitTicks(2);
			}
			// Going on at every moment of a turn, while the next steps say nothing of it.
			for (int late = 0; late < 8; late++) {
				context.getInput().pressKey(RecordKeys.PAUSE);
				context.waitTicks(5);
				Zoo.walk(world.getServer(), true);
				for (int i = 0; i < late; i++) {
					context.waitTick();
					if (i % 3 == 1) Zoo.walk(world.getServer(), false);
				}
				context.getInput().pressKey(RecordKeys.PAUSE);
				for (int i = 0; i < 14; i++) {
					Zoo.walk(world.getServer(), false);
					context.waitTicks(i % 3 + 1);
				}
			}
			context.getInput().releaseKey(options -> options.keyUse);
			context.getInput().pressKey(RecordKeys.START);
			context.runOnClient(_ -> RecordWatch.truths = null);
		}
		int there = truths.firstEntry().getValue().count();
		check(there > Zoo.count(), "only " + there + " things came");
		// If nothing of it had begun, it would be the same in every game.
		for (long tick : new long[] {0, 40}) {
			Truth truth = truths.get(tick);
			List<String> not = new ArrayList<>(Zoo.UNDER_WAY.stream().filter(key -> truth.inTheMiddleOf(key) == 0).toList());
			Zoo.LOOKS.forEach((type, words) -> {
				if (!truth.detailsOf(type).contains(words)) not.add(type + " " + words + ", but " + truth.detailsOf(type));
			});
			say("middle: at tick %d, %d kinds of states are under way", tick, Zoo.UNDER_WAY.size() + Zoo.LOOKS.size() - not.size());
			check(not.isEmpty(), "at tick " + tick + " these are not under way: " + not);
		}
		return new Story("middle", id, truths);
	}

	/** Creatures that stand still when somebody begins to look, and then go several steps at once and turn on the way. They turn from where the last message had left them. */
	private static Story rest(ClientGameTestContext context, RealCore core) {
		TreeMap<Long, Truth> truths = new TreeMap<>();
		TreeMap<String, Integer> turns = new TreeMap<>();
		UUID id;
		Truth.deep = true;
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			world.getConnection().waitForChunksRender();
			var server = world.getServer();
			server.runCommand("gamerule spawn_mobs false");
			for (int i = 0; i < RESTS.length; i++) server.runCommand("execute at @p run summon minecraft:" + RESTS[i] + " ~" + (i * 3 - 8) + " ~ ~8 {NoAI:1b,Silent:1b,PersistenceRequired:1b,NoGravity:1b,Tags:[\"rests\"]}");
			// Its own game is not told why nobody sees it.
			server.runCommand("execute at @p run summon minecraft:husk ~-11 ~ ~8 {NoAI:1b,Silent:1b,PersistenceRequired:1b,NoGravity:1b,active_effects:[{id:\"minecraft:invisibility\",duration:-1}]}");
			server.runCommand("item replace entity @p weapon.mainhand with minecraft:diamond_axe");
			context.waitTicks(40);
			strolls(context, server, new TreeMap<>(), 20, 200, 20);
			context.runOnClient(_ -> RecordWatch.truths = truths);
			context.getInput().pressKey(RecordKeys.START);
			id = context.computeOnClient(_ -> Recording.id());
			context.waitTicks(10);
			strolls(context, server, turns, -70, 100, -20);
			// A recording goes on with a new start state after a pause.
			context.getInput().pressKey(RecordKeys.PAUSE);
			strolls(context, server, new TreeMap<>(), 45, 170, 60);
			context.getInput().pressKey(RecordKeys.PAUSE);
			context.waitTicks(10);
			strolls(context, server, turns, -40, 80, 220);
			context.getInput().pressKey(RecordKeys.START);
			context.runOnClient(_ -> RecordWatch.truths = null);
		}
		check(truths.values().stream().allMatch(truth -> truth.detailsOf("husk").contains("invisible")), "whoever records sees the invisible: " + truths.firstEntry().getValue().detailsOf("husk"));
		say("rest: walks with a message of several steps and a turn on them: %s", turns);
		// Otherwise nobody would notice if they turned from somewhere else. Of the two steps of a mannequin only one is left when it is seen here.
		check(turns.size() >= RESTS.length - 1, "not every kind of creature got such a message");
		return new Story("rest", id, truths);
	}

	/** A walk of three ticks and a rest, again and again, {@link #STROLL} ticks each. {@code turns} counts for each kind the walks on which it turned step by step. */
	private static void strolls(ClientGameTestContext context, TestServerContext server, Map<String, Integer> turns, float... yaws) {
		for (float yaw : yaws) {
			java.util.Set<String> turned = new java.util.TreeSet<>();
			for (int i = 0; i < STROLL; i++) {
				if (i < 3) server.runOnServer(running -> {
					var player = running.getPlayerList().getPlayers().getFirst();
					for (Entity one : player.level().getEntities((Entity) null, player.getBoundingBox().inflate(80), one -> one.entityTags().contains("rests"))) {
						one.setYRot(yaw);
						one.setYHeadRot(yaw);
						one.setPos(one.getX() + 0.15, one.getY(), one.getZ() + 0.1);
						// The server remembers this step also if it tells it later.
						one.syncPosition = true;
					}
				});
				context.waitTick();
				turned.addAll(context.computeOnClient(game -> {
					List<String> now = new ArrayList<>();
					for (Entity one : game.level.entitiesForRendering()) {
						double[] way = TwinCheck.stepsOf(one);
						if (one != game.player && way[0] > 1 && way[1] > 5) now.add(one.getType().toShortString());
					}
					return now;
				}));
			}
			for (String type : turned) turns.merge(type, 1, Integer::sum);
		}
	}

	private static final String[] RESTS = {"cow", "pig", "zombie", "mannequin", "horse", "chicken"};
	/** The server tells the steps of a creature every third tick, those of a mannequin every second. One more than a multiple of both, so that three walks begin at every beat. */
	private static final int STROLL = 19;

	/** Real land with two hundred creatures on it. */
	private static Story crowd(ClientGameTestContext context, RealCore core) {
		TreeMap<Long, Truth> truths = new TreeMap<>();
		UUID id;
		try (TestSingleplayerContext world = context.worldBuilder().setUseConsistentSettings(false).adjustSettings(settings -> settings.setSeed("20261224")).create()) {
			world.getConnection().waitForChunksRender();
			RecordTest.crowd(world.getServer(), 200);
			context.waitTicks(20);
			context.runOnClient(_ -> RecordWatch.truths = truths);
			context.getInput().pressKey(RecordKeys.START);
			id = context.computeOnClient(_ -> Recording.id());
			context.getInput().holdKey(options -> options.keyUp);
			for (int i = 0; i < 400; i++) {
				if (i % 20 == 0) context.getInput().pressKey(options -> options.keyJump);
				context.waitTick();
			}
			context.getInput().releaseKey(options -> options.keyUp);
			context.getInput().pressKey(RecordKeys.START);
			context.runOnClient(_ -> RecordWatch.truths = null);
		}
		return new Story("crowd", id, truths);
	}

	/** A real server, which sends the player away and takes it back, as networks of servers do. */
	private static Story server(ClientGameTestContext context) {
		Properties settings = new Properties();
		settings.setProperty("server-ip", "127.0.0.1");
		settings.setProperty("server-port", Integer.toString(RecordTest.freePort()));
		settings.setProperty("online-mode", "false");
		settings.setProperty("spawn-protection", "0");
		settings.setProperty("view-distance", "8");
		TreeMap<Long, Truth> truths = new TreeMap<>();
		UUID id;
		try (var server = context.worldBuilder().createServer(settings)) {
			var connection = server.connect();
			connection.waitForChunksRender();
			RecordTest.prepare(context, server);
			context.runOnClient(_ -> RecordWatch.truths = truths);
			context.getInput().pressKey(RecordKeys.START);
			id = context.computeOnClient(_ -> Recording.id());
			RecordTest.live(context, server, connection);
			long before = context.computeOnClient(_ -> Recording.ticks());
			server.runOnServer(running -> running.getPlayerList().getPlayers().getFirst().connection.switchToConfig());
			GameCore.until(context, "the player is between two servers", () -> context.computeOnClient(game -> game.level == null));
			server.runOnServer(running -> {
				for (net.minecraft.network.Connection one : running.getConnection().getConnections())
					if (one.getPacketListener() instanceof net.minecraft.server.network.ServerConfigurationPacketListenerImpl between) between.returnToWorld();
			});
			GameCore.until(context, "the player is back", () -> context.computeOnClient(_ -> Recording.ticks()) > before + 60);
			context.getInput().pressKey(RecordKeys.START);
			context.runOnClient(_ -> RecordWatch.truths = null);
		}
		return new Story("server", id, truths);
	}

	// ---- the tests

	/** So often there is a restart point in these recordings. */
	private static final int POINTS = 45;

	private static int starts(ClientGameTestContext context, UUID id) {
		var facts = context.computeOnClient(_ -> teseract.core.Core.client().openReplay(id));
		GameCore.until(context, "the facts of the recording", facts::isDone);
		return facts.join().startTicks().size();
	}

	/** The same recording as if it was made before there were restart points. The user's game plays through it, and later leaps begin at what it kept by the way. */
	private static Replay passes(ClientGameTestContext context, RealCore core, Story story, Map<Long, Truth> looks, int points) {
		close(context);
		try {
			java.nio.file.Files.delete(core.data.resolve("recordings").resolve(story.id.toString()).resolve("jumps.tsr"));
		} catch (java.io.IOException e) {
			throw new AssertionError(e);
		}
		int before = starts(context, story.id);
		check(before < points, before + " places to begin are left of " + points);
		ReplayCheck.apart(30);
		Replay replay = open(context, story.id);
		for (long tick = 0; tick < looks.size(); tick += 10) {
			long to = tick;
			context.runOnClient(_ -> ReplayCheck.go(replay, to));
			context.waitTick();
		}
		// Where a recording was often paused, there are few places without a start near them.
		int[] after = new int[1];
		GameCore.until(context, "the restart points are saved", () -> (after[0] = starts(context, story.id)) > before);
		say("%s: %d places to begin instead of %d, made by the way", story.name, after[0], before);
		leaps(context, replay, story.name + " again", looks, 40);
		context.runOnClient(_ -> everywhere(replay, story.name + " again", 6));
		return replay;
	}

	/** The chat, the line over the hotbar and the title are the same after a leap as after playing, and as old. */
	private static void remembersWhatWasSaid(ClientGameTestContext context) {
		try (RealCore core = new RealCore(context, "")) {
			PointCheck.every(POINTS);
			Story story = record(context, core, "lines", world -> {
				var server = world.getServer();
				server.runCommand("title @a times 5 40 15");
				for (int i = 0; i < 24; i++) {
					server.runCommand("tellraw @a \"line " + i + "\"");
					if (i % 5 == 1) server.runCommand("title @a actionbar \"hint " + i + "\"");
					if (i % 8 == 3) server.runCommand("title @a title \"act " + i + "\"");
					if (i == 6) context.runOnClient(game -> game.gui.hud.getChat().addClientSystemMessage(net.minecraft.network.chat.Component.literal("only for me")));
					context.waitTicks(13);
				}
				context.waitTicks(230);
			});
			PointCheck.every(0);
			int points = starts(context, story.id);
			check(points > 8, "only " + points + " places to begin");
			Replay replay = open(context, story.id);
			TreeMap<Long, List<String>> said = context.computeOnClient(_ -> {
				TreeMap<Long, List<String>> all = new TreeMap<>();
				for (long tick = 0; tick < story.truths.size(); tick++) {
					ReplayCheck.go(replay, tick);
					all.put(tick, ReplayCheck.said());
				}
				return all;
			});
			check(said.values().stream().anyMatch(all -> all.size() > 12) && said.lastEntry().getValue().isEmpty(), "what is said comes and goes: " + said.lastEntry().getValue());
			check(said.values().stream().flatMap(List::stream).noneMatch(line -> line.contains("only for me")), "a line of the player's own is in the recording");
			leapsAmongLines(context, replay, said, "made while it was recorded");
			close(context);
			java.nio.file.Files.delete(core.data.resolve("recordings").resolve(story.id.toString()).resolve("jumps.tsr"));
			ReplayCheck.apart(30);
			Replay again = open(context, story.id);
			for (long tick = 0; tick < said.size(); tick += 10) {
				long to = tick;
				context.runOnClient(_ -> ReplayCheck.go(again, to));
				context.waitTick();
			}
			GameCore.until(context, "the restart points are saved", () -> starts(context, story.id) > 5);
			leapsAmongLines(context, again, said, "made by the way");
			close(context);
		} catch (java.io.IOException e) {
			throw new AssertionError(e);
		} finally {
			PointCheck.every(0);
			ReplayCheck.apart(0);
		}
	}

	private static void leapsAmongLines(ClientGameTestContext context, Replay replay, TreeMap<Long, List<String>> said, String points) {
		context.runOnClient(_ -> {
			List<String> wrong = new ArrayList<>();
			int count = 0;
			// Always back, so that each begins at the restart point before it.
			for (long tick = said.lastKey(); tick >= 0; tick -= 11, count++) {
				ReplayCheck.go(replay, tick);
				if (!ReplayCheck.said().equals(said.get(tick))) wrong.add(tick + ": " + ReplayCheck.said() + " instead of " + said.get(tick));
			}
			say("lines: %d leaps back to restart points %s, %d with other words on the screen", count, points, wrong.size());
			check(wrong.isEmpty(), wrong.size() + " of " + count + ", the first of " + wrong);
		});
	}

	private static void plays(ClientGameTestContext context, java.util.function.Function<RealCore, Story> recorded, int leaps, long... restarts) {
		try (RealCore core = new RealCore(context, "")) {
			PointCheck.every(POINTS);
			Story story = recorded.apply(core);
			PointCheck.every(0);
			GameCore.until(context, "the recording is saved", () -> core.ok("recording_info", "--recording_id", story.id.toString()).get("state").getAsString().equals("finished"));
			int points = starts(context, story.id);
			check(points > story.truths.size() / (2 * POINTS), "only " + points + " places to begin in " + story.truths.size() + " ticks");
			Replay replay = open(context, story.id);
			TreeMap<Long, Truth> looks = straight(context, replay, story);
			say("%s: %d places to begin, made while it was recorded", story.name, points);
			leaps(context, replay, story.name, looks, leaps);
			restarts(context, replay, story.name, looks, restarts);
			context.runOnClient(_ -> everywhere(replay, story.name, 6));
			Replay open = passes(context, core, story, looks, points);
			if (story.name.equals("life")) context.runOnClient(_ -> say("life: a kind of land that only this server has, %s, is known after building the world and it plays on", ReplayCheck.withOwnBiome(open)));
			if (story.name.equals("rest")) context.runOnClient(game -> hands(game, open));
			if (story.name.equals("life")) context.runOnClient(game -> corners(game, open));
			close(context);
		} finally {
			PointCheck.every(0);
			ReplayCheck.apart(0);
			Truth.deep = false;
		}
	}
}
