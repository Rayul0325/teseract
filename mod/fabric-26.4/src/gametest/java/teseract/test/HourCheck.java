package teseract.test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import teseract.core.Core;
import teseract.link.Actor;
import teseract.record.Recording;
import teseract.replay.Replay;
import teseract.replay.ReplayCheck;
import teseract.replay.Replays;
import teseract.test.player.Truth;

/**
 * An hour with sixty creatures: how long opening and leaps take in it and how much memory it needs, first with the restart points that it has and then with those that a hidden game
 * made. {@code gradlew runReplayCheck -Phour=72000}, with or without a window. Runs in a {@link SecondGame}. That takes an hour, but {@code -Phour=72000@200} lets 200 ticks pass in a second. With
 * {@code 72000@100+far} the player flies over new land all the time instead of walking in a circle, {@code +view12} sees twice as far, and {@code <recording>+first} leaves the hidden game out.
 */
public final class HourCheck {
	private static final Minecraft GAME = Minecraft.getInstance();
	private static final Path DATA = teseract.core.DataFolder.find();
	private static volatile boolean walks, far;
	private static long[] points = new long[2];

	private HourCheck() {}

	/** On a thread of its own, so that it can wait. {@code what} is a number of ticks to record, or a recording from an earlier time. */
	static void begin(String what) {
		Thread.ofPlatform().name("teseract-hour").start(() -> {
			try {
				run(what);
				ReplayTest.say("replay done");
			} catch (Throwable e) {
				org.slf4j.LoggerFactory.getLogger("teseract-test").error("RESULT the hour failed", e);
			} finally {
				GAME.execute(GAME::stop);
			}
		});
	}

	/** Whether the ticks of this game may be as quick as those of its server. */
	public static boolean isQuick() {
		return walks;
	}

	/** Around in a circle, so that the land is there. */
	static void tick(Minecraft game) {
		if (!walks || game.player == null) return;
		if (far) {
			// Along a circle so wide that the land is always new, as fast as somebody runs.
			double turned = Recording.ticks() * 0.28 / 2_000;
			game.player.getAbilities().flying = true;
			game.player.setYRot((float) Math.toDegrees(turned));
			game.player.setDeltaMovement(-Math.sin(turned) * 0.28, Math.clamp(130 - game.player.getY(), -0.5, 0.5), Math.cos(turned) * 0.28);
			return;
		}
		game.options.keyUp.setDown(true);
		game.options.keyJump.setDown(game.player.horizontalCollision);
		game.player.setYRot(game.player.getYRot() + 0.9F);
	}

	private static <T> T on(Supplier<T> what) {
		return GAME.submit(what).join();
	}

	private static void until(String what, int seconds, BooleanSupplier done) throws InterruptedException {
		long end = System.nanoTime() + seconds * 1_000_000_000L;
		while (!on(done::getAsBoolean)) {
			if (System.nanoTime() > end) throw new AssertionError("waited in vain: " + what);
			Thread.sleep(200);
		}
	}

	/** A tool on the command line. */
	private static JsonObject tool(String name, String... args) throws IOException, InterruptedException {
		List<String> command = new ArrayList<>(List.of(System.getProperty("teseract.core.command"), name));
		command.addAll(List.of(args));
		command.addAll(List.of("--data", DATA.toString(), "--as", "claude-code", "--json"));
		Path out = Files.createTempFile("teseract-tool", ".json");
		new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(out.toFile()).start().waitFor();
		String text = Files.readString(out);
		Files.delete(out);
		return JsonParser.parseString(text).getAsJsonObject();
	}

	private static UUID record(int ticks) throws InterruptedException {
		UUID id = on(() -> {
			try {
				return Recording.start("an hour", Actor.HUMAN).recordingId();
			} catch (Recording.Refused e) {
				throw new AssertionError(e);
			}
		});
		until("the ticks", 120 + ticks / 10, () -> Recording.ticks() >= ticks);
		points = on(Recording::pointCost);
		on(() -> {
			try {
				return Recording.stop(Actor.HUMAN);
			} catch (Recording.Refused e) {
				throw new AssertionError(e);
			}
		});
		until("the end of the recording", 60, () -> Recording.id() == null);
		return id;
	}

	private static void run(String how) throws Exception {
		until("the core", 60, () -> Core.client().isConnected());
		String what = how.replaceFirst("[@+].*", "");
		int rate = how.contains("@") ? Integer.parseInt(how.replaceFirst(".*@", "").replaceFirst("[+].*", "")) : 20;
		UUID first = record(40);
		long since = System.nanoTime();
		UUID id;
		if (what.contains("-")) {
			id = UUID.fromString(what);
		} else {
			far = how.contains("+far");
			if (how.contains("+view12")) on(() -> {
				GAME.options.renderDistance().set(12);
				return null;
			});
			Thread.sleep(8_000);
			walks = true;
			SecondGame.command(GAME, "tick rate " + rate);
			id = record(Integer.parseInt(what));
			walks = false;
			ReplayTest.say("hour: %s ticks recorded in %d s with %d restart points; they took the game's thread at most %.1f ms in one tick", what, (System.nanoTime() - since) / 1_000_000_000, points[1], points[0] / 1e6);
		}
		GAME.submit(() -> GAME.disconnectFromWorld(Component.literal("a test"))).join();
		while (!tool("recording_info", "--recording_id", id.toString()).get("state").getAsString().equals("finished")) Thread.sleep(500);
		try (var files = Files.walk(DATA.resolve("recordings").resolve(id.toString()))) {
			ReplayTest.say("hour: %d KB on the disk, %d KB of them restart points", files.filter(Files::isRegularFile).mapToLong(file -> file.toFile().length()).sum() >> 10, DATA.resolve("recordings").resolve(id.toString()).resolve("jumps.tsr").toFile().length() >> 10);
		}

		var facts = Core.client().openReplay(id).join();
		long ticks = facts.info().durationTicks();
		TreeMap<Long, Truth> looks = new TreeMap<>();
		int begins = facts.startTicks().size();
		eyes(open(id), "with " + begins + " places to begin, as somebody sees it");
		on(() -> {
			Replays.close();
			return null;
		});
		Thread.sleep(6_000);
		leaps(open(id), "with " + begins + " places to begin", looks, begins > 1 ? 40 : 5);
		cost(Replays.current());
		on(() -> {
			Replays.close();
			WatchTest.tellHow();
			return null;
		});
		if (how.contains("+first")) return;
		Thread.sleep(1_000);
		// The core makes points as soon as a hidden game is there and has nothing else to do. Wanting a picture brings one.
		JsonObject scene = tool("scene_create", "--recording_id", first.toString());
		tool("preview_frames", "--scene_id", scene.get("id").getAsString(), "--t", "0", "--out", DATA.resolveSibling("previews").toString());
		since = System.nanoTime();
		int seen = 0;
		long moved = since;
		while (seen < ticks / 600 && System.nanoTime() - moved < 120_000_000_000L) {
			int now = Core.client().openReplay(id).join().startTicks().size();
			if (now != seen) moved = System.nanoTime();
			seen = now;
			Thread.sleep(1_000);
		}
		ReplayTest.say("hour: %d places to begin, after %d s of work by a hidden game", seen, (moved - since) / 1_000_000_000);
		leaps(open(id), "with restart points", looks, 40);
		on(() -> {
			Replays.close();
			return null;
		});
	}

	private static Replay open(UUID id) throws InterruptedException {
		long since = System.nanoTime();
		var opened = on(() -> Replays.open(id, null));
		Replay replay = opened.join();
		ReplayTest.say("hour: opened in %d ms", (System.nanoTime() - since) / 1_000_000);
		return replay;
	}

	/** Leaps with the frames that the game makes, as in the editor: until the moment is on the screen, and until all land is. */
	private static void eyes(Replay replay, String name) {
		long last = (long) replay.last();
		List<Long> shown = new ArrayList<>(), drawn = new ArrayList<>();
		Random random = new Random(5);
		for (int i = 0; i < 14; i++) {
			// Around in the same places, as somebody does who looks for a moment, and then anywhere.
			long tick = i < 8 ? Math.clamp(new long[] {last / 2, last, last / 2 - 400, last / 2 + 100, last / 2 - 900, 1000, last - 5000, last / 2}[i], 0, last) : random.nextLong(last), since = System.nanoTime();
			var isShown = new java.util.concurrent.CompletableFuture<Long>();
			var isDrawn = new java.util.concurrent.CompletableFuture<Long>();
			GAME.execute(() -> replay.drive(new Replay.Driver() {
				@Override
				public void frame(Replay one, double seconds) {
					if (one.time() == tick && one.isShown()) isShown.complete(System.nanoTime() - since);
					one.show(tick);
				}

				@Override
				public void drawn(Replay one) {
					if (one.time() == tick) isDrawn.complete(System.nanoTime() - since);
				}
			}));
			shown.add(isShown.join() / 1_000_000);
			drawn.add(isDrawn.join() / 1_000_000);
		}
		ReplayTest.say("hour %s: leaps to the middle, the end, 20 s before the middle, 25 s on, 50 s back, to 1000, 5000 before the end, the middle, and 6 anywhere: on the screen after %s ms, with all land after %s ms", name, shown, drawn);
	}

	/** What one restart point costs the game that makes it, without the way there. */
	private static void cost(Replay replay) {
		on(() -> {
			List<Long> millis = new ArrayList<>();
			long bytes = 0, tick = ReplayCheck.ticks(replay);
			for (int i = 0; i < 8; i++) {
				tick += 100;
				ReplayCheck.go(replay, tick - 1);
				long since = System.nanoTime();
				bytes += ReplayCheck.restartPoint(replay, tick).length;
				millis.add((System.nanoTime() - since) / 1_000_000);
			}
			ReplayTest.say("hour: one restart point takes %s ms, with up to 20 ticks after it, and has %d KB", millis, bytes / 8 / 1024);
			return null;
		});
	}

	/** The first round writes down how it looks, the second one compares. */
	private static void leaps(Replay replay, String name, TreeMap<Long, Truth> looks, int count) {
		on(() -> {
			long last = (long) replay.last();
			Random random = new Random(3);
			List<Long> millis = new ArrayList<>();
			long most = 0, held = 0;
			int wrong = 0;
			for (int i = 0; i < count; i++) {
				long tick = i < 5 ? new long[] {last / 2, last, 1000, last / 3, last - 5000}[i] : random.nextLong(last), since = System.nanoTime();
				ReplayCheck.go(replay, tick);
				millis.add((System.nanoTime() - since) / 1_000_000);
				Truth look = ReplayCheck.look(replay), before = looks.putIfAbsent(tick, look);
				String difference = before == null ? null : before.difference(look, ReplayTest.FAR);
				if (difference != null && wrong++ < 5) ReplayTest.say("  hour at %d: %s", tick, difference.substring(0, Math.min(600, difference.length())));
				held = Math.max(held, replay.held());
				System.gc();
				most = Math.max(most, Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory());
			}
			List<Long> sorted = millis.stream().sorted().toList();
			ReplayTest.say("hour %s: %d ticks; leaps from the start to the middle, on to the end, back to 1000, to a third, to 5000 before the end: %s ms; median of %d leaps %d ms, longest %d ms; at most %d MB of %d MB in use, %d MB of the recording held; %d differ",
					name, last + 1, millis.subList(0, 5), count, sorted.get(count / 2), sorted.getLast(), most >> 20, Runtime.getRuntime().maxMemory() >> 20, held >> 20, wrong);
			ReplayTest.check(wrong == 0, "the hour differs");
			return null;
		});
	}
}
