package teseract.test;

import static teseract.test.TestScene.key;
import static teseract.test.TestScene.place;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.IntStream;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.sounds.SoundSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import teseract.camera.ScenePlayer;
import teseract.core.Core;
import teseract.export.ExportCheck;
import teseract.link.Facts;
import teseract.replay.Replay;
import teseract.replay.ReplayCheck;
import teseract.replay.ReplayCheck.Picture;
import teseract.replay.Replays;
import teseract.test.ReplayTest.Story;
import teseract.test.mixin.SoundsAccess;
import teseract.test.mixin.SpeakersAccess;

/** Videos with the real core, from the order to the finished file, which is then looked at from outside. */
public final class ExportTest implements FabricClientGameTest {
	private static final Logger LOG = LoggerFactory.getLogger("teseract-test");
	private static final Path PICTURES = CameraTest.PICTURES;
	/** Pictures of the same moment, as for previews. */
	private static final double LIKE = 0.01;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (Only.leavesOut(ExportTest.class) || !RealCore.isThere()) return;
		// Else every picture that is read goes through a file of its own.
		javax.imageio.ImageIO.setUseCache(false);
		part("waits", () -> withClock(context, ExportTest::waitsForTheCard));
		part("clock", () -> withClock(context, ExportTest::evenly));
		part("slow", () -> withClock(context, ExportTest::slowly));
		part("sizes", () -> withClock(context, ExportTest::sizes));
		part("user", () -> withClock(context, ExportTest::inTheUsersGame));
		part("joint", () -> goesOn(context));
		part("sound", () -> sounds(context));
		part("dimension", () -> throughTheNether(context));
		part("outside", () -> fliesOut(context));
		part("undirected", () -> withoutACamera(context));
		part("leap", () -> leapsOutOfTheLand(context));
		part("wide", () -> widens(context, false));
		part("flight", () -> {
			try (RealCore core = new RealCore(context, Film.setting())) {
				flight(context, core);
			}
		});
		part("orders", () -> refuses(context));
		part("lost", () -> withClock(context, ExportTest::losesTheCard));
		part("world", () -> withClock(context, ExportTest::fromTheOwnWorld));
		part("memory", () -> withClock(context, ExportTest::runsOutOfMemory));
		part("tried", () -> waitsForItsEncoder(context));
		part("land", () -> withClock(context, ExportTest::saysWhatIsMissing));
		// Sodium searches in its own way, and does not start itself if another mod has taken the place where the land is chosen.
		if (!net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("sodium")) {
			part("clash", () -> widens(context, true));
			part("searchmemory", () -> withClock(context, ExportTest::searchRunsOutOfMemory));
			part("blind", () -> withClock(context, ExportTest::endsWithoutLand));
		}
		// Only if it is asked for by name: whether a fault that comes once in many videos is there.
		if (Only.names(ExportTest.class, "often")) withClock(context, ExportTest::oftenInTheUsersGame);
		part("trouble", () -> withClock(context, ExportTest::survivesTheCore));
	}

	private static void part(String name, Runnable test) {
		if (!Only.leavesOut(ExportTest.class, name)) test.run();
	}

	private static void check(boolean fine, String what) {
		if (!fine) throw new AssertionError(what);
	}

	static void say(String text, Object... with) {
		LOG.info("RESULT {} export {}", ReplayTest.GRAPHICS, String.format(Locale.ROOT, text, with));
	}

	// ---- orders

	/** One video from its order to its end. */
	static final class Job {
		final ClientGameTestContext context;
		final RealCore core;
		final UUID id;
		JsonObject last;

		Job(ClientGameTestContext context, RealCore core, UUID scene, String settings) {
			this(context, core, core.ok("export_start", "--scene_ids", scene.toString(), "--settings", settings));
		}

		Job(ClientGameTestContext context, RealCore core, JsonObject answer) {
			this.context = context;
			this.core = core;
			JsonObject item = answer.getAsJsonArray("items").get(0).getAsJsonObject();
			check(item.has("job_id"), answer.toString());
			id = UUID.fromString(item.get("job_id").getAsString());
		}

		JsonObject look() {
			// An unfinished video has a field for its error, too.
			JsonObject answer = core.tool("export_status", "--job_id", id.toString());
			check(answer.has("state") || answer.has("items"), answer.toString());
			return last = answer.has("items") ? answer.getAsJsonArray("items").get(0).getAsJsonObject() : answer;
		}

		/** {@code export_pause} and the like. The answer is the video, with a field for its error. */
		void tell(String tool) {
			JsonObject answer = core.tool(tool, "--job_id", id.toString());
			check(answer.has("state"), tool + ": " + answer);
		}

		String state() {
			return last.get("state").getAsString();
		}

		long frames() {
			return last.get("frames_done").getAsLong();
		}

		/** Waits for one of these states, or for so many frames. */
		Job until(long frames, String... states) {
			long end = System.nanoTime() + 600_000_000_000L;
			while (true) {
				look();
				if (Arrays.asList(states).contains(state()) || frames() >= frames) return this;
				check(!state().equals("failed") && System.nanoTime() < end, "the video ended badly: " + last);
				context.waitTick();
			}
		}

		Path done() {
			until(Long.MAX_VALUE, "done");
			Film.find(core.data);
			return Path.of(last.getAsJsonArray("output_paths").get(0).getAsString());
		}
	}

	static String settings(int width, int height, double fps, String format, String more) {
		return String.format(Locale.ROOT, "{\"width\": %d, \"height\": %d, \"fps\": %s, \"format\": \"%s\"%s}", width, height, fps, format, more);
	}

	// ---- the clock

	private interface WithClock {
		void run(ClientGameTestContext context, RealCore core, ClockWorld clock);
	}

	private static void withClock(ClientGameTestContext context, WithClock test) {
		try (RealCore core = new RealCore(context, Film.setting())) {
			ClockWorld clock = ClockWorld.record(context, core);
			context.runOnClient(game -> game.options.save());
			WatchTest.tellHow(context);
			test.run(context, core, clock);
		}
	}

	/** Moves and turns all the time, and always sees the lamps. */
	private static void moves(TestScene scene, double seconds, boolean high) {
		double back = high ? -22 : 0;
		scene.track("camera", null, List.of(key(0, place(-3, -52, back - 2, 352, -4), "smooth"), key(seconds * 0.4, place(3, -49, back - 6, 8, 10), "smooth"), key(seconds, place(0, -52, back - 3, 0, 2), "smooth")));
		scene.track("roll", null, List.of(key(0, "-6", "linear"), key(seconds, "9", "linear")));
		scene.track("time_of_day", null, List.of(key(0, "6000", "hold")));
		scene.track("fov", null, List.of(key(0, "75", "smooth"), key(seconds, "66", "smooth")));
	}

	/** What the pictures and the sound of a finished video say. */
	private record Seen(int frames, int unreadable, int wrong, List<Integer> flashes, List<Integer> clicks, int samples, String first) {}

	/** The memory of a picture is used again two pictures later. If the game hears too early that the card is done, the land of a picture is drawn with the place of a later one. */
	private static void waitsForTheCard(ClientGameTestContext context, RealCore core, ClockWorld clock) {
		if (!ReplayTest.GRAPHICS.equals("vulkan")) return;
		ReplayTest.open(context, clock.recording);
		context.runOnClient(_ -> {
			Waits.asked = Waits.early = 0;
			ExportCheck.asks(Integer.getInteger("teseract.test.times", 1000));
		});
		long asked = context.computeOnClient(_ -> Waits.asked), early = context.computeOnClient(_ -> Waits.early);
		say("waits: %d times the game heard that the card is done, and %d times it was not", asked, early);
		check(asked > 1000 && early == 0, "the game does not wait for the card");
		ReplayTest.close(context);
	}

	/** Holds every picture against the core's cameras for these moments, and against the lamps. */
	private static Seen look(TestScene scene, ClockWorld clock, Path file, int width, int height, double fps, int count) {
		List<SpecCamera> cameras = new ArrayList<>();
		for (int from = 0; from < count; from += 200) cameras.addAll(scene.cameras(IntStream.range(from, Math.min(count, from + 200)).mapToDouble(i -> i / fps).toArray()));
		int[] codes = new int[count];
		int[] bad = {0, 0};
		String[] first = {""};
		Film film = new Film(file, width, height);
		int frames = film.frames((frame, pixels) -> {
			if (frame >= count) return;
			SpecCamera camera = cameras.get(frame);
			int tick = (int) Math.ceil(Math.min(camera.worldTick(), clock.codes.length - 1)), code = ClockWorld.read(camera, width, height, pixels);
			codes[frame] = code;
			if (code == -1) bad[0]++;
			else if (code != clock.codes[tick]) bad[1]++;
			else return;
			if (first[0].isEmpty()) first[0] = "frame " + frame + " says " + code + " and should say " + clock.codes[tick] + " for tick " + tick + ": " + ClockWorld.lamps(camera, width, height, pixels);
			if (bad[0] + bad[1] < 4) save(width, height, pixels, "bad-" + frame);
		});
		if (bad[0] + bad[1] > 0) first[0] += ", kept as " + keep(file);
		List<Integer> flashes = new ArrayList<>();
		for (int i = 1; i < Math.min(count, frames); i++) if (codes[i] >= 0 && codes[i - 1] >= 0 && (codes[i] >> ClockWorld.BITS & 1) == 1 && (codes[i - 1] >> ClockWorld.BITS & 1) == 0) flashes.add(i);
		float[] sound = film.sound();
		return new Seen(frames, bad[0], bad[1], flashes, Film.begins(sound, 0.01), sound.length / 2, first[0]);
	}

	/** The next run empties the folder of the tests. A video in which something is wrong stays beside it. */
	private static Path keep(Path file) {
		Path kept = Path.of(System.getProperty("teseract.test.dir", ".")).toAbsolutePath().normalize().getParent().resolveSibling("wrong-videos").resolve(System.currentTimeMillis() + "-" + file.getFileName());
		try {
			Files.createDirectories(kept.getParent());
			return Files.copy(file, kept);
		} catch (IOException e) {
			return Path.of("nothing, " + e);
		}
	}

	static void save(int width, int height, java.util.function.IntBinaryOperator pixels, String name) {
		int[] all = new int[width * height];
		for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) all[y * width + x] = pixels.applyAsInt(x, y);
		new Picture(width, height, all).save(PICTURES.resolve("export-" + name + ".png"));
	}

	/** Every flash has its click within one frame. Gives the largest distance in frames. */
	private static double together(Seen seen, double fps, String name) {
		check(!seen.flashes.isEmpty() && seen.flashes.size() == seen.clicks.size(), name + ": flashes in frames " + seen.flashes + ", clicks at samples " + seen.clicks);
		double farthest = 0;
		for (int i = 0; i < seen.flashes.size(); i++) farthest = Math.max(farthest, Math.abs(seen.clicks.get(i) / 48_000.0 * fps - seen.flashes.get(i)));
		check(farthest <= 1.02, name + ": a flash and its click are " + farthest + " frames apart: " + seen);
		return farthest;
	}

	private static void evenly(ClientGameTestContext context, RealCore core, ClockWorld clock) {
		TestScene scene = clock.scene(core::ok);
		moves(scene, 5, false);
		long since = System.nanoTime();
		Job job = new Job(context, core, scene.id, settings(1280, 720, 60, "mp4_h264", ""));
		Path file = job.done();
		double seconds = (System.nanoTime() - since) / 1e9;
		Seen seen = look(scene, clock, file, 1280, 720, 60, 300);
		say("clock: 5 seconds at 60 fps: %d pictures, %d samples; %d pictures with another tick, %d that cannot be read; the farthest click is %.2f frames from its flash; finished after %.1f s, with the start of a hidden game;%s", seen.frames, seen.samples, seen.wrong, seen.unreadable, together(seen, 60, "clock"), seconds,
				new Film(file, 1280, 720).about());
		check(seen.frames == 300 && Math.abs(seen.samples - 240_000) <= 1024 && seen.wrong == 0 && seen.unreadable == 0, seen.toString());
		// Without sound there is none in the file.
		Path silent = new Job(context, core, scene.id, settings(640, 360, 30, "mp4_h264", ", \"audio\": false")).done();
		check(!new Film(silent, 640, 360).about().contains("Audio"), "a video without sound has some");
	}

	private static void slowly(ClientGameTestContext context, RealCore core, ClockWorld clock) {
		TestScene scene = clock.scene(core::ok);
		moves(scene, 14, true);
		// A quarter of the speed, then nothing moves for two seconds, then as it was, then three times as fast.
		scene.track("speed", null, List.of(key(0, "1", "hold"), key(2, "0.25", "hold"), key(7, "0", "hold"), key(9, "1", "hold"), key(12, "3", "hold")));
		double fps = 23.976;
		int count = (int) Math.round(14 * fps);
		Path file = new Job(context, core, scene.id, settings(1080, 1920, fps, "mp4_h264", "")).done();
		Seen seen = look(scene, clock, file, 1080, 1920, fps, count);
		double farthest = together(seen, fps, "slow");
		int inside = 0;
		for (int click : seen.clicks) if (click > 7.05 * 48_000 && click < 9 * 48_000) inside++;
		say("slow: upright 1080x1920 at 23.976 fps, a quarter of the speed, frozen, and three times as fast: %d pictures, %d samples for %.3f s, %d wrong, %d unreadable; %d flashes, the farthest click %.2f frames away, %d clicks while frozen", seen.frames, seen.samples, count / fps, seen.wrong, seen.unreadable, seen.flashes.size(), farthest, inside);
		check(seen.frames == count && Math.abs(seen.samples - count / fps * 48_000) <= 1024 && seen.wrong == 0 && seen.unreadable == 0 && inside == 0, seen.toString());
	}

	private static void sizes(ClientGameTestContext context, RealCore core, ClockWorld clock) {
		TestScene near = clock.scene(core::ok), far = clock.scene(core::ok);
		moves(near, 1, false);
		// A narrow picture sees all lamps only from farther away.
		moves(far, 1, true);
		for (Object[] one : new Object[][] {{1920, 1080, 60.0, "mp4_h264"}, {3840, 2160, 60.0, "mp4_h265"}, {642, 1138, 24.0, "png_sequence"}, {7680, 4320, 5.0, "png_sequence"}}) {
			int width = (int) one[0], height = (int) one[1];
			double fps = (double) one[2];
			TestScene scene = width < height ? far : near;
			boolean files = one[3].equals("png_sequence");
			Job job = new Job(context, core, scene.id, settings(width, height, fps, (String) one[3], ""));
			Path file = job.done();
			int count = (int) Math.round(fps);
			if (files) {
				List<Path> all = pictures(file);
				check(all.size() == count, all.size() + " pictures");
				List<SpecCamera> cameras = scene.cameras(IntStream.range(0, count).mapToDouble(i -> i / fps).toArray());
				for (int i = 0; i < count; i++) {
					BufferedImage image = CameraTest.read(all.get(i));
					check(image.getWidth() == width && image.getHeight() == height && !image.getColorModel().hasAlpha(), all.get(i) + " is " + image);
					int code = ClockWorld.read(cameras.get(i), width, height, image::getRGB), tick = (int) Math.ceil(cameras.get(i).worldTick());
					check(code == clock.codes[tick], all.get(i) + " says " + code + " and not " + clock.codes[tick]);
				}
			} else {
				Seen seen = look(scene, clock, file, width, height, fps, count);
				check(seen.frames == count && seen.wrong == 0 && seen.unreadable == 0, width + "x" + height + ": " + seen);
			}
			say("sizes: %dx%d at %.0f fps as %s is right", width, height, fps, one[3]);
		}
	}

	/** The pictures of a sequence, in their order. */
	static List<Path> pictures(Path path) {
		Path folder = Files.isDirectory(path) ? path : path.getParent();
		try (var all = Files.list(folder)) {
			return all.filter(file -> file.toString().endsWith(".png")).sorted().toList();
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	static byte[] sound(Path path) {
		// Beside the folder with the pictures.
		Path folder = Files.isDirectory(path) ? path : path.toString().endsWith(".wav") ? path.resolveSibling(path.getFileName().toString().replace(".wav", "")) : path.getParent();
		try {
			return Files.readAllBytes(folder.resolveSibling(folder.getFileName() + ".wav"));
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	// ---- as if it had been made in one go

	/** Rain, creatures, a glider, a boat and smoke. Once in one go, and once with two pauses, the second time in a fresh game. */
	private static void goesOn(ClientGameTestContext context) {
		try (RealCore core = new RealCore(context, Film.setting())) {
			Story story = ReplayTest.life(context, core);
			context.runOnClient(game -> game.options.save());
			WatchTest.tellHow(context);
			TestScene scene = new TestScene(core::ok, story.id());
			scene.track("track_entity", "{\"target_uuid\": \"" + story.truths().firstEntry().getValue().creatures().entrySet().stream().filter(one -> one.getValue().kind().equals("player")).findFirst().orElseThrow().getKey() + "\", \"anchor\": \"head\", \"follow_rotation\": false}",
					List.of(key(0, "{\"offset\": [3, 3, -7]}", "linear"), key(24, "{\"offset\": [-5, 2, -6]}", "linear")));
			scene.track("camera", null, List.of(key(0, place(0, 0, 0, 0, 15), "linear"), key(24, place(0, 0, 0, 40, 15), "linear")));
			scene.track("speed", null, List.of(key(0, "1.4", "hold"), key(20, "0.5", "hold"), key(22, "0", "hold"), key(23, "1", "hold")));
			String settings = settings(640, 360, 20, "png_sequence", "");
			Path whole = new Job(context, core, scene.id, settings).done(), again = new Job(context, core, scene.id, settings).done();
			Job broken = new Job(context, core, scene.id, settings);
			List<Long> joints = new ArrayList<>();
			boolean isFresh = false;
			for (int from : new int[] {90, 300}) {
				broken.until(from, "done");
				broken.tell("export_pause");
				broken.until(Long.MAX_VALUE, "paused");
				joints.add(broken.look().get("frames_done").getAsLong());
				if (from == 300 && (isFresh = Only.mayEndByForce("export joint: gone on in a fresh game"))) {
					killHiddenGames(core);
					GameCore.until(context, "the core knows", () -> !core.ok("status").get("games").toString().contains("worker"));
				}
				broken.tell("export_resume");
			}
			Path parts = broken.done();
			double usual = compare(whole, again, "again", joints), later = compare(whole, parts, "joints", joints);
			byte[] a = sound(whole), b = sound(again), c = sound(parts);
			say("joint: 480 pictures and 24 s of sound, paused at frames %s, the second time gone on in %s: at most %.3f%% of the pixels of a picture differ from the video in one go, %.3f%% when it is just made again; the sound is the same to the last bit: %s, and when made again: %s", joints, isFresh ? "a fresh game" : "the same game", 100 * later, 100 * usual,
					Arrays.equals(a, c), Arrays.equals(a, b));
			check(joints.stream().allMatch(one -> one > 0 && one < 480) && joints.get(0) < joints.get(1), "paused too late: " + joints);
			check(a.length == 44 + 480 * 2400 * 4, a.length + " bytes of sound");
			int loud = 0;
			for (int i = 44; i + 1 < a.length; i += 2) if (Math.abs((short) (a[i] & 255 | a[i + 1] << 8)) > 300) loud++;
			check(loud > 10_000, "hardly a sound");
			check(Arrays.equals(a, b) && Arrays.equals(a, c), "the sound differs from sample " + (Arrays.mismatch(a, b) - 44) / 4 + " and " + (Arrays.mismatch(a, c) - 44) / 4);
			check(usual < LIKE && later < LIKE, "the pictures differ");
		}
	}

	private static double compare(Path one, Path other, String name, List<Long> joints) {
		List<Path> a = pictures(one), b = pictures(other);
		check(a.size() == 480 && b.size() == 480, a.size() + " and " + b.size() + " pictures");
		double[] all = IntStream.range(0, a.size()).parallel().mapToDouble(i -> picture(a.get(i)).difference(picture(b.get(i)))).toArray();
		double most = 0;
		int worst = 0;
		for (int i = 0; i < all.length; i++) {
			double now = all[i];
			if (now > most) worst = i;
			most = Math.max(most, now);
			if (now > LIKE / 2) say("  %s: picture %d: %.3f%%", name, i, 100 * now);
		}
		picture(a.get(worst)).save(PICTURES.resolve("export-" + name + "-a.png"));
		picture(b.get(worst)).save(PICTURES.resolve("export-" + name + "-b.png"));
		return most;
	}

	static Picture picture(Path file) {
		BufferedImage image = CameraTest.read(file);
		return new Picture(image.getWidth(), image.getHeight(), image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth()));
	}

	/** By the numbers that the core gives for them. */
	private static void killHiddenGames(RealCore core) {
		ProcessHandle own = core.process();
		List<ProcessHandle> games = own.descendants().filter(one -> one.info().command().orElse("").contains("java")).toList();
		check(!games.isEmpty(), "no hidden game to end");
		games.forEach(ProcessHandle::destroyForcibly);
		games.forEach(RealCore::awaitEnd);
	}

	private static String recorder(Story story) {
		return story.truths().firstEntry().getValue().creatures().entrySet().stream().filter(one -> one.getValue().kind().equals("player")).findFirst().orElseThrow().getKey().toString();
	}

	/**
	 * A camera that stands still sees more and more land, only because its angle of view grows. Each picture is held against one of a camera that has just come there. The recording stands still, too: whatever changes in it makes
	 * the game look for land again, and that would hide what is missing.
	 *
	 * <p>{@code clash}: the hidden game has another mod in the place where the land is chosen. It plays all the same. Only at the edges some land may be missing, and how much, this says.
	 */
	private static void widens(ClientGameTestContext context, boolean clash) {
		String name = clash ? "clash" : "wide";
		try (RealCore core = new RealCore(context, Film.setting())) {
			long[] changed = {0};
			Story story = WatchTest.towers(context, core, changed);
			context.runOnClient(game -> game.options.save());
			WatchTest.tellHow(context, clash ? new String[] {"-Dmisfit=land"} : new String[0]);
			double[] middle = new double[2];
			Replay replay = ReplayTest.open(context, story.id());
			WatchTest.moment(context, replay, 1);
			context.runOnClient(_ -> {
				middle[0] = ReplayCheck.self(replay).x() + 7;
				middle[1] = ReplayCheck.self(replay).z() + 7;
			});
			String there = place(middle[0], -45, middle[1], 45, 10), away = place(middle[0] + 30, -20, middle[1] + 30, 200, 30);
			double[] times = {0.05, 0.5, 0.9, 1.5};
			TestScene scene = new TestScene(core::ok, story.id()), other = new TestScene(core::ok, story.id());
			for (TestScene one : List.of(scene, other)) {
				core.ok("scene_set_range", "--scene_id", one.id.toString(), "--start_tick", Long.toString(changed[0] - 5));
				one.track("speed", null, List.of(key(0, "0", "hold")));
				one.track("fov", null, List.of(key(0, "30", "linear"), key(1, "110", "hold")));
			}
			scene.track("camera", null, List.of(key(0, there, "hold"), key(2, there, "hold")));
			other.track("camera", null, List.of(key(0, there, "hold"), key(0.1, away, "hold"), key(0.4, there, "hold"), key(0.6, away, "hold"), key(0.8, there, "hold"), key(1, away, "hold"), key(1.4, there, "hold")));
			ScenePlayer player = context.computeOnClient(_ -> new ScenePlayer(replay, Facts.CameraSource.scene(other.id)));
			List<Picture> right = new ArrayList<>();
			for (double time : times) {
				CameraTest.picture(context, replay, player, 0.3);
				right.add(CameraTest.picture(context, replay, player, time));
				right.getLast().save(PICTURES.resolve(name + "-" + (right.size() - 1) + "-right.png"));
			}
			context.runOnClient(_ -> player.close());
			ReplayTest.close(context);
			List<Path> video = pictures(new Job(context, core, scene.id, settings(right.getFirst().width(), right.getFirst().height(), 20, "png_sequence", "")).done());
			double worst = 0;
			for (int i = 0; i < times.length; i++) {
				Picture one = picture(video.get((int) Math.round(times[i] * 20)));
				one.save(PICTURES.resolve(name + "-" + i + "-video.png"));
				double apart = one.difference(right.get(i));
				worst = Math.max(worst, apart);
				say("%s: at %.2f s %.3f%% of the pixels of the video differ from what a camera sees that has just come there, %d colors", name, times[i], 100 * apart, one.colors());
			}
			if (clash) {
				check(read(core.data.resolve("workers").resolve("1.log")).contains(MisfitLand.TOLD), "nothing was in the way of the hidden game");
				List<Picture> hidden = PreviewTest.pictures(PreviewTest.ask(core, scene, name, right.getFirst().width(), right.getFirst().height(), times));
				for (int i = 0; i < times.length; i++) {
					double apart = hidden.get(i).difference(right.get(i));
					worst = Math.max(worst, apart);
					say("%s: at %.2f s %.3f%% of the pixels of the preview differ", name, times[i], 100 * apart);
				}
				check(worst < 0.05, "more is missing than land at the edges");
				return;
			}
			List<Picture> here = PreviewTest.same(context, core, story, scene, name, 0.1, times);
			for (int i = 0; i < times.length; i++) {
				double apart = here.get(i).difference(right.get(i));
				worst = Math.max(worst, apart);
				say("%s: at %.2f s %.3f%% of the pixels of the preview differ", name, times[i], 100 * apart);
			}
			check(worst < LIKE / 10, "land is missing at the edges");
		}
	}

	/** The camera flies out over the edge of the recorded land and looks back at it, and a wall appears there while it stands still. The user's game, a preview and the video show the same. */
	private static void fliesOut(ClientGameTestContext context) {
		try (RealCore core = new RealCore(context, Film.setting())) {
			long[] changed = {0};
			Story story = WatchTest.towers(context, core, changed);
			context.runOnClient(game -> game.options.save());
			WatchTest.tellHow(context);
			double[] middle = new double[2];
			Replay replay = ReplayTest.open(context, story.id());
			WatchTest.moment(context, replay, 1);
			context.runOnClient(_ -> {
				middle[0] = ReplayCheck.self(replay).x();
				middle[1] = ReplayCheck.self(replay).z() + 7;
			});
			ReplayTest.close(context);
			TestScene scene = new TestScene(core::ok, story.id());
			core.ok("scene_set_range", "--scene_id", scene.id.toString(), "--start_tick", Long.toString(changed[0] - 30));
			String out = place(middle[0] + 105, -40, middle[1], 90, 5);
			scene.track("camera", null, List.of(key(0, place(middle[0] + 45, -40, middle[1], 90, 5), "linear"), key(1, out, "hold"), key(3, out, "hold")));
			List<Picture> here = PreviewTest.same(context, core, story, scene, "outside", 0.005, 0.5, 1.2, 2.5);
			List<Path> video = pictures(new Job(context, core, scene.id, settings(here.getFirst().width(), here.getFirst().height(), 20, "png_sequence", "")).done());
			check(video.size() == 60, video.size() + " pictures");
			double[] times = {0.5, 1.2, 2.5};
			for (int i = 0; i < times.length; i++) {
				Picture one = picture(video.get((int) Math.round(times[i] * 20)));
				one.save(PICTURES.resolve("outside-" + i + "-video.png"));
				double apart = one.difference(here.get(i));
				say("outside: at %.1f s %.3f%% of the pixels of the video differ from the user's game, %d colors, the wall takes %.1f%%", times[i], 100 * apart, one.colors(), 100 * WatchTest.magenta(one));
				check(apart < LIKE && one.colors() > 100 && WatchTest.magenta(one) > 0.01 == (i == 2), "the video does not show the land from outside");
			}
		}
	}

	/**
	 * A video that begins far out of the land, right after somebody has looked at a later moment within it, and that leaps there again in the middle, while the search for land and its building take long. In this game, because only here a
	 * test can slow that down. The first pictures after each leap are the ones that would lack land.
	 */
	private static void leapsOutOfTheLand(ClientGameTestContext context) {
		try (RealCore core = new RealCore(context, Film.setting())) {
			long[] changed = {0};
			Story story = WatchTest.towers(context, core, changed);
			Replay replay = ReplayTest.open(context, story.id());
			WatchTest.moment(context, replay, 1);
			double[] middle = context.computeOnClient(_ -> new double[] {ReplayCheck.self(replay).x(), ReplayCheck.self(replay).z() + 7});
			String east = place(middle[0] + 125, -30, middle[1], 90, 10), west = place(middle[0] - 125, -30, middle[1], -90, 10), within = place(middle[0], -20, middle[1], 45, 20);
			TestScene scene = new TestScene(core::ok, story.id());
			core.ok("scene_set_range", "--scene_id", scene.id.toString(), "--start_tick", Long.toString(changed[0] - 10));
			scene.track("camera", null, List.of(key(0, east, "hold"), key(0.5, within, "hold"), key(1, west, "hold"), key(1.5, west, "hold")));
			scene.track("timelapse", null, List.of(key(0.5, Long.toString(changed[0] + 30), "linear"), key(0.9, Long.toString(changed[0] + 38), "linear")));
			scene.track("timelapse", null, List.of(key(1, Long.toString(changed[0] - 10), "linear"), key(1.4, Long.toString(changed[0] - 2), "linear")));
			ScenePlayer player = context.computeOnClient(_ -> new ScenePlayer(replay, Facts.CameraSource.scene(scene.id)));
			double[] times = {0, 0.05, 0.5, 1, 1.05};
			List<Picture> right = new ArrayList<>();
			for (double time : times) {
				CameraTest.picture(context, replay, player, 0.7);
				right.add(CameraTest.picture(context, replay, player, time));
				right.getLast().save(PICTURES.resolve("leap-" + (right.size() - 1) + "-right.png"));
			}
			CameraTest.picture(context, replay, player, 0.7);
			JsonObject args = TestScene.json("{\"scene_ids\": [\"" + scene.id + "\"], \"settings\": " + settings(right.getFirst().width(), right.getFirst().height(), 20, "png_sequence", "") + "}");
			Slow.search = 60;
			Slow.build = 40;
			var asked = context.computeOnClient(_ -> Core.client().tool("export_start", args));
			GameCore.until(context, "the order", asked::isDone);
			Job job = new Job(context, core, asked.join().getAsJsonObject());
			List<Path> video = pictures(job.done());
			Slow.search = Slow.build = 0;
			check(job.look().get("drawn_by").getAsString().equals("main") && (!job.last.has("note") || job.last.get("note").isJsonNull()), job.last.toString());
			double worst = 0;
			for (int i = 0; i < times.length; i++) {
				Picture one = picture(video.get((int) Math.round(times[i] * 20)));
				one.save(PICTURES.resolve("leap-" + i + "-video.png"));
				double apart = one.difference(right.get(i));
				worst = Math.max(worst, apart);
				say("leap: at %.2f s %.3f%% of the pixels of the video differ from a picture without hurry, %d colors", times[i], 100 * apart, one.colors());
				check(one.colors() > 100, "there is no land to compare");
			}
			context.runOnClient(_ -> player.close());
			ReplayTest.close(context);
			check(worst < LIKE / 10, "land is missing after a leap");
		} finally {
			Slow.search = Slow.build = 0;
		}
	}

	/** Into the nether, back, and a death, with pauses; and what is shown over the world: through the eyes of the recorder with the screen and the hands, and without. */
	private static void throughTheNether(ClientGameTestContext context) {
		try (RealCore core = new RealCore(context, Film.setting())) {
			Story story = ReplayTest.dimension(context, core);
			context.runOnClient(game -> game.options.save());
			WatchTest.tellHow(context);
			TestScene scene = new TestScene(core::ok, story.id());
			scene.track("track_entity", "{\"target_uuid\": \"" + recorder(story) + "\", \"anchor\": \"head\", \"follow_rotation\": false}", List.of(key(0, "{\"offset\": [2, 2, -5]}", "linear"), key(12, "{\"offset\": [-2, 2, -5]}", "linear")));
			String settings = settings(640, 360, 20, "png_sequence", "");
			Path whole = new Job(context, core, scene.id, settings).done();
			Job broken = new Job(context, core, scene.id, settings);
			List<Long> joints = new ArrayList<>();
			for (int from : new int[] {60, 150}) {
				broken.until(from, "done");
				broken.tell("export_pause");
				broken.until(Long.MAX_VALUE, "paused");
				joints.add(broken.look().get("frames_done").getAsLong());
				broken.tell("export_resume");
			}
			Path parts = broken.done();
			List<Path> a = pictures(whole), b = pictures(parts);
			check(a.size() == 240 && b.size() == 240, a.size() + " and " + b.size() + " pictures");
			double[] all = IntStream.range(0, 240).parallel().mapToDouble(i -> picture(a.get(i)).difference(picture(b.get(i)))).toArray();
			double most = Arrays.stream(all).max().orElseThrow();
			boolean sound = Arrays.equals(sound(whole), sound(parts));
			say("dimension: through the nether and a death with pauses at %s: at most %.3f%% of the pixels differ, the sound is the same: %s", joints, 100 * most, sound);
			check(most < LIKE && sound, "a pause leaves a trace");
			TestScene eyes = new TestScene(core::ok, story.id());
			eyes.track("time_of_day", null, List.of(key(0, "6000", "hold"), key(1, "6000", "hold")));
			Picture bare = picture(pictures(new Job(context, core, eyes.id, settings(1280, 720, 20, "png_sequence", "")).done()).get(10));
			Picture hud = picture(pictures(new Job(context, core, eyes.id, settings(1280, 720, 20, "png_sequence", ", \"show_hud\": true, \"show_hand\": true")).done()).get(10));
			bare.save(PICTURES.resolve("export-bare.png"));
			hud.save(PICTURES.resolve("export-hud.png"));
			say("dimension: with the screen and the hands %.1f%% of the pixels are different", 100 * bare.difference(hud));
			check(bare.difference(hud) > 0.01, "nothing is drawn over the world");
		}
	}

	/** A scene that nobody has directed, with only an in and an out point: both a preview and the video see it through the eyes of whoever recorded it. */
	private static void withoutACamera(ClientGameTestContext context) {
		try (RealCore core = new RealCore(context, "")) {
			Story story = ReplayTest.life(context, core);
			PreviewTest.prepare(context);
			TestScene scene = new TestScene(core::ok, story.id());
			core.ok("scene_set_range", "--scene_id", scene.id.toString(), "--in_point", "0", "--out_point", "8");
			List<Path> video = pictures(new Job(context, core, scene.id, settings(640, 360, 20, "png_sequence", "")).done());
			check(video.size() == 160, video.size() + " pictures");
			double[] times = {0.5, 3, 7};
			List<Picture> preview = PreviewTest.pictures(PreviewTest.ask(core, scene, "undirected", 640, 360, times));
			JsonArray cameras = core.ok("camera_at", "--scene_id", scene.id.toString(), "--t", "0.5,3,7").getAsJsonArray("items");
			UUID recorder = PreviewTest.recorder(story);
			for (int i = 0; i < times.length; i++) {
				Picture one = picture(video.get((int) Math.round(times[i] * 20)));
				one.save(PICTURES.resolve("undirected-" + i + ".png"));
				double apart = one.difference(preview.get(i));
				JsonObject camera = cameras.get(i).getAsJsonObject();
				JsonArray place = camera.getAsJsonArray("pos");
				var truth = story.truths().get(Math.round(times[i] * 20)).creatures().get(recorder);
				double off = Math.hypot(Math.hypot(place.get(0).getAsDouble() - truth.x(), place.get(1).getAsDouble() - truth.y() - truth.eyeHeight()), place.get(2).getAsDouble() - truth.z());
				say("undirected: at %.1f s %.3f%% of the pixels differ between preview and video, and the camera is %.3f blocks from the eyes of the player", times[i], 100 * apart, off);
				check(apart < LIKE, "the preview and the video are not the same");
				check(off < 0.5, "not the eyes of whoever recorded it: " + camera + " " + truth);
				check(one.colors() > 100, "the inside of a head, or nothing");
			}
		}
	}

	// ---- sounds

	/** The sound of a video as numbers from -1 to 1, left and right in turn. */
	private static float[] heard(Path video) {
		byte[] file = sound(video);
		var numbers = java.nio.ByteBuffer.wrap(file, 44, file.length - 44).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer();
		float[] all = new float[numbers.remaining()];
		for (int i = 0; i < all.length; i++) all[i] = numbers.get(i) / 32_768F;
		return all;
	}

	static double loud(float[] sound, double from, double to) {
		double sum = 0;
		int a = (int) (from * 48_000) * 2, b = Math.min(sound.length, (int) (to * 48_000) * 2);
		for (int i = a; i < b; i++) sum += sound[i] * sound[i];
		return Math.sqrt(sum / (b - a));
	}

	/** How loud the difference of two sounds is, in parts of the first one. {@code later} is in seconds: so much later the second one begins. */
	private static double apart(float[] a, float[] b, double later, double seconds) {
		int by = (int) Math.round(later * 48_000) * 2, count = (int) (seconds * 48_000) * 2;
		double sum = 0, all = 0;
		for (int i = 0; i < count; i++) {
			double one = a[i + by], other = b[i];
			sum += (one - other) * (one - other);
			all += one * one;
		}
		return Math.sqrt(sum / all);
	}

	/** Something small, for its sound. */
	static float[] listen(ClientGameTestContext context, RealCore core, TestScene scene, String more) {
		return heard(new Job(context, core, scene.id, settings(64, 36, 20, "png_sequence", more)).done());
	}

	/** Beside the jukebox, where it is as loud as it can be. */
	private static TestScene beside(RealCore core, UUID recording, int start, double seconds, String speed) {
		TestScene scene = new TestScene(core::ok, recording);
		core.ok("scene_set_range", "--scene_id", scene.id.toString(), "--start_tick", Integer.toString(start));
		scene.track("camera", null, List.of(key(0, place(0.5, -58, 1, 0, 20), "hold"), key(seconds, place(0.5, -58, 1, 0, 20), "hold")));
		scene.track("speed", null, List.of(key(0, speed, "hold")));
		return scene;
	}

	/** A song that was playing already, at other speeds, with the volume turned off, with music, and the long sounds of a flight. */
	private static void sounds(ClientGameTestContext context) {
		try (RealCore core = new RealCore(context, Film.setting())) {
			UUID id;
			try (var world = context.worldBuilder().create()) {
				world.getConnection().waitForChunksRender();
				for (String command : List.of("gamerule spawn_mobs false", "kill @e[type=!player]", "tp @p 0.5 -60 0.5 0 0", "setblock 0 -60 3 minecraft:jukebox", "item replace entity @p weapon.mainhand with minecraft:music_disc_cat")) world.getServer().runCommand(command);
				context.waitTicks(20);
				context.getInput().lookAt(new net.minecraft.core.BlockPos(0, -60, 3));
				context.waitTicks(2);
				context.getInput().pressKey(options -> options.keyUse);
				context.waitTicks(100);
				context.getInput().pressKey(teseract.record.RecordKeys.START);
				id = context.computeOnClient(_ -> teseract.record.Recording.id());
				context.waitTicks(400);
				context.getInput().pressKey(teseract.record.RecordKeys.START);
			}
			GameCore.until(context, "the recording is saved", () -> core.ok("recording_info", "--recording_id", id.toString()).get("state").getAsString().equals("finished"));
			context.runOnClient(game -> game.options.save());
			WatchTest.tellHow(context);
			float[] normal = listen(context, core, beside(core, id, 0, 10, "1"), ""), later = listen(context, core, beside(core, id, 60, 5, "1"), ""), slow = listen(context, core, beside(core, id, 0, 10, "0.2"), ""), frozen = listen(context, core, beside(core, id, 0, 5, "0"), "");
			double begin = loud(normal, 0, 0.1), all = loud(normal, 0, 8);
			say("sound: a song that was playing before the recording began: %.4f loud in the first tenth of a second, %.4f all the time; begun 3 s later in the recording it is the same song from there, %.2f%% apart; at a fifth of the speed it goes on as fast as ever, %.2f%% apart; also while the world is frozen, %.2f%%",
					begin, all, 100 * apart(normal, later, 3, 4), 100 * apart(normal, slow, 0, 8), 100 * apart(normal, frozen, 0, 4));
			check(all > 0.01 && begin > all / 20, "no song at the beginning");
			check(apart(normal, later, 3, 4) < 0.02 && apart(normal, slow, 0, 8) < 0.02 && apart(normal, frozen, 0, 4) < 0.02, "it is not the same song");
			// Two seconds, then 100 ticks further on in the recording, which is the same world.
			TestScene leaps = beside(core, id, 0, 6, "1");
			leaps.track("timelapse", null, List.of(key(2, "140", "linear"), key(5, "200", "linear")));
			float[] leapt = listen(context, core, leaps, "");
			double before = apart(normal, leapt, 0, 1.9), behind = loud(leapt, 2.1, 4.9), from = apart(Arrays.copyOfRange(normal, 7 * 96_000 + 9_600, 10 * 96_000), Arrays.copyOfRange(leapt, 2 * 96_000 + 9_600, 5 * 96_000), 0, 2.7);
			say("sound: a leap of 100 ticks after 2 s: the song is %.4f loud behind it and goes on from its new place, %.2f%% apart, before it %.2f%%", behind, 100 * from, 100 * before);
			check(before < 0.02 && behind > all / 4 && from < 0.02, "the song does not go on after a leap");
			float[] music = listen(context, core, beside(core, id, 0, 10, "1"), ", \"game_music\": true"), again = listen(context, core, beside(core, id, 0, 10, "1"), ", \"game_music\": true");
			say("sound: with the game's music it is %.1f%% apart from without, and the same each time: %s", 100 * apart(normal, music, 0, 8), Arrays.equals(music, again));
			check(apart(normal, music, 0, 8) > 0.02 && Arrays.equals(music, again), "the music");
			// The user has turned records off, and everything is off for the speakers.
			Replay replay = ReplayTest.open(context, id);
			float quiet = 0;
			for (float volume : new float[] {0, 1}) {
				context.runOnClient(game -> game.options.getSoundSourceOptionInstance(SoundSource.RECORDS).set((double) volume));
				TestScene scene = beside(core, id, 0, 5, "1");
				JsonObject args = TestScene.json("{\"scene_ids\": [\"" + scene.id + "\"], \"settings\": " + settings(64, 36, 20, "png_sequence", "") + "}");
				var asked = context.computeOnClient(_ -> Core.client().tool("export_start", args));
				GameCore.until(context, "the order", asked::isDone);
				Job job = new Job(context, core, asked.join().getAsJsonObject());
				float now = (float) loud(heard(job.done()), 0, 4);
				if (volume == 0) quiet = now;
				else check(now > 0.01 && quiet < now / 50, "records turned off: " + quiet + ", turned on: " + now);
				context.waitTicks(5);
			}
			say("sound: with the main volume at %.0f%%, records turned off by the user stay off (%.5f), turned on they are heard", 100 * context.computeOnClient(game -> game.options.getSoundSourceVolume(SoundSource.MASTER)), quiet);
			ReplayTest.close(context);
		}
	}

	/** In the user's game, where the test can look at what sounds: rain, the wind in the wings, a boat. And none of it in the game's own sounds. */
	private static void flight(ClientGameTestContext context, RealCore core) {
		boolean[] glided = {false}, rode = {false};
		long[] flight = {-1, -1};
		Story story = ReplayTest.record(context, core, "flight", world -> {
			var server = world.getServer();
			server.runCommand("weather rain");
			// Down a hill of rails in a cart, then into the air.
			for (int i = 0; i < 12; i++) server.runCommand("setblock 30 " + (-60 + (11 - i)) + " " + i + " minecraft:stone");
			for (int i = 0; i < 12; i++) server.runCommand("setblock 30 " + (-59 + (11 - i)) + " " + i + " minecraft:rail[shape=ascending_north]");
			for (int i = 12; i < 60; i++) server.runCommand("setblock 30 -60 " + i + " minecraft:rail");
			server.runCommand("tp @p 30.5 -46 0.5 0 0");
			server.runCommand("summon minecraft:minecart 30.5 -47.5 0.5 {Tags:[\"ride\"],Motion:[0.0d,0.0d,0.4d]}");
			context.waitTicks(2);
			server.runCommand("ride @p mount @e[tag=ride,limit=1]");
			for (int i = 0; i < 60; i++) {
				context.waitTick();
				rode[0] |= context.computeOnClient(game -> game.player.getVehicle() != null && game.player.getVehicle().getDeltaMovement().horizontalDistance() > 0.05);
			}
			server.runCommand("ride @p dismount");
			server.runCommand("item replace entity @p armor.chest with minecraft:elytra");
			server.runCommand("tp @p 0 40 0 0 20");
			for (int i = 0; i < 100; i++) {
				boolean flies = context.computeOnClient(game -> game.player.isFallFlying());
				glided[0] |= flies;
				if (flies) {
					flight[1] = context.computeOnClient(_ -> teseract.record.Recording.ticks());
					if (flight[0] < 0) flight[0] = flight[1];
				}
				if (!flies && i % 4 == 3 && i < 60) context.getInput().holdKeyFor(options -> options.keyJump, 2);
				else context.waitTick();
			}
		});
		check(glided[0] && rode[0], "no flight or no ride in the recording: " + glided[0] + ", " + rode[0]);
		ReplayTest.open(context, story.id());
		TestScene scene = new TestScene(core::ok, story.id());
		scene.track("track_entity", "{\"target_uuid\": \"" + story.truths().firstEntry().getValue().creatures().entrySet().stream().filter(one -> one.getValue().kind().equals("player")).findFirst().orElseThrow().getKey() + "\", \"anchor\": \"head\", \"follow_rotation\": false}",
				List.of(key(0, "{\"offset\": [2, 1, -3]}", "linear"), key(story.truths().size() / 20.0 - 0.5, "{\"offset\": [2, 1, -4]}", "linear")));
		JsonObject args = TestScene.json("{\"scene_ids\": [\"" + scene.id + "\"], \"settings\": " + settings(320, 180, 20, "png_sequence", "") + "}");
		var asked = context.computeOnClient(_ -> Core.client().tool("export_start", args));
		GameCore.until(context, "the order", asked::isDone);
		Job job = new Job(context, core, asked.join().getAsJsonObject());
		java.util.Map<String, Float> heard = new java.util.TreeMap<>();
		List<String> speakers = new ArrayList<>();
		context.runOnClient(game -> FrameWatch.after = () -> {
			teseract.export.ExportCheck.sounding().forEach((name, volume) -> heard.merge(name, volume, Math::max));
			if (game.gui.screen() != null && game.gui.screen().getClass().getSimpleName().equals("ExportScreen")) ((SpeakersAccess) ((SoundsAccess) game.getSoundManager()).teseract$engine()).teseract$playing().keySet().stream().filter(one -> one.getSource() != SoundSource.UI).forEach(one -> speakers.add(one.getIdentifier().getPath()));
		});
		job.done();
		context.runOnClient(_ -> FrameWatch.after = null);
		say("sound: heard in the video of a ride and a flight in the rain: %s; given to the speakers meanwhile: %s", heard, speakers);
		check(heard.getOrDefault("item.elytra.flying", 0F) > 0 && heard.containsKey("weather.rain") && heard.getOrDefault("entity.minecart.riding", 0F) > 0, "something was not heard");
		check(speakers.isEmpty(), "the speakers got something");
		leapsInTheAir(context, core, story, flight[0], flight[1]);
		ReplayTest.close(context);
	}

	/** From the middle of the flight to 50 ticks later. The wind blows on. */
	private static void leapsInTheAir(ClientGameTestContext context, RealCore core, Story story, long first, long last) {
		check(last - first > 85, "a flight from " + first + " to " + last);
		TestScene scene = new TestScene(core::ok, story.id());
		core.ok("scene_set_range", "--scene_id", scene.id.toString(), "--start_tick", Long.toString(first + 15));
		scene.track("track_entity", "{\"target_uuid\": \"" + recorder(story) + "\", \"anchor\": \"head\", \"follow_rotation\": false}", List.of(key(0, "{\"offset\": [2, 1, -3]}", "linear"), key(1.5, "{\"offset\": [2, 1, -4]}", "linear")));
		long there = first + 75;
		scene.track("timelapse", null, List.of(key(0.5, Long.toString(there), "linear"), key(1, Long.toString(there + 5), "linear")));
		JsonObject args = TestScene.json("{\"scene_ids\": [\"" + scene.id + "\"], \"settings\": " + settings(320, 180, 20, "png_sequence", "") + "}");
		var asked = context.computeOnClient(_ -> Core.client().tool("export_start", args));
		GameCore.until(context, "the order", asked::isDone);
		Job job = new Job(context, core, asked.join().getAsJsonObject());
		java.util.Map<Boolean, Float> wind = new java.util.TreeMap<>();
		context.runOnClient(_ -> FrameWatch.after = () -> {
			Float now = teseract.export.ExportCheck.sounding().get("item.elytra.flying");
			// In the frame of the leap itself, what ends is still there.
			double time = Replays.isOn() ? Replays.shown().time() : there;
			if (now != null && (time < there || time > there + 2)) wind.merge(time > there, now, Math::max);
		});
		job.done();
		context.runOnClient(_ -> FrameWatch.after = null);
		say("sound: the wind of the wings before a leap in the air and after it: %s", wind);
		check(wind.getOrDefault(false, 0F) > 0 && wind.getOrDefault(true, 0F) > 0, "the wind stops at a leap");
	}

	// ---- orders that go wrong

	private static String order(String recording, long first, long total) {
		return "{\"type\": \"export_begin\", \"by\": \"human\", \"order\": {\"job_id\": \"" + new UUID(7, 7) + "\", \"recording_id\": \"" + recording + "\", \"settings\": " + settings(64, 36, 20, "png_sequence", ", \"show_hud\": false, \"show_hand\": false, \"show_nametags\": false, \"audio\": false, \"game_music\": false, \"bitrate_mbps\": null")
				+ ", \"start\": 0.0, \"first_frame\": " + first + ", \"frames_total\": " + total + ", \"ring\": {\"path\": \"" + teseract.core.DataFolder.find().resolve("link").resolve("none.frames").toString().replace("\\", "\\\\") + "\", \"generation\": 5, \"width\": 64, \"height\": 36, \"slots\": 3, \"first_slot\": 4096, \"slot_step\": 16384, \"pixels_at\": 4096, \"file_size\": 65536}, \"sound\": null}}";
	}

	/** A pretend core that orders what cannot be. */
	private static void refuses(ClientGameTestContext context) {
		try (GameCore core = GameCore.start(context, "export-orders", "")) {
			String screen = context.computeOnClient(game -> String.valueOf(game.gui.screen()));
			core.core.send("{\"type\": \"export_cancel\", \"job_id\": \"" + new UUID(1, 1) + "\"}");
			JsonObject said = core.await("an answer to a cancellation of nothing", one -> one.is("export_state")).head();
			check(said.get("state").getAsString().equals("cancelled") && said.get("job_id").getAsString().equals(new UUID(1, 1).toString()), said.toString());
			String wrong = core.ask(order(new UUID(1, 2).toString(), 9, 9)).toString(), unknown = core.ask(order(new UUID(1, 2).toString(), 0, 9)).toString();
			check(wrong.contains("invalid_argument") && unknown.contains("not_found"), wrong + " and " + unknown);
			long before = core.core.count(one -> one.is("export_state"));
			core.core.send("{\"type\": \"export_cancel\", \"job_id\": \"" + new UUID(7, 7) + "\"}");
			core.until("the answer after a refusal", () -> core.core.count(one -> one.is("export_state")) > before);
			JsonObject last = core.core.heard("export_state").getLast().head();
			check(last.get("generation").getAsLong() == 5 && last.get("state").getAsString().equals("cancelled"), last.toString());
			// The user ordered it, so the user hears that nothing comes of it, and is back with one click.
			GameCore.until(context, "the user hears of it", () -> isThere(context, "teseract.export.button.back"));
			shot(context, "user-refused");
			context.clickScreenButton("teseract.export.button.back");
			context.waitTicks(3);
			String now = context.computeOnClient(game -> String.valueOf(game.gui.screen()));
			check(now.equals(screen) && !context.computeOnClient(_ -> Replays.isOn()), "a refused order leaves something behind: " + now + " instead of " + screen);
			say("orders: wrong ones are refused, the user hears of it, a cancellation is answered in any case, and nothing is left");
		}
	}

	/** The core stands still for a while, and then it is killed. In the user's game. */
	private static void survivesTheCore(ClientGameTestContext context, RealCore core, ClockWorld clock) {
		Replay replay = ReplayTest.open(context, clock.recording);
		TestScene scene = clock.scene(core::ok);
		moves(scene, 5, false);
		State state = context.computeOnClient(game -> State.of(game, replay));
		if (!System.getProperty("os.name").startsWith("Windows")) goesWithoutAnAnswer(context, core, clock, scene);
		GameCore.until(context, "all is as it was", () -> context.computeOnClient(_ -> replay.isShown()));
		JsonObject args = TestScene.json("{\"scene_ids\": [\"" + scene.id + "\"], \"settings\": " + settings(1280, 720, 60, "mp4_h264", "") + "}");
		var asked = context.computeOnClient(_ -> Core.client().tool("export_start", args));
		GameCore.until(context, "the order", asked::isDone);
		Job job = new Job(context, core, asked.join().getAsJsonObject());
		job.until(30, "done");
		String stood = "not tried here";
		if (!System.getProperty("os.name").startsWith("Windows")) {
			signal(core.process(), "-STOP");
			StandInCore.sleep(300);
			context.waitTicks(5);
			long since = System.nanoTime();
			context.waitTicks(20);
			double each = (System.nanoTime() - since) / 20e6;
			context.runOnClient(game -> check(game.gui.screen().getClass().getSimpleName().equals("ExportScreen"), "the screen is gone"));
			signal(core.process(), "-CONT");
			stood = String.format(Locale.ROOT, "while the core stood still, the window went on with %.0f ms for each round", each);
			check(each < 200, stood);
		}
		job.until(60, "done");
		core.killAndReturn();
		Raw raw = new Raw(scene, clock);
		GameCore.until(context, "the screen says so", () -> context.computeOnClient(game -> game.gui.screen() != null && game.gui.screen().getClass().getSimpleName().equals("ExportScreen")));
		context.waitTicks(10);
		shot(context, "user-lost");
		job.look();
		String after = job.state();
		long kept = job.frames();
		check(!after.equals("done"), "it was done too early");
		context.clickScreenButton("teseract.export.button.resume");
		Path file = job.done();
		raw.close();
		GameCore.until(context, "all is as it was", () -> context.computeOnClient(_ -> replay.isShown()));
		context.waitTicks(20);
		State last = context.computeOnClient(game -> State.of(game, replay));
		check(last.equals(state), "something is not as it was: " + last + ", not " + state);
		Seen seen = look(scene, clock, file, 1280, 720, 60, 300);
		say("trouble: %s; the core was killed, afterwards the video was %s at %d frames; gone on: %d pictures, %d wrong, %d unreadable, click and flash %.2f frames apart", stood, after, kept, seen.frames, seen.wrong, seen.unreadable, together(seen, 60, "trouble"));
		check(seen.frames == 300 && seen.wrong == 0 && seen.unreadable == 0 && Math.abs(seen.samples - 240_000) <= 1024, seen + "; wrong as drawn: [" + raw.wrong() + "]");
		ReplayTest.close(context);
	}

	/** The graphics card of the hidden game gives up in the middle. The core goes on in the next game. */
	private static void losesTheCard(ClientGameTestContext context, RealCore core, ClockWorld clock) {
		TestScene scene = clock.scene(core::ok);
		moves(scene, 5, false);
		Job job = new Job(context, core, scene.id, settings(1280, 720, 60, "mp4_h264", ""));
		job.until(60, "done");
		check(!job.state().equals("done"), "done too early");
		Path sign = core.data.resolve("workers").resolve("1").resolve(FrameWatch.LOSE);
		try {
			Files.writeString(sign, "");
			GameCore.until(context, "the game is gone", () -> !core.ok("status").get("games").toString().contains("worker"));
			Files.deleteIfExists(sign);
			Seen seen = look(scene, clock, job.done(), 1280, 720, 60, 300);
			say("lost: the graphics card gave up in the middle, and the core went on by itself in another game: %d pictures, %d wrong, %d unreadable", seen.frames, seen.wrong, seen.unreadable);
			check(seen.frames == 300 && seen.wrong == 0 && seen.unreadable == 0, seen.toString());
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	private static void oftenInTheUsersGame(ClientGameTestContext context, RealCore core, ClockWorld clock) {
		Replay replay = ReplayTest.open(context, clock.recording);
		TestScene scene = clock.scene(core::ok);
		moves(scene, 5, false);
		List<String> bad = new ArrayList<>();
		int times = Integer.getInteger("teseract.test.times", 40);
		context.runOnClient(_ -> Waits.asked = Waits.early = 0);
		try (Raw raw = new Raw(scene, clock)) {
			for (int i = 0; i < times; i++) {
				Path file = order(context, core, scene, settings(1280, 720, 60, "mp4_h264", "")).done();
				Seen seen = look(scene, clock, file, 1280, 720, 60, 300);
				String drawn = raw.wrong();
				if (seen.unreadable + seen.wrong > 0 || !drawn.isEmpty()) bad.add("video " + (i + 1) + ", wrong as drawn: [" + drawn + "], and in the video: " + seen);
				raw.film(file);
				GameCore.until(context, "all is as it was", () -> context.computeOnClient(_ -> replay.isShown()));
			}
			say("often: how clearly the clock can be read, at worst as drawn %s, in the videos %s", worst(raw.drawn), worst(raw.film));
		}
		say("often: %d videos in the user's game, not right: %s", times, bad);
		long asked = context.computeOnClient(_ -> Waits.asked), early = context.computeOnClient(_ -> Waits.early);
		say("often: %d times the game heard that the card is done, and %d times it was not", asked, early);
		check(bad.isEmpty() && early == 0, bad.toString());
		ReplayTest.close(context);
	}

	/**
	 * Reads the clock on the pictures of this game before the core has them, for a video of 1280x720 with 300 frames at 60 fps. So a wrong picture in a video says where it went wrong: if it is not wrong here, the
	 * encoder or the way there did it. What is wrong is kept as it was drawn, because the video does not have that any more.
	 */
	private static final class Raw implements AutoCloseable {
		private static final int WIDTH = 1280, HEIGHT = 720, COUNT = 300;
		private final List<SpecCamera> cameras = new ArrayList<>();
		private final ClockWorld clock;
		/** How clearly the lamps could be read at worst on every picture: as it was drawn, and in the finished videos. */
		final double[] drawn = new double[COUNT], film = new double[COUNT];
		private final List<String> wrong = java.util.Collections.synchronizedList(new ArrayList<>());

		Raw(TestScene scene, ClockWorld clock) {
			this.clock = clock;
			for (int from = 0; from < COUNT; from += 100) cameras.addAll(scene.cameras(IntStream.range(from, from + 100).mapToDouble(i -> i / 60.0).toArray()));
			java.util.Arrays.fill(drawn, 1);
			java.util.Arrays.fill(film, 1);
			ExportCheck.watch(this::sees);
		}

		private void sees(int frame, java.nio.ByteBuffer data) {
			int start = data.position();
			// The lowest row comes first.
			java.util.function.IntBinaryOperator pixels = (x, y) -> {
				int at = start + ((HEIGHT - 1 - y) * WIDTH + x) * 4;
				return (data.get(at) & 255) << 16 | (data.get(at + 1) & 255) << 8 | data.get(at + 2) & 255;
			};
			SpecCamera camera = cameras.get(frame);
			drawn[frame] = Math.min(drawn[frame], ClockWorld.clear(camera, WIDTH, HEIGHT, pixels));
			int code = ClockWorld.read(camera, WIDTH, HEIGHT, pixels), should = clock.codes[(int) Math.ceil(Math.min(camera.worldTick(), clock.codes.length - 1))];
			if (code == should) return;
			wrong.add("frame " + frame + " says " + code + " and should say " + should + ": " + ClockWorld.lamps(camera, WIDTH, HEIGHT, pixels));
			save(WIDTH, HEIGHT, pixels, "raw-" + frame + "-" + System.currentTimeMillis());
		}

		/** What was wrong since the last time, or empty. */
		String wrong() {
			String all = String.join("; ", wrong);
			wrong.clear();
			return all;
		}

		/** The same for the finished video. */
		void film(Path file) {
			new Film(file, WIDTH, HEIGHT).frames((frame, pixels) -> film[frame] = Math.min(film[frame], ClockWorld.clear(cameras.get(frame), WIDTH, HEIGHT, pixels)));
		}

		@Override
		public void close() {
			ExportCheck.watch(null);
		}
	}

	/** The five frames that are the hardest to read. */
	private static String worst(double[] clear) {
		return IntStream.range(0, clear.length).boxed().sorted(java.util.Comparator.comparingDouble(i -> clear[i])).limit(5).map(i -> String.format(Locale.ROOT, "%.2f in frame %d", clear[i], i)).toList().toString();
	}

	private static Job order(ClientGameTestContext context, RealCore core, TestScene scene, String settings) {
		JsonObject args = TestScene.json("{\"scene_ids\": [\"" + scene.id + "\"], \"settings\": " + settings + "}");
		var asked = context.computeOnClient(_ -> Core.client().tool("export_start", args));
		GameCore.until(context, "the order", asked::isDone);
		return new Job(context, core, asked.join().getAsJsonObject());
	}

	private static String screen(ClientGameTestContext context) {
		return context.computeOnClient(game -> game.gui.screen() == null ? "none" : game.gui.screen().getClass().getSimpleName());
	}

	/** The user orders a video while playing. Whatever comes of it, the user hears of it, although the world is gone. */
	private static void fromTheOwnWorld(ClientGameTestContext context, RealCore core, ClockWorld clock) {
		TestScene scene = clock.scene(core::ok);
		moves(scene, 5, false);
		String settings = settings(640, 360, 60, "mp4_h264", "");
		var world = context.worldBuilder().create();
		world.getConnection().waitForChunksRender();
		// Somebody calls it off while the question is there. A question that nobody asks any more goes away.
		Job off = order(context, core, scene, settings);
		context.waitForScreen(net.minecraft.client.gui.screens.ConfirmScreen.class);
		// As the editor does it. An AI may not.
		JsonObject which = TestScene.json("{\"job_id\": \"" + off.id + "\"}");
		var called = context.computeOnClient(_ -> Core.client().tool("export_cancel", which));
		GameCore.until(context, "the cancellation", called::isDone);
		GameCore.until(context, "the question goes", () -> screen(context).equals("none"));
		check(context.computeOnClient(game -> game.hasSingleplayerServer()) && context.computeOnClient(_ -> teseract.core.Corner.texts()).stream().anyMatch(text -> text.contains("called off")), "the user is still playing, and hears why the question went");
		// The core dies while the question is there. Nobody leaves a world for a video that cannot begin.
		Job lost = order(context, core, scene, settings);
		context.waitForScreen(net.minecraft.client.gui.screens.ConfirmScreen.class);
		core.kill();
		GameCore.until(context, "the question goes with the core", () -> screen(context).equals("none"));
		core.connected();
		context.waitTicks(20);
		check(screen(context).equals("none") && context.computeOnClient(game -> game.hasSingleplayerServer()), "the user is still playing: " + screen(context));
		lost.until(Long.MAX_VALUE, "failed");
		// An AI may not throw it away.
		var away = context.computeOnClient(_ -> Core.client().tool("export_delete", TestScene.json("{\"job_id\": \"" + lost.id + "\"}")));
		GameCore.until(context, "the video is thrown away", away::isDone);
		// No is no, and needs no explanation.
		Job no = order(context, core, scene, settings);
		context.waitForScreen(net.minecraft.client.gui.screens.ConfirmScreen.class);
		context.clickScreenButton("teseract.replay.leave.no");
		no.until(Long.MAX_VALUE, "failed");
		context.waitTicks(50);
		check(screen(context).equals("none") && context.computeOnClient(game -> game.hasSingleplayerServer()), "the user said no and sees " + screen(context));
		Job job = order(context, core, scene, settings);
		context.waitForScreen(net.minecraft.client.gui.screens.ConfirmScreen.class);
		context.clickScreenButton("teseract.replay.leave.yes");
		GameCore.until(context, "the video begins", () -> screen(context).equals("ExportScreen"));
		job.until(40, "done");
		context.clickScreenButton("teseract.export.button.pause");
		job.until(Long.MAX_VALUE, "paused");
		long at = job.frames();
		GameCore.until(context, "it says that it is paused", () -> screen(context).equals("ExportScreen") && isThere(context, "teseract.export.button.resume"));
		// Another video is in front, so this one only waits when it is told to go on. The user can go back meanwhile.
		Runnable[] free = {null};
		context.runOnClient(_ -> teseract.export.Exports.gate((_, _, then) -> {
			free[0] = then::yes;
			return () -> {};
		}));
		Job first = order(context, core, scene, settings);
		GameCore.until(context, "the one in front", () -> free[0] != null);
		context.runOnClient(_ -> teseract.export.Exports.gate((_, _, then) -> {
			then.yes();
			return () -> {};
		}));
		context.clickScreenButton("teseract.export.button.resume");
		GameCore.until(context, "a way back while it waits", () -> isThere(context, "teseract.export.button.back"));
		shot(context, "waits");
		check(List.of("queued", "running").contains(job.look().get("state").getAsString()), "it is in line: " + job.last);
		var gone = context.computeOnClient(_ -> Core.client().tool("export_cancel", TestScene.json("{\"job_id\": \"" + first.id + "\"}")));
		GameCore.until(context, "the one in front is gone", gone::isDone);
		job.until(at + 10, "done");
		context.clickScreenButton("teseract.export.button.pause");
		job.until(Long.MAX_VALUE, "paused");
		GameCore.until(context, "paused again", () -> isThere(context, "teseract.export.button.resume"));
		// What is done is not thrown away with one click.
		context.clickScreenButton("teseract.export.button.cancel");
		context.waitTicks(3);
		check(isThere(context, "teseract.export.button.cancel.yes") && job.look().get("state").getAsString().equals("paused"), "no question before all is gone");
		context.clickScreenButton("teseract.export.button.cancel.no");
		context.waitTicks(3);
		context.clickScreenButton("teseract.export.button.resume");
		Seen seen = look(scene, clock, job.done(), 640, 360, 60, 300);
		check(seen.frames == 300 && seen.wrong == 0, seen.toString());
		GameCore.until(context, "the title screen", () -> screen(context).equals("TitleScreen"));
		check(context.computeOnClient(_ -> teseract.core.Corner.texts()).stream().anyMatch(text -> text.contains("All pictures")), "nobody says that it is done");
		// And a paused one that really is cancelled.
		Job last = order(context, core, scene, settings);
		last.until(40, "done");
		context.clickScreenButton("teseract.export.button.pause");
		last.until(Long.MAX_VALUE, "paused");
		GameCore.until(context, "it says that it is paused", () -> isThere(context, "teseract.export.button.resume"));
		context.clickScreenButton("teseract.export.button.cancel");
		context.waitTicks(3);
		context.clickScreenButton("teseract.export.button.cancel.yes");
		last.until(Long.MAX_VALUE, "cancelled");
		GameCore.until(context, "the title screen", () -> screen(context).equals("TitleScreen"));
		say("world: ordered while playing: called off during the question, refused, paused at %d and gone on, and cancelled only after a question; the user heard of each", at);
	}

	private static boolean isThere(ClientGameTestContext context, String button) {
		return context.computeOnClient(game -> game.gui.screen() != null && game.gui.screen().children().stream().anyMatch(one -> one instanceof net.minecraft.client.gui.components.AbstractWidget widget && widget.getMessage().equals(net.minecraft.network.chat.Component.translatable(button))));
	}

	/** Without memory a hidden game is of no use any more. It gives everything back and ends, and the next one makes the rest at once. */
	private static void runsOutOfMemory(ClientGameTestContext context, RealCore core, ClockWorld clock) {
		TestScene scene = clock.scene(core::ok);
		moves(scene, 5, false);
		Job job = new Job(context, core, scene.id, settings(1280, 720, 60, "mp4_h264", ""));
		job.until(60, "done");
		check(!job.state().equals("done"), "done too early");
		long before = hiddenGames(core);
		Path folder = core.data.resolve("workers").resolve("1"), sign = folder.resolve(FrameWatch.EMPTY), log = folder.resolve("logs").resolve("latest.log");
		String[] left = {""};
		try {
			Files.writeString(sign, "");
			long since = System.nanoTime();
			// The next game has the same folder, and begins its log anew.
			GameCore.until(context, "the game ends", () -> {
				read(log).lines().filter(line -> line.contains("left after a lack of memory")).findFirst().ifPresent(line -> left[0] = line);
				return !left[0].isEmpty();
			});
			Files.delete(sign);
			check(left[0].endsWith("[]"), left[0]);
			Seen seen = look(scene, clock, job.done(), 1280, 720, 60, 300);
			long more = hiddenGames(core) - before;
			double seconds = (System.nanoTime() - since) / 1e9;
			say("memory: a hidden game had none, gave everything back and ended; the core went on by itself: %d pictures, %d wrong, with %d more game, %.0f s later", seen.frames, seen.wrong, more, seconds);
			check(seen.frames == 300 && seen.wrong == 0 && more == 1 && seconds < 90, seen + ", " + more + " more games, " + seconds + " s");
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	/** How many have come since the core began. */
	private static long hiddenGames(RealCore core) {
		return read(core.data.resolve("logs").resolve("core.log")).lines().filter(line -> line.contains("connected: the worker game")).count();
	}

	private static String read(Path file) {
		try {
			return Files.exists(file) ? Files.readString(file) : "";
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	/** The first encoder hangs for a while. The game is let go meanwhile, but the person stays at the video, reads why, and it begins by itself. */
	private static void waitsForItsEncoder(ClientGameTestContext context) {
		if (System.getProperty("os.name").startsWith("Windows")) {
			say("tried: NOT CHECKED here, the program that hangs is a script for sh");
			return;
		}
		Path real = Film.program(), folder = PICTURES.resolveSibling("hangs-first").toAbsolutePath(), slow = folder.resolve("ffmpeg"), sign = folder.resolve("hung");
		try {
			Files.createDirectories(folder);
			Files.deleteIfExists(sign);
			Files.writeString(slow, "#!/bin/sh\ncase \"$*\" in *rawvideo*) [ -e '" + sign + "' ] || { sleep 9; touch '" + sign + "'; };; esac\nexec '" + real + "' \"$@\"\n");
			check(slow.toFile().setExecutable(true), "a script that can be run");
		} catch (IOException e) {
			throw new AssertionError(e);
		}
		try (RealCore core = new RealCore(context, "ffmpeg_path = '" + slow + "'\n")) {
			ClockWorld clock = ClockWorld.record(context, core);
			TestScene scene = clock.scene(core::ok);
			moves(scene, 5, false);
			Job job = order(context, core, scene, settings(1280, 720, 60, "mp4_h264", ""));
			GameCore.until(context, "the screen of the video", () -> screen(context).equals("ExportScreen"));
			java.util.Set<String> screens = new java.util.TreeSet<>();
			boolean[] waited = {false};
			GameCore.until(context, "the video begins again", () -> {
				screens.add(screen(context));
				if (!waited[0] && isThere(context, "teseract.export.button.back")) {
					waited[0] = true;
					check(!Files.exists(sign) && job.look().get("state").getAsString().equals("running"), "it waits: " + job.last);
					shot(context, "user-tried");
				}
				return Files.exists(sign) && job.look().get("frames_done").getAsLong() > 20;
			});
			screens.add(screen(context));
			// When it begins again on a busy computer, the recording may take long enough to load for its own screen to show, which has a way out as well.
			screens.remove("Opening");
			check(waited[0] && screens.equals(java.util.Set.of("ExportScreen")), "the person was at " + screens + ", and read why it waits: " + waited[0]);
			Seen seen = look(scene, clock, job.done(), 1280, 720, 60, 300);
			say("tried: an encoder that hangs for 9 s: the person stayed at the video, read that it waits, and it began by itself: %d pictures, %d wrong", seen.frames, seen.wrong);
			check(seen.frames == 300 && seen.wrong == 0 && seen.unreadable == 0, seen.toString());
			GameCore.until(context, "the title screen", () -> screen(context).equals("TitleScreen"));
		}
	}

	/** A full memory in the search for land is told like any other. */
	private static void searchRunsOutOfMemory(ClientGameTestContext context, RealCore core, ClockWorld clock) {
		TestScene scene = clock.scene(core::ok);
		moves(scene, 5, false);
		Job job = new Job(context, core, scene.id, settings(1280, 720, 60, "mp4_h264", ""));
		job.until(60, "done");
		check(!job.state().equals("done"), "done too early");
		long before = hiddenGames(core);
		Path sign = core.data.resolve("workers").resolve("1").resolve(FrameWatch.SEARCH_EMPTY);
		try {
			Files.writeString(sign, "");
		} catch (IOException e) {
			throw new AssertionError(e);
		}
		Seen seen = look(scene, clock, job.done(), 1280, 720, 60, 300);
		check(!Files.exists(sign), "no search came");
		long more = hiddenGames(core) - before;
		say("searchmemory: the search for land had no memory; the core went on by itself: %d pictures, %d wrong, with %d more game", seen.frames, seen.wrong, more);
		check(more == 1, "nobody heard that the memory was full");
		check(seen.frames == 300 && seen.wrong == 0, seen.toString());
	}

	/** Else each picture would take half a minute. */
	private static void endsWithoutLand(ClientGameTestContext context, RealCore core, ClockWorld clock) {
		TestScene scene = clock.scene(core::ok);
		moves(scene, 5, false);
		Job job = new Job(context, core, scene.id, settings(1280, 720, 60, "mp4_h264", ""));
		job.until(60, "done");
		check(!job.state().equals("done"), "done too early");
		Path sign = core.data.resolve("workers").resolve("1").resolve(FrameWatch.SEARCH_FAILS);
		long since = System.nanoTime();
		try {
			Files.writeString(sign, "");
			GameCore.until(context, "the video ends or crawls", () -> job.look() != null && job.state().equals("failed") || System.nanoTime() - since > 50_000_000_000L);
			Files.delete(sign);
		} catch (IOException e) {
			throw new AssertionError(e);
		}
		double seconds = (System.nanoTime() - since) / 1e9;
		say("blind: the search for land always fails; after %.0f s the video is %s with %d pictures: %s", seconds, job.state(), job.frames(), job.last.get("error"));
		check(job.state().equals("failed"), "the video crawls");
		JsonObject error = job.last.getAsJsonObject("error");
		String words = error.get("message").getAsString();
		check(error.get("error").getAsString().equals("export_failed") && (words.contains("보일 땅") || words.contains("land in view")), words);
		// What is done is kept, and once the reason is gone, the rest is made.
		job.tell("export_resume");
		Seen seen = look(scene, clock, job.done(), 1280, 720, 60, 300);
		say("blind: resumed after that: %d pictures, %d wrong", seen.frames, seen.wrong);
		check(seen.frames == 300 && seen.wrong == 0, seen.toString());
	}

	/** Land that did not come in time is mentioned. */
	private static void saysWhatIsMissing(ClientGameTestContext context, RealCore core, ClockWorld clock) {
		TestScene scene = clock.scene(core::ok);
		moves(scene, 5, false);
		context.runOnClient(_ -> teseract.replay.ReplayCheck.hurries(true));
		Job job = order(context, core, scene, settings(320, 180, 20, "mp4_h264", ""));
		job.done();
		context.runOnClient(_ -> teseract.replay.ReplayCheck.hurries(false));
		String note = job.last.has("note") ? job.last.get("note").getAsString() : "";
		say("land: what did not come in time is in the note: %s", note);
		check(note.contains("missing") || note.contains("빠져"), "nobody says that land is missing: " + job.last);
		context.waitTicks(10);
	}

	/** The core is there but does not answer. The user does not have to wait for it. */
	private static void goesWithoutAnAnswer(ClientGameTestContext context, RealCore core, ClockWorld clock, TestScene scene) {
		Job job = order(context, core, scene, settings(1280, 720, 60, "mp4_h264", ""));
		job.until(70, "done");
		signal(core.process(), "-STOP");
		long since = System.nanoTime();
		GameCore.until(context, "a way out", () -> isThere(context, "teseract.export.button.leave"));
		double offered = (System.nanoTime() - since) / 1e9;
		// The window gets its menu a few times a second.
		StandInCore.sleep(200);
		context.waitTicks(4);
		menu(context, "user-silent");
		context.clickScreenButton("teseract.export.button.leave");
		GameCore.until(context, "all is given back", () -> context.computeOnClient(_ -> teseract.export.ExportCheck.left()).isEmpty());
		double gone = (System.nanoTime() - since) / 1e9;
		context.waitTicks(4);
		check(screen(context).equals("ExportScreen") && isThere(context, "teseract.export.button.resume"), "nobody says how to go on: " + screen(context));
		shot(context, "user-left");
		signal(core.process(), "-CONT");
		job.until(Long.MAX_VALUE, "failed", "paused");
		long kept = job.frames();
		context.waitTicks(5);
		context.clickScreenButton("teseract.export.button.resume");
		Seen seen = look(scene, clock, job.done(), 1280, 720, 60, 300);
		say("trouble: a core that does not answer: a way out after %.1f s, back after %.1f s; %d frames were kept, and gone on it has %d pictures, %d wrong", offered, gone, kept, seen.frames, seen.wrong);
		check(offered < 9 && kept > 0 && seen.frames == 300 && seen.wrong == 0, seen.toString());
		GameCore.until(context, "the screen goes", () -> !screen(context).equals("ExportScreen"));
	}

	private static void signal(ProcessHandle process, String which) {
		try {
			new ProcessBuilder("/bin/kill", which, Long.toString(process.pid())).start().waitFor();
		} catch (IOException | InterruptedException e) {
			throw new AssertionError(e);
		}
	}

	// ---- in the user's game

	private record State(String screen, int width, int height, boolean hidden, double time, float master, String options, String driver, boolean names, boolean hud) {
		static State of(net.minecraft.client.Minecraft game, Replay replay) {
			return new State(String.valueOf(game.gui.screen()), game.getWindow().getWidth(), game.getWindow().getHeight(), game.gui.hud.isHidden(), replay.time(), game.options.getSoundSourceVolume(SoundSource.MASTER), game.options.guiScale().get() + " " + game.options.enableVsync().get() + " " + game.options.framerateLimit().get() + " " + game.options.chunkSectionFadeInTime().get(),
					replay.driver().getClass().getSimpleName(), replay.viewer().showsNames(), Replays.isOn());
		}
	}

	private static void inTheUsersGame(ClientGameTestContext context, RealCore core, ClockWorld clock) {
		Replay replay = ReplayTest.open(context, clock.recording);
		TestScene scene = clock.scene(core::ok);
		moves(scene, 5, false);
		ScenePlayer player = context.computeOnClient(_ -> new ScenePlayer(replay, Facts.CameraSource.scene(scene.id)));
		CameraTest.picture(context, replay, player, 3.3);
		Picture before = CameraTest.picture(context, replay, player, 3.3);
		State state = context.computeOnClient(game -> {
			game.gui.hud.toggle();
			return State.of(game, replay);
		});
		// Larger than the window, as the editor orders it.
		JsonObject args = TestScene.json("{\"scene_ids\": [\"" + scene.id + "\"], \"settings\": " + settings(1920, 1080, 60, "mp4_h264", "") + "}");
		var asked = context.computeOnClient(_ -> Core.client().tool("export_start", args));
		GameCore.until(context, "the order", asked::isDone);
		Job job = new Job(context, core, asked.join().getAsJsonObject());
		GameCore.until(context, "the screen of the video", () -> context.computeOnClient(game -> game.gui.screen() != null && game.gui.screen().getClass().getSimpleName().equals("ExportScreen")));
		job.until(60, "done");
		check(job.look().get("drawn_by").getAsString().equals("main"), job.last.toString());
		menu(context, "user-works");
		context.clickScreenButton("teseract.export.button.pause");
		job.until(Long.MAX_VALUE, "paused");
		long at = job.look().get("frames_done").getAsLong();
		context.waitTicks(10);
		shot(context, "user-paused");
		check(at < 300, "paused too late");
		context.clickScreenButton("teseract.export.button.resume");
		Path file = job.done();
		context.waitTicks(20);
		GameCore.until(context, "all is as it was", () -> context.computeOnClient(_ -> replay.isShown()));
		context.waitTicks(5);
		State after = context.computeOnClient(game -> State.of(game, replay));
		check(after.equals(state), "something is not as it was: " + after + ", not " + state);
		context.runOnClient(game -> game.gui.hud.toggle());
		double other = CameraTest.picture(context, replay, player, 3.3).difference(before);
		check(other < LIKE, "the replay looks different afterwards: " + other);
		Seen seen = look(scene, clock, file, 1920, 1080, 60, 300);
		say("user: 1920x1080 in a window of %dx%d, paused at %d and gone on: %d pictures, %d wrong, %d unreadable, click and flash %.2f frames apart; afterwards screen, window, options, moment and camera are as before, %.3f%% of the pixels differ", state.width, state.height, at, seen.frames, seen.wrong, seen.unreadable,
				together(seen, 60, "user"), 100 * other);
		check(seen.frames == 300 && Math.abs(seen.samples - 240_000) <= 1024 && seen.wrong == 0 && seen.unreadable == 0, seen.toString());
		cancels(context, core, scene, replay, state);
		context.runOnClient(_ -> player.close());
		ReplayTest.close(context);
	}

	/** What is in the window. The game's own screenshots show the picture of the video. */
	private static void menu(ClientGameTestContext context, String name) {
		var picture = context.computeOnClient(_ -> teseract.export.ExportCheck.menu());
		check(picture != null, "no menu in the window");
		GameCore.until(context, "a picture of the menu", picture::isDone);
		picture.join().save(PICTURES.resolve("export-" + name + ".png"));
	}

	private static void shot(ClientGameTestContext context, String name) {
		context.takeScreenshot(ReplayTest.GRAPHICS + "-export-" + name);
	}

	/** Asks first, and then nothing is left. */
	private static void cancels(ClientGameTestContext context, RealCore core, TestScene scene, Replay replay, State state) {
		JsonObject args = TestScene.json("{\"scene_ids\": [\"" + scene.id + "\"], \"settings\": " + settings(1920, 1080, 60, "mp4_h264", "") + "}");
		var asked = context.computeOnClient(_ -> Core.client().tool("export_start", args));
		GameCore.until(context, "the order", asked::isDone);
		Job job = new Job(context, core, asked.join().getAsJsonObject());
		job.until(20, "done");
		context.clickScreenButton("teseract.export.button.cancel");
		context.waitTicks(3);
		menu(context, "user-asks");
		context.clickScreenButton("teseract.export.button.cancel.yes");
		job.until(Long.MAX_VALUE, "cancelled");
		GameCore.until(context, "the screen is gone", () -> context.computeOnClient(game -> game.gui.screen()) == null);
		GameCore.until(context, "all is as it was", () -> context.computeOnClient(_ -> replay.isShown()));
		context.waitTicks(3);
		State after = context.computeOnClient(game -> State.of(game, replay));
		check(after.width == state.width && after.time == state.time && after.driver.equals(state.driver), after + ", not " + state);
		try (var left = Files.list(core.data.resolve("link"))) {
			List<Path> frames = left.filter(one -> one.toString().endsWith(".frames")).toList();
			check(frames.isEmpty(), "left over: " + frames);
		} catch (IOException e) {
			throw new AssertionError(e);
		}
		say("user: cancelled after %d frames, and nothing is left", job.frames());
	}
}
