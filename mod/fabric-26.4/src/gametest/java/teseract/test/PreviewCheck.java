package teseract.test;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import net.minecraft.client.Minecraft;
import org.slf4j.LoggerFactory;
import teseract.link.Actor;
import teseract.record.Recording;

/**
 * An AI looks at a scene while its user plays. {@link #main} starts a game that records a little and plays on, asks for previews on the command line as an AI does, and watches from
 * outside what the user notices: frames, screen, sound and keys. With Vulkan it needs no screen: {@code gradlew runPreviewCheck -Pgraphics=vulkan -Pwindowless}. With a shader pack
 * the same pictures are drawn with it and without it.
 */
final class PreviewCheck {
	private PreviewCheck() {}

	// ---- inside the user's game

	private static final long[] frames = new long[100_000];
	private static int count;
	private static long last, second;
	private static float yaw;

	/** Here the recording ends. It begins at 100. */
	private static final int END = Integer.getInteger("teseract.test.ticks", 400);

	/** Every tick of the game while it is in its world. */
	static void tick(Minecraft game, int ready) {
		if (ready == 40) SecondGame.crowd(game, 60);
		if (ready == 100) {
			WatchTest.tellHow();
			try {
				Recording.start("preview", Actor.HUMAN);
			} catch (Recording.Refused e) {
				throw new AssertionError(e);
			}
		}
		game.options.keyUp.setDown(ready > 100 && ready < 250);
		game.options.keyJump.setDown(ready > 100 && ready < 250 && game.player.horizontalCollision);
		if (ready == END) {
			say("recording " + Recording.id());
			try {
				Recording.stop(Actor.HUMAN);
			} catch (Recording.Refused e) {
				throw new AssertionError(e);
			}
			FrameWatch.after = () -> frame(game);
		}
	}

	private static void say(String text) {
		LoggerFactory.getLogger("teseract-test").info("RESULT user {}", text);
	}

	/** After every frame: how long it took. Once a second a line for the outside. */
	private static void frame(Minecraft game) {
		long time = System.nanoTime();
		if (last != 0 && count < frames.length) frames[count++] = time - last;
		last = time;
		yaw += 0.3F;
		game.player.setYRot(yaw);
		if (time - second < 1_000_000_000L) return;
		if (second != 0) {
			long[] all = Arrays.copyOf(frames, count);
			Arrays.sort(all);
			// Whatever a hidden game might touch.
			String state = game.gui.screen() + " " + game.getWindow().getWidth() + "x" + game.getWindow().getHeight() + " " + game.mouseHandler.isMouseGrabbed() + " " + game.isPaused() + " " + (game.level != null && game.hasSingleplayerServer()) + " " + game.options.getEffectiveRenderDistance()
					+ " " + game.options.getSoundSourceVolume(net.minecraft.sounds.SoundSource.MASTER) + " " + game.options.keyUp.isDown() + " " + teseract.core.Corner.texts() + " " + teseract.replay.Replays.isOn();
			say("second " + System.currentTimeMillis() + " " + count + " " + all[(int) (count * 0.99)] / 1000 + " " + all[count - 1] / 1000 + " " + state);
			int limit = game.gameDirectory.toPath().resolve("limit60").toFile().exists() ? 60 : 260;
			if (game.options.framerateLimit().get() != limit) game.options.framerateLimit().set(limit);
		}
		second = time;
		count = 0;
	}

	// ---- outside

	static void show(String text, Object... with) {
		System.out.println("RESULT " + String.format(Locale.ROOT, text, with));
	}

	static void until(String what, WorkerProcess game, int seconds, BooleanSupplier fine) {
		long end = System.nanoTime() + seconds * 1_000_000_000L;
		while (!fine.getAsBoolean()) {
			if (!game.process.isAlive() || System.nanoTime() > end) throw new AssertionError("in vain: " + what + (game.process.isAlive() ? "" : ", the game ended with " + game.process.exitValue()) + "\n" + game.end());
			StandInCore.sleep(100);
		}
	}

	static JsonObject tool(Path core, Path data, String name, String... args) {
		try {
			List<String> command = new ArrayList<>(List.of(core.toString(), name));
			for (String arg : args) command.add(RealCore.quoted(arg));
			command.addAll(List.of("--data", data.toString(), "--as", "claude-code", "--json"));
			Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
			String text = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
			JsonObject answer = JsonParser.parseString(text).getAsJsonObject();
			if (answer.has("error")) throw new AssertionError(name + ": " + answer);
			return answer;
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	private record Second(long at, int frames, double slow, double slowest, String state) {}

	private static List<Second> seconds(WorkerProcess game, long from, long to) {
		return game.log().lines().filter(line -> line.contains("RESULT user second ")).map(line -> {
			String[] parts = line.substring(line.indexOf("second ") + 7).split(" ", 5);
			return new Second(Long.parseLong(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]) / 1000.0, Integer.parseInt(parts[3]) / 1000.0, parts[4]);
		}).filter(one -> one.at - 1000 >= from && one.at <= to).toList();
	}

	/** Whether the last second of the user's game had no text in the corner, see {@link #frame}. */
	private static boolean cornerIsEmpty(WorkerProcess game) {
		return game.log().lines().filter(line -> line.contains("RESULT user second ")).reduce((_, last) -> last).orElse("").contains(" [] ");
	}

	private static String frames(List<Second> all) {
		return String.format(Locale.ROOT, "%.0f fps (slowest second %d), one frame in a hundred takes over %.1f ms, the longest %.1f ms", all.stream().mapToInt(Second::frames).average().orElseThrow(),
				all.stream().mapToInt(Second::frames).min().orElseThrow(), all.stream().mapToDouble(Second::slow).average().orElseThrow(), all.stream().mapToDouble(Second::slowest).max().orElseThrow());
	}

	private static List<BufferedImage> pictures(JsonObject answer) throws IOException {
		List<BufferedImage> all = new ArrayList<>();
		for (var one : answer.getAsJsonArray("items")) all.add(javax.imageio.ImageIO.read(Path.of(one.getAsJsonObject().get("path").getAsString()).toFile()));
		return all;
	}

	static double difference(BufferedImage a, BufferedImage b) {
		int count = 0;
		for (int y = 0; y < a.getHeight(); y++) for (int x = 0; x < a.getWidth(); x++) {
			int p = a.getRGB(x, y), q = b.getRGB(x, y);
			if (Math.abs((p >> 16 & 255) - (q >> 16 & 255)) > 6 || Math.abs((p >> 8 & 255) - (q >> 8 & 255)) > 6 || Math.abs((p & 255) - (q & 255)) > 6) count++;
		}
		return (double) count / a.getWidth() / a.getHeight();
	}

	/** {@code <launch.cfg of Loom> <folder> <vulkan|opengl> <the real core> [<shader pack> <mods for it>]}, from Gradle. */
	public static void main(String[] args) throws Exception {
		Map<String, String> development = new LinkedHashMap<>();
		JsonObject profile = WorkerCheck.profile(Path.of(args[0]), args[2], development);
		Path folder = Path.of(args[1]).toAbsolutePath(), core = Path.of(args[3]), pack = args.length > 4 ? Path.of(args[4]) : null, data = folder.resolve("teseract");
		if (pack != null) profile.getAsJsonArray("jvm_args").add("-Dfabric.addMods=" + args[5]);
		StandInCore.delete(data);
		Files.createDirectories(data);
		Files.writeString(data.resolve("settings.toml"), "[advanced]\nworker_idle_seconds = 30\n");
		System.setProperty("teseract.core.command", core.toString());
		try (WorkerProcess game = WorkerProcess.ofUser(profile, development, data, folder.resolve("game"), "preview", own -> shaders(own, pack, true))) {
			until("the user plays", game, 240, () -> game.log().contains("RESULT user second "));
			game.log().lines().filter(line -> line.contains("Using graphics backend")).findFirst().ifPresent(line -> show("%s", line.replaceFirst("^.*Using", "using")));
			String id = game.log().lines().filter(line -> line.contains("RESULT user recording ")).findFirst().orElseThrow().replaceFirst("^.*recording ", "").strip();
			until("the recording is saved", game, 30, () -> tool(core, data, "recording_info", "--recording_id", id).get("state").getAsString().equals("finished"));
			// The guide takes its hint away by itself after 40 seconds. If that came while the seconds are compared, it would look as if the previews had done it.
			// Before the first preview: the hidden game closes when it has nothing to do for 30 seconds, and then its start would be among what is measured.
			until("the corner of the user's game becomes empty before its seconds are compared", game, 70, () -> cornerIsEmpty(game));
			TestScene scene = scene(core, data, UUID.fromString(id));
			Path out = folder.resolve("pictures-" + System.currentTimeMillis());
			long since = System.nanoTime();
			List<BufferedImage> first = look(core, data, scene, out.resolve("first"), 640, 360);
			show("the first 4 pictures came after %.1f s, with the start of a hidden game", (System.nanoTime() - since) / 1e9);
			for (int limit : new int[] {60, 260}) {
				Path file = folder.resolve("game").resolve("limit60");
				if (limit == 60) Files.writeString(file, "");
				else Files.deleteIfExists(file);
				StandInCore.sleep(3000);
				long a = System.currentTimeMillis();
				StandInCore.sleep(12_000);
				long b = System.currentTimeMillis();
				int count = 0;
				while (System.currentTimeMillis() < b + 12_000) count += look(core, data, scene, out.resolve("load-" + limit), 640, 360).size();
				long c = System.currentTimeMillis();
				List<Second> alone = seconds(game, a, b), beside = seconds(game, b, c);
				show("the user's game, %s: alone %s", limit == 60 ? "at 60 fps" : "as fast as it goes", frames(alone));
				show("the user's game, %s: beside %d previews without a pause, %.0f ms for each: %s", limit == 60 ? "at 60 fps" : "as fast as it goes", count, (double) (c - b) / count, frames(beside));
				List<String> states = java.util.stream.Stream.concat(alone.stream(), beside.stream()).map(Second::state).distinct().toList();
				if (states.size() != 1) throw new AssertionError("the user's game changed: " + states);
			}
			show("the user's screen, window, mouse, pause, world, settings, sound, keys and notes were the same all the time");
			for (int[] size : new int[][] {{1280, 720}, {1920, 1080}}) {
				look(core, data, scene, out.resolve("size"), size[0], size[1]);
				long from = System.nanoTime();
				int count = 0;
				for (int i = 0; i < 3; i++) count += look(core, data, scene, out.resolve("size"), size[0], size[1]).size();
				show("%dx%d: %.0f ms for each picture, 4 at a time", size[0], size[1], (System.nanoTime() - from) / 1e6 / count);
			}
			List<BufferedImage> again = look(core, data, scene, out.resolve("again"), 640, 360);
			double most = 0;
			for (int i = 0; i < 4; i++) most = Math.max(most, difference(first.get(i), again.get(i)));
			show("the same moments again: at most %.3f%% of the pixels differ", 100 * most);
			if (most > 0.01) throw new AssertionError("the same moment looks different");
			if (pack != null) {
				// The user switches the pack off. The next hidden game takes that over.
				shaders(folder.resolve("game"), pack, false);
				until("the hidden game was closed", game, 90, () -> tool(core, data, "status").getAsJsonObject("background_games").getAsJsonArray("games").isEmpty());
				List<BufferedImage> plain = look(core, data, scene, out.resolve("plain"), 640, 360);
				double least = 1;
				for (int i = 0; i < 4; i++) least = Math.min(least, difference(first.get(i), plain.get(i)));
				show("without the shader pack at least %.0f%% of the pixels are different", 100 * least);
				if (least < 0.5) throw new AssertionError("the shader pack is not on the pictures");
			}
			JsonArray games = tool(core, data, "status").getAsJsonObject("background_games").getAsJsonArray("games");
			show("hidden games: %s", games);
			show("pictures are in %s", out);
		} finally {
			// It would stay for two minutes, and on Windows whoever started this check waits for it.
			CoreEnd.end(core, data);
		}
	}

	static void shaders(Path game, Path pack, boolean on) {
		if (pack == null) return;
		try {
			Files.createDirectories(game.resolve("shaderpacks"));
			Files.createDirectories(game.resolve("config"));
			Files.copy(pack, game.resolve("shaderpacks").resolve(pack.getFileName()), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
			Files.writeString(game.resolve("config").resolve("iris.properties"), "enableShaders=" + on + "\nshaderPack=" + pack.getFileName() + "\ndisableUpdateMessage=true\n");
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	/** Around the recorded player, on real land. */
	private static TestScene scene(Path core, Path data, UUID recording) {
		TestScene scene = new TestScene((name, args) -> tool(core, data, name, args), recording);
		JsonArray entities = tool(core, data, "summary_at", "--recording_id", recording.toString(), "--tick", "10").getAsJsonArray("entities");
		String player = null;
		for (var one : entities) if (one.getAsJsonObject().get("kind").getAsString().equals("player")) player = one.getAsJsonObject().get("uuid").getAsString();
		scene.track("orbit", "{\"target_uuid\": \"" + player + "\", \"start_angle\": 200}", List.of(TestScene.key(0, "{\"radius\": 9, \"height\": 6, \"degrees_per_second\": 20}", "linear"), TestScene.key(14, "{\"radius\": 16, \"height\": 12, \"degrees_per_second\": 20}", "linear")));
		scene.track("time_of_day", null, List.of(TestScene.key(0, "2000", "linear"), TestScene.key(14, "12200", "linear")));
		scene.track("fov", null, List.of(TestScene.key(0, "60", "linear"), TestScene.key(14, "80", "linear")));
		return scene;
	}

	private static List<BufferedImage> look(Path core, Path data, TestScene scene, Path out, int width, int height) throws IOException {
		return pictures(tool(core, data, "preview_frames", "--scene_id", scene.id.toString(), "--t", TestScene.moments(12.5, 2, 7.25, 4.4), "--width", Integer.toString(width), "--height", Integer.toString(height), "--out", out.toString()));
	}
}
