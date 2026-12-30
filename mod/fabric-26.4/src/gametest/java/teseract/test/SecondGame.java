package teseract.test;

import java.nio.file.Path;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.slf4j.LoggerFactory;
import teseract.core.Corner;
import teseract.link.Actor;
import teseract.record.Recording;
import teseract.replay.Replay;
import teseract.replay.ReplayCheck;
import teseract.replay.Replays;
import teseract.test.player.Recorded;
import teseract.test.player.TestPlayer;
import teseract.test.player.Truth;

/**
 * Inside a second game that a test starts: opens a world, records, and comes to a bad end. {@code -Dteseract.test.second} says which: {@code killed} goes
 * on until somebody kills it, {@code crash} breaks down by itself, {@code quit} is closed by its player, {@code misfit} and {@code misfit-late} have
 * another mod in the way of recording ({@link Misfit}), {@code check} leaves its world, plays the recording and compares every tick, {@code bench} is
 * {@link RecordBench}, {@code preview} records and plays on for {@link PreviewCheck}, {@code person} does what {@link VideoCheck} says,
 * {@code server} was told a server to go to, records there and is closed by its player, for {@link OtherServerTest}, {@code editor} with the id of a recording is a {@link teseract.editor.SecondEditor}.
 */
public final class SecondGame implements ClientModInitializer {
	private static final String END = System.getProperty("teseract.test.second");
	private boolean asked, left;
	private int ready;
	private UUID recording;

	@Override
	public void onInitializeClient() {
		if (END != null) {
			// Before the tick: whatever the player does then is in the tick, in whatever order Fabric loads the mods.
			ClientTickEvents.START_CLIENT_TICK.register(this::tick);
			if (END.equals("server")) {
				asked = true;
				OtherServerTest.traces();
			}
		}
	}

	/** The last thing that a test wrote into {@code do.txt} in the folder of this game. */
	private String done = "";

	/** Somebody who does what the test outside says, one thing after the other, from the title screen on. */
	private void person(Minecraft game) {
		if (!game.isGameLoadFinished() || game.gui.overlay() != null) return;
		java.nio.file.Path folder = game.gameDirectory.toPath();
		try {
			if (!asked) {
				asked = true;
				game.options.save();
				java.nio.file.Files.copy(folder.resolve("options.txt"), folder.resolve("options-before.txt"));
				say("person ready");
			}
			java.nio.file.Path file = folder.resolve("do.txt");
			String now = java.nio.file.Files.exists(file) ? java.nio.file.Files.readString(file) : "";
			if (now.isEmpty() || now.equals(done)) return;
			done = now;
			String[] parts = now.split(" ", 2);
			switch (parts[0]) {
				case "open" -> Replays.open(java.util.UUID.fromString(parts[1]), null).whenComplete((_, why) -> say("person opened " + why));
				case "tool" -> {
					String[] tool = parts[1].split(" ", 2);
					say("person asks at " + System.currentTimeMillis());
					teseract.core.Core.client().tool(tool[0], TestScene.json(tool[1])).whenComplete((answer, why) -> say("person " + tool[0] + " " + (why == null ? answer : why)));
				}
				// What the game does when its window is closed. The settings are saved in the middle of whatever is going on.
				case "stop" -> {
					game.options.save();
					say("person stops at " + (game.gui.screen() == null ? "none" : game.gui.screen().getClass().getSimpleName()));
					game.stop();
				}
				default -> throw new AssertionError(now);
			}
		} catch (java.io.IOException e) {
			throw new AssertionError(e);
		}
	}

	private void tick(Minecraft game) {
		if (END.equals("person")) {
			person(game);
			return;
		}
		if (END.startsWith("editor ")) {
			teseract.editor.SecondEditor.tick(game, UUID.fromString(END.substring(7)));
			return;
		}
		if (!asked && game.isGameLoadFinished() && game.gui.overlay() == null && game.level == null) {
			asked = true;
			newWorld(game);
		}
		if (left) compare(game);
		if (END.startsWith("hour")) HourCheck.tick(game);
		if (game.level == null || game.gui.screen() != null || left) return;
		ready++;
		if (END.equals("bench")) {
			if (ready == 40) {
				crowd(game, 150);
				RecordBench.begin(game);
			}
			return;
		}
		if (END.equals("preview")) {
			PreviewCheck.tick(game, ready);
			return;
		}
		if (END.startsWith("hour")) {
			if (ready == 40) crowd(game, 60);
			if (ready == 80) HourCheck.begin(END.substring(4));
			return;
		}
		if (END.equals("check") || END.equals("replay")) {
			check(game);
			return;
		}
		if (ready == 40 && !END.equals("server")) command(game, "execute at @p run summon minecraft:cow ~3 ~ ~3");
		if (END.equals("misfit-replay") || END.equals("misfit-camera")) {
			if (ready == 60) Replays.open(java.util.UUID.randomUUID(), null).whenComplete((_, why) -> say(why == null ? "it plays although a part is missing" : "refused: " + why));
			if (ready == 80) {
				// Nobody has to leave the world to hear that.
				teseract.replay.ReplayMenus.open(java.util.UUID.randomUUID(), null);
				say("the user reads: " + game.gui.screen().getTitle().getString());
				game.stop();
			}
			return;
		}
		if (END.startsWith("misfit")) {
			if (ready == 60) {
				try {
					Recording.start("beside another mod", Actor.HUMAN);
					LoggerFactory.getLogger("teseract-test").error("RESULT misfit: it records although a part is missing");
				} catch (Recording.Refused refused) {
					LoggerFactory.getLogger("teseract-test").info("RESULT misfit: {}: {}", refused.why(), refused.words().getString());
				}
			}
			if (ready == 100) game.stop();
			return;
		}
		if (ready == 60) {
			try {
				Recording.start("before the end", Actor.HUMAN);
			} catch (Recording.Refused e) {
				throw new AssertionError(e);
			}
		}
		if ((END.equals("quit") || END.equals("server")) && Recording.ticks() == 130) game.stop();
		if (END.equals("crash") && Recording.ticks() == 130) throw new IllegalStateException("a test breaks the game");
	}

	/** In real time, as a player has it: a walk among creatures on real land. */
	private void check(Minecraft game) {
		if (ready == 40) {
			command(game, "give @p minecraft:diamond_pickaxe");
			command(game, "effect give @p minecraft:resistance infinite 5 true");
			crowd(game, 60);
		}
		if (ready == 80) {
			RecordWatch.truths = new java.util.TreeMap<>();
			try {
				recording = Recording.start("check", Actor.HUMAN).recordingId();
			} catch (Recording.Refused e) {
				throw new AssertionError(e);
			}
		}
		if (ready < 80) return;
		game.options.keyUp.setDown(ready < 300);
		game.options.keyJump.setDown(game.player.horizontalCollision);
		game.options.keyAttack.setDown(ready > 300);
		game.player.setYRot(game.player.getYRot() + 1);
		game.player.setXRot(ready > 300 ? 60 : 10);
		if (ready < 400) return;
		long[] cost = Recording.cost();
		say("game thread " + cost[0] / 1000 / Recording.ticks() + " us per tick, start state " + cost[1] / 1_000_000 + " ms, writer " + cost[2] / 1000 / Recording.ticks() + " us per tick");
		left = true;
		game.options.keyAttack.setDown(false);
		// Not in the middle of a tick.
		game.schedule(() -> game.disconnectFromWorld(net.minecraft.network.chat.Component.literal("a test")));
	}

	private static void say(String text) {
		LoggerFactory.getLogger("teseract-test").info("RESULT check: {}", text);
	}

	/** At the title screen, once the core has the last step. */
	private void compare(Minecraft game) {
		if (END.equals("replay")) {
			replay(game);
			return;
		}
		if (game.level != null || Recording.id() != null || game.gui.overlay() != null) return;
		Recorded recorded = Recorded.ofStandIn(Path.of(System.getProperty("teseract.test.out")), recording);
		if (recorded.steps.isEmpty() || !recorded.steps.getLast().event().equals("stopped")) return;
		left = false;
		ready = Integer.MIN_VALUE / 2;
		TreeMap<Long, Truth> truths = RecordWatch.truths;
		RecordWatch.truths = null;
		if (recorded.problem() != null || recorded.ticks() != truths.size()) throw new AssertionError(recorded.problem() + ", " + recorded.ticks() + " ticks, " + truths.size() + " seen");
		TestPlayer player = new TestPlayer(game, recorded);
		player.begin(0);
		int wrong = 0, rows = 0;
		while (player.tick() < recorded.ticks()) {
			player.step();
			Truth truth = truths.get(player.tick() - 1);
			String difference = truth.difference(player.look(), 0.001), row = truth.differenceFrom(recorded.rows.get(player.tick() - 1));
			if (difference != null && wrong++ < 5) say("tick " + (player.tick() - 1) + ": " + difference);
			if (row != null && rows++ < 5) say("summary of tick " + (player.tick() - 1) + ": " + row);
		}
		player.close();
		say(recorded.ticks() + " ticks, " + truths.lastEntry().getValue().count() + " things, " + recorded.size / 1024 + " KB before the core packs it; " + wrong + " ticks of the replay and " + rows + " of the summary differ");
		game.stop();
	}

	/** With the real core and the real replay. */
	private void replay(Minecraft game) {
		if (Recording.id() != null || opened == null && game.level != null) return;
		if (opened == null) {
			opened = Replays.open(recording, null);
		}
		if (!opened.isDone()) return;
		if (opened.isCompletedExceptionally()) {
			// The core may still write the end of it.
			if (++tries < 100) opened = null;
			else opened.join();
			return;
		}
		Replay replay = opened.join();
		if (first == null) {
			ReplayTest.Story story = new ReplayTest.Story("check", recording, RecordWatch.truths);
			RecordWatch.truths = null;
			TreeMap<Long, Truth> looks = ReplayTest.straight(replay, story);
			ReplayTest.leaps(replay, "check", looks, 30);
			ReplayTest.everywhere(replay, "check", 4);
			Corner.hide();
			first = ReplayCheck.picture(replay, 250.5, viewer -> viewer.through(viewer.players().getFirst().id()));
		} else if (first.isDone() && between == null) {
			between = ReplayCheck.picture(replay, 20, _ -> {});
		} else if (between != null && between.isDone() && second == null) {
			second = ReplayCheck.picture(replay, 250.5, _ -> {});
		} else if (second != null && second.isDone()) {
			first.join().save(game.gameDirectory.toPath().resolve("eyes.png"));
			say("replay done; the same moment twice: " + String.format(java.util.Locale.ROOT, "%.3f", 100 * first.join().difference(second.join())) + "% of the pixels differ, " + first.join().colors() + " colors");
			left = false;
			ready = Integer.MIN_VALUE / 2;
			// With the recording still open, as when somebody closes the window.
			game.stop();
		}
	}

	private CompletableFuture<Replay> opened;
	private CompletableFuture<ReplayCheck.Picture> first, between, second;
	private int tries;

	static void crowd(Minecraft game, int count) {
		String[] kinds = {"cow", "sheep", "pig", "chicken", "villager", "horse"};
		for (int i = 0; i < count; i++) command(game, "execute at @p run summon minecraft:" + kinds[i % kinds.length] + " ~" + (i % 15 * 2 - 14) + " ~2 ~" + (i / 15 * 3 - 15));
	}

	static void newWorld(Minecraft game) {
		LevelSettings settings = new LevelSettings("teseract-test", GameType.CREATIVE, new LevelSettings.DifficultySettings(Difficulty.NORMAL, false, false), true, WorldDataConfiguration.DEFAULT);
		game.createWorldOpenFlows().createFreshLevel("teseract-test-" + System.currentTimeMillis(), settings, new WorldOptions(20261224L, true, false), WorldPresets::createNormalWorldDimensions, null);
	}

	static void command(Minecraft game, String command) {
		MinecraftServer server = game.getSingleplayerServer();
		server.execute(() -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), command));
	}
}
