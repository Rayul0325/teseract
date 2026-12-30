package teseract.test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.screens.TitleScreen;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import teseract.core.Core;
import teseract.core.DataFolder;
import teseract.editor.EditorHands;
import teseract.record.RecordKeys;
import teseract.record.Recording;

/** The finished mod file in a folder like that of a player, with the core that is inside it: {@code gradlew runInstalled}. See {@code gradle/installed.gradle}. */
public final class InstalledTest implements FabricClientGameTest {
	private static final Logger LOG = LoggerFactory.getLogger("teseract-test");
	private static final boolean FIRST = Boolean.getBoolean("teseract.test.first"), OLDER = Boolean.getBoolean("teseract.test.older");
	private static final int KILLS = 5;

	private final Path data = DataFolder.find(), pictures = FabricLoader.getInstance().getGameDir().resolve("pictures");
	private final Path program = data.resolve("bin").resolve(System.getProperty("os.name").startsWith("Windows") ? "teseract.exe" : "teseract");

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!Boolean.getBoolean("teseract.test.installed")) return;
		String wanted = FabricLoader.getInstance().getModContainer("teseract").orElseThrow().getMetadata().getCustomValue("teseract:core_version").getAsString();
		check(System.getProperty("teseract.core.command") == null && System.getProperty("jdk.lang.processReaperUseDefaultStackSize") == null, "nothing helps that a player does not have");
		connected(context);
		// The older one makes room as soon as it has nothing to do, and the mod starts its own.
		if (OLDER) GameCore.until(context, "the newer core", () -> read(data.resolve("bin/teseract.version")).strip().equals(wanted) && core() != null && context.computeOnClient(_ -> Core.client().isConnected()));
		ProcessHandle core = core();
		check(read(data.resolve("bin/teseract.version")).strip().equals(wanted) && core.info().command().map(Path::of).filter(program::equals).isPresent(), "the core " + core.info().command() + " is that of the mod file");
		String running = tool("status").getAsJsonObject("core").get("version").getAsString();
		check(running.equals(wanted), "the core that runs is " + running);
		say("the core %s of the mod file runs in %s%s", running, program.getParent(), OLDER ? ", in place of the older one" : "");

		returns(context);
		EditorHands hands = new EditorHands(context);
		if (FIRST) record(context);
		JsonObject recording = tool("recordings_list").getAsJsonArray("items").get(0).getAsJsonObject();
		UUID id = UUID.fromString(recording.get("id").getAsString());
		check(recording.get("state").getAsString().equals("finished") && recording.get("duration_ticks").getAsLong() >= 100, recording.toString());

		context.getInput().resizeWindow(1920, 1080);
		GameCore.until(context, "the title screen", () -> context.computeOnClient(game -> game.gui.screen() instanceof TitleScreen));
		context.clickScreenButton("teseract.replay.button.recordings");
		hands.until("the list", hands::isAtRecordings);
		hands.ready();
		hands.click(id.toString());
		hands.click("open");
		hands.until("the editor", hands::isOpen);
		hands.shown();
		EditorTest.shot(context, pictures.resolve("editor.png"));
		say("the editor shows the recording of %d ticks", recording.get("duration_ticks").getAsLong());
		context.runOnClient(_ -> EditorHands.close());
		context.waitTicks(5);
		if (FIRST || OLDER) film(context, id);
	}

	/** Again and again, a core that is gone comes back, without the option that gives Java's own thread for this more room. */
	private void returns(ClientGameTestContext context) {
		for (int i = 0; i < KILLS; i++) {
			ProcessHandle core = core();
			core.destroyForcibly();
			GameCore.until(context, "the core is gone", () -> !core.isAlive());
			connected(context);
		}
		say("%d times the core was killed and came back; threads of Java that wait for programs: %s", KILLS,
				Thread.getAllStackTraces().keySet().stream().map(Thread::getName).filter(name -> name.startsWith("process reaper")).toList());
		// Why the mod must never ask Java to tell it when a program ends (Process.onExit): here it is seen whether that would work in this game.
		int told = 0, asked = 200;
		List<CompletableFuture<Process>> ends = new ArrayList<>();
		try {
			for (int i = 0; i < asked; i++) ends.add(new ProcessBuilder(program.toString(), "--version").redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().onExit());
		} catch (IOException e) {
			throw new AssertionError(e);
		}
		for (CompletableFuture<Process> one : ends) {
			try {
				one.get(5, TimeUnit.SECONDS);
				told++;
			} catch (InterruptedException | java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
				// Counted below.
			}
		}
		say("Process.onExit told the end of %d programs of %d", told, asked);
	}

	private void record(ClientGameTestContext context) {
		UUID id;
		try (TestSingleplayerContext world = context.worldBuilder().setUseConsistentSettings(false).adjustSettings(settings -> settings.setSeed("teseract")).create()) {
			context.waitTicks(40);
			GameCore.untilAllLand(context, world);
			context.getInput().pressKey(RecordKeys.START);
			GameCore.until(context, "the recording begins", () -> context.computeOnClient(_ -> Recording.state() == Recording.State.RECORDING));
			id = context.computeOnClient(_ -> Recording.id());
			context.getInput().holdKey(options -> options.keyUp);
			context.waitTicks(160);
			context.getInput().releaseKey(options -> options.keyUp);
			context.getInput().pressKey(RecordKeys.START);
			context.waitTicks(20);
		}
		GameCore.until(context, "the recording is saved", () -> tool("recording_info", "--recording_id", id.toString()).get("state").getAsString().equals("finished"));
	}

	/** On the command line, as the guide says it. A hidden game draws, which the core starts with what this game told it about itself. */
	private void film(ClientGameTestContext context, UUID recording) {
		String scene = tool("scene_create", "--recording_id", recording.toString()).get("id").getAsString();
		tool("turn_take", "--scene_id", scene);
		JsonObject eyes = tool("summary_at", "--recording_id", recording.toString(), "--tick", "20").getAsJsonObject("recorder");
		var at = eyes.getAsJsonArray("eye_pos");
		String track = tool("track_add", "--scene_id", scene, "--kind", "camera").get("track_id").getAsString();
		for (int t = 0; t <= 2; t += 2) {
			tool("keyframe_set", "--scene_id", scene, "--track_id", track, "--t", Integer.toString(t), "--value",
					TestScene.place(at.get(0).getAsDouble() - 6 + t, at.get(1).getAsDouble() + 4, at.get(2).getAsDouble() - 6, -45, 20));
		}
		// Over the edge of the land that was recorded, with a look back at it: a game in a test sees 5 chunks far. Nothing there may be waited for.
		String far = tool("scene_create", "--recording_id", recording.toString(), "--name", "Far").get("id").getAsString();
		tool("turn_take", "--scene_id", far);
		String flight = tool("track_add", "--scene_id", far, "--kind", "camera").get("track_id").getAsString();
		tool("keyframe_set", "--scene_id", far, "--track_id", flight, "--t", "0", "--value", TestScene.place(at.get(0).getAsDouble() + 130, 100, at.get(2).getAsDouble(), 90, 35));
		tool("turn_release", "--scene_id", far);
		// Or the scene stays with this name for ten minutes, and an update of the core waits for that.
		tool("turn_release", "--scene_id", scene);
		long since = System.nanoTime();
		waiting(context, "the preview", 300, "preview_frames", "--scene_id", scene, "--t", "0,1", "--out", pictures.toString());
		say("the first previews came after %.1f s", (System.nanoTime() - since) / 1e9);
		try (var all = Files.list(pictures)) {
			List<Path> previews = all.filter(file -> !file.endsWith("editor.png") && file.toString().endsWith(".png")).toList();
			check(previews.size() >= 2, "two previews: " + previews);
			for (Path one : previews) {
				var image = ImageIO.read(one.toFile());
				check(image.getWidth() == 640 && image.getHeight() == 360 && colors(image) > 200, one + " shows something");
			}
		} catch (IOException e) {
			throw new AssertionError(e);
		}
		since = System.nanoTime();
		waiting(context, "the preview from far away", 300, "preview_frames", "--scene_id", far, "--t", "0,1", "--out", pictures.resolve("far").toString());
		double seconds = (System.nanoTime() - since) / 1e9;
		say("previews from outside of the land after %.1f s", seconds);
		try {
			int beside = colors(ImageIO.read(pictures.resolve("far/preview-001.png").toFile()));
			say("from outside of the land the picture has %d colors", beside);
			check(beside > 200, "the land is seen from outside");
		} catch (IOException e) {
			throw new AssertionError(e);
		}
		check(seconds < 25, "pictures from outside of the land took " + seconds + " s");
		String ffmpeg = System.getProperty("teseract.test.ffmpeg", "");
		if (!ffmpeg.isEmpty()) tool("settings_set", "--key", "ffmpeg_path", "--value", ffmpeg);
		since = System.nanoTime();
		String job = tool("export_start", "--scene_ids", scene, "--settings", "{\"width\": 1280, \"height\": 720, \"fps\": 30, \"format\": \"mp4_h264\"}").getAsJsonArray("items").get(0).getAsJsonObject().get("job_id").getAsString();
		JsonObject[] last = {null};
		long end = System.nanoTime() + 600_000_000_000L;
		do {
			check(System.nanoTime() < end, "the video takes too long: " + last[0]);
			context.waitTicks(10);
			JsonObject answer = tool("export_status", "--job_id", job);
			last[0] = answer.has("items") ? answer.getAsJsonArray("items").get(0).getAsJsonObject() : answer;
			check(!last[0].get("state").getAsString().equals("failed"), last[0].toString());
		} while (!last[0].get("state").getAsString().equals("done"));
		Path video = Path.of(last[0].getAsJsonArray("output_paths").get(0).getAsString());
		check(Files.isRegularFile(video) && last[0].get("frames_done").getAsLong() == 60, last[0].toString());
		say("a video of 60 pictures after %.1f s: %s, %d bytes", (System.nanoTime() - since) / 1e9, video, video.toFile().length());
	}

	private static int colors(java.awt.image.BufferedImage image) {
		var found = new java.util.HashSet<Integer>();
		for (int y = 0; y < image.getHeight(); y += 4) for (int x = 0; x < image.getWidth(); x += 4) found.add(image.getRGB(x, y));
		return found.size();
	}

	private void connected(ClientGameTestContext context) {
		GameCore.until(context, "the core", () -> core() != null && context.computeOnClient(_ -> Core.client().isConnected()));
	}

	/** The core that runs, by what it wrote down, or null. */
	private ProcessHandle core() {
		Path endpoint = data.resolve("endpoint.json");
		if (!Files.isRegularFile(endpoint)) return null;
		return ProcessHandle.of(JsonParser.parseString(read(endpoint)).getAsJsonObject().get("pid").getAsLong()).filter(ProcessHandle::isAlive).orElse(null);
	}

	private JsonObject tool(String... words) {
		return answer(begin(words));
	}

	/** The game goes on meanwhile. */
	private JsonObject waiting(ClientGameTestContext context, String what, int seconds, String... words) {
		Begun begun = begin(words);
		long end = System.nanoTime() + seconds * 1_000_000_000L;
		while (begun.process.isAlive()) {
			check(System.nanoTime() < end, "waited in vain: " + what);
			context.waitTick();
		}
		return answer(begun);
	}

	private record Begun(Process process, Path said) {}

	private Begun begin(String... words) {
		List<String> command = new ArrayList<>(List.of(program.toString(), "--data", data.toString()));
		for (String word : words) command.add(RealCore.quoted(word));
		command.addAll(List.of("--as", "guide", "--json"));
		try {
			Path said = Files.createTempFile("teseract-said", ".txt");
			return new Begun(new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(said.toFile()).start(), said);
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	private static JsonObject answer(Begun begun) {
		try {
			int code = begun.process.waitFor();
			String said = read(begun.said);
			Files.delete(begun.said);
			check(code == 0, begun.process.info() + " ended with " + code + ": " + said);
			return JsonParser.parseString(said).getAsJsonObject();
		} catch (IOException | InterruptedException e) {
			throw new AssertionError(e);
		}
	}

	private static String read(Path file) {
		try {
			return Files.readString(file, StandardCharsets.UTF_8);
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	private static void check(boolean fine, String what) {
		if (!fine) throw new AssertionError(what);
	}

	private static void say(String text, Object... with) {
		LOG.info("RESULT installed {}", String.format(Locale.ROOT, text, with));
	}
}
