package teseract.test;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.Minecraft;
import org.jspecify.annotations.Nullable;
import org.slf4j.LoggerFactory;
import teseract.link.Actor;
import teseract.record.Recording;

/**
 * How much slower the game is while it records, and how large a recording gets. Not a test: {@code gradlew runRecordBench -Pgraphics=vulkan}. A real game runs in real
 * time, as a player would have it, without a limit of frames.
 *
 * <p><b>Frames.</b> Pieces of the same length with and without recording follow each other as "without, with, with, without", so whatever else the
 * computer does falls on both. Every four pieces give one comparison; the result is the median of them and where the middle half lies. The first
 * and the last piece of each four are compared too: they differ by nothing but chance.
 *
 * <p><b>Restart points.</b> A recording gets one every 30 seconds, which is longer than a piece. {@code -Ppoints=100} makes one every 5 seconds instead, so the cost is six times what a player has.
 *
 * <p><b>Parts.</b> {@code -Pparts} says instead which part of it costs how much of a frame, see {@link RecordParts}.
 */
public final class RecordBench {
	private static final int WARM_UP = 40, PIECE = 8, SKIP = 1;
	private static @Nullable RecordBench now;
	private static @Nullable RecordParts parts;

	private final Minecraft game;
	private final int rounds = Integer.getInteger("teseract.test.rounds", 12), walk = Integer.getInteger("teseract.test.walk", 180);
	private final List<Double> costs = new ArrayList<>(), chance = new ArrayList<>(), without = new ArrayList<>(), with = new ArrayList<>();
	private final double[] fps = new double[4], slow = new double[4], slowest = new double[4];
	private final List<Double> slowestWith = new ArrayList<>(), slowestWithout = new ArrayList<>(), points = new ArrayList<>();
	private long pointsMade;
	private final List<Double> slowWith = new ArrayList<>(), slowWithout = new ArrayList<>(), ticks = new ArrayList<>(), starts = new ArrayList<>();
	private final long[] frames = new long[200_000];
	private int count, piece = -1;
	private long since, last;
	private boolean walking, over;

	private RecordBench(Minecraft game) {
		this.game = game;
	}

	static void begin(Minecraft game) {
		teseract.record.PointCheck.every(Integer.getInteger("teseract.test.points", 0));
		if (System.getProperty("teseract.test.parts") != null) {
			parts = new RecordParts(game);
			return;
		}
		RecordBench bench = new RecordBench(game);
		bench.since = System.nanoTime();
		now = bench;
	}

	/** After every frame. */
	public static void drawn() {
		if (parts != null) parts.frame();
		if (now != null && !now.over) now.frame();
	}

	public static boolean draws(net.minecraft.client.gui.GuiGraphicsExtractor graphics) {
		return RecordParts.draws(graphics);
	}

	public static boolean copiesNothing() {
		return RecordParts.copiesNothing;
	}

	private static void say(String text) {
		LoggerFactory.getLogger("teseract-test").info("RESULT bench {}", text);
	}

	private double seconds() {
		return (System.nanoTime() - since) / 1e9;
	}

	private void frame() {
		long time = System.nanoTime();
		if (walking) {
			walk();
			return;
		}
		// Look around slowly, always the same way.
		game.player.setYRot((float) (seconds() * 45 % 360));
		if (piece < 0) {
			if (seconds() < WARM_UP) return;
			say(game.level.getEntityCount() + " things, " + game.level.getChunkSource().getLoadedChunksCount() + " chunks, " + game.getWindow().getWidth() + "x" + game.getWindow().getHeight());
			next();
			return;
		}
		if (seconds() >= SKIP && count < frames.length) frames[count++] = time - last;
		last = time;
		if (seconds() < PIECE) return;
		int at = piece % 4;
		long[] all = Arrays.copyOf(frames, count);
		Arrays.sort(all);
		fps[at] = count / (Arrays.stream(all).sum() / 1e9);
		slow[at] = all[(int) (count * 0.99)] / 1e6;
		slowest[at] = all[count - 1] / 1e6;
		if (Recording.state() != Recording.State.NONE) {
			long[] cost = Recording.cost();
			ticks.add(cost[0] / 1e3 / Recording.ticks());
			starts.add(cost[1] / 1e6);
			long[] point = Recording.pointCost();
			if (point[1] > 0) points.add(point[0] / 1e6);
			pointsMade += point[1];
			stop();
		}
		if (at == 3) {
			costs.add(100 * (1 - (fps[1] + fps[2]) / (fps[0] + fps[3])));
			chance.add(100 * (1 - fps[3] / fps[0]));
			without.add((fps[0] + fps[3]) / 2);
			with.add((fps[1] + fps[2]) / 2);
			slowWithout.add((slow[0] + slow[3]) / 2);
			slowWith.add((slow[1] + slow[2]) / 2);
			slowestWithout.add((slowest[0] + slowest[3]) / 2);
			slowestWith.add((slowest[1] + slowest[2]) / 2);
			say(String.format(Locale.ROOT, "round %d: %.1f %.1f %.1f %.1f fps", costs.size(), fps[0], fps[1], fps[2], fps[3]));
		}
		if (costs.size() == rounds) report();
		else next();
	}

	private void next() {
		piece++;
		count = 0;
		if (piece % 4 == 1 || piece % 4 == 2) start();
		since = last = System.nanoTime();
	}

	private static void start() {
		try {
			Recording.start("bench", Actor.HUMAN);
		} catch (Recording.Refused e) {
			throw new AssertionError(e);
		}
	}

	private static void stop() {
		try {
			Recording.stop(Actor.HUMAN);
		} catch (Recording.Refused e) {
			throw new AssertionError("the recording ended early", e);
		}
	}

	/** Median, and the middle half in brackets. */
	private static String spread(List<Double> values) {
		double[] all = values.stream().mapToDouble(value -> value).sorted().toArray();
		return String.format(Locale.ROOT, "%.2f [%.2f to %.2f]", (all[(all.length - 1) / 2] + all[all.length / 2]) / 2, all[all.length / 4], all[all.length * 3 / 4]);
	}

	private void report() {
		say("frames: " + costs.size() + " rounds; without " + spread(without) + " fps, with " + spread(with) + " fps; recording costs " + spread(costs) + " %; by chance " + spread(chance) + " %");
		say("slowest frame of a hundred: without " + spread(slowWithout) + " ms, with " + spread(slowWith) + " ms");
		say("slowest frame of a piece: without " + spread(slowestWithout) + " ms, with " + spread(slowestWith) + " ms");
		if (!points.isEmpty()) say(pointsMade + " restart points; the longest that the game's thread works for them in one tick: " + spread(points) + " ms, at most " + String.format(Locale.ROOT, "%.2f", points.stream().mapToDouble(one -> one).max().orElse(0)));
		say("game thread per tick " + spread(ticks) + " us, start state " + spread(starts) + " ms");
		walking = true;
		SecondGame.command(game, "kill @e[type=!player]");
		SecondGame.command(game, "gamemode survival @a");
		SecondGame.command(game, "effect give @a minecraft:resistance infinite 5 true");
		start();
		since = System.nanoTime();
	}

	/** A walk over the land, as somebody would do it in an ordinary world. */
	private void walk() {
		game.options.keyUp.setDown(true);
		game.options.keyJump.setDown(game.player.horizontalCollision || game.player.isInWater());
		game.player.setYRot((float) (Math.sin(seconds() / 15) * 60));
		if (seconds() < walk) return;
		over = true;
		say(String.format(Locale.ROOT, "walk: %s ticks in %.0f s", Recording.ticks(), seconds()));
		stop();
		game.stop();
	}

	/** {@code <launch.cfg of Loom> <folder> <vulkan|opengl>}, from Gradle. */
	public static void main(String[] args) throws Exception {
		Map<String, String> development = new java.util.LinkedHashMap<>();
		JsonObject profile = WorkerCheck.profile(Path.of(args[0]), args[2], development);
		JsonArray game = profile.getAsJsonArray("game_args");
		List.of("--width", "1280", "--height", "720").forEach(game::add);
		Path folder = Path.of(args[1]).toAbsolutePath(), program = Path.of(System.getProperty("teseract.test.core", ""));
		if (Files.isRegularFile(program)) {
			// The real core packs and writes on the same computer, so it belongs to the cost.
			Path data = folder.resolve("real");
			StandInCore.delete(data);
			Files.createDirectories(data);
			if (new ProcessBuilder(program.toString(), "core", "--data", data.toString()).start().waitFor() != 0) throw new AssertionError("the core does not start");
			long pid = com.google.gson.JsonParser.parseString(Files.readString(data.resolve("endpoint.json"))).getAsJsonObject().get("pid").getAsLong();
			try {
				run(profile, development, data, folder);
				ProcessHandle.of(pid).flatMap(core -> core.info().totalCpuDuration()).ifPresent(time -> System.out.println("RESULT bench the core used " + time.toMillis() + " ms of CPU time in all"));
				// Without the walk there is nothing to weigh.
				if (System.getProperty("teseract.test.parts") != null) return;
				long size = 0;
				Path walk = newest(data.resolve("recordings"), "");
				try (var files = Files.walk(walk)) {
					for (Path one : files.filter(Files::isRegularFile).toList()) size += Files.size(one);
				}
				System.out.println("RESULT bench the walk on the disk: " + size / 1024 + " KB with the real core");
			} finally {
				CoreEnd.end(program, data);
			}
			return;
		}
		try (StandInCore core = new StandInCore(folder.resolve("teseract"), "bench", "{\"ack_every\": 5}").start()) {
			core.await("its start", heard -> heard.what().equals("started"));
			run(profile, development, core.data, folder);
			System.out.println("RESULT bench the walk: " + Files.size(newest(core.out, ".steps")) / 1024 + " KB with the stand-in core, not packed");
		}
	}

	private static void run(JsonObject profile, Map<String, String> development, Path data, Path folder) throws Exception {
		try (WorkerProcess process = WorkerProcess.ofUser(profile, development, data, folder.resolve("game"), "bench")) {
			if (!process.process.waitFor(40, java.util.concurrent.TimeUnit.MINUTES)) throw new AssertionError("it takes too long\n" + process.end());
			List<String> results = process.log().lines().filter(line -> line.contains("RESULT bench") || line.contains("Using graphics backend")).toList();
			results.forEach(line -> System.out.println(line.replaceFirst("^.*\\((teseract-test|Minecraft)\\) ", "")));
			if (results.stream().noneMatch(line -> line.contains("walk:") || line.contains("parts:"))) throw new AssertionError(process.end());
		}
	}

	private static Path newest(Path folder, String end) throws java.io.IOException {
		Path last = null;
		try (var all = Files.list(folder)) {
			for (Path one : all.filter(one -> one.toString().endsWith(end)).toList()) if (last == null || Files.getLastModifiedTime(one).compareTo(Files.getLastModifiedTime(last)) > 0) last = one;
		}
		return last;
	}
}
