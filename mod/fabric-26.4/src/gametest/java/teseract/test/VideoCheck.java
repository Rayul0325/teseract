package teseract.test;

import static teseract.test.PreviewCheck.show;
import static teseract.test.PreviewCheck.tool;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import teseract.replay.ReplayCheck.Picture;

/**
 * Videos from the command line, as an AI orders them, of a real recording on real land with a crowd, looked at from outside: how long they take, how much memory the hidden game has, whether it is silent, and, with a
 * shader pack, whether time in it is the time of the scene and whether a pause leaves a trace: {@code gradlew runVideoCheck -Pgraphics=vulkan -Pwindowless [-PshaderPack=<file>]}.
 */
final class VideoCheck {
	private VideoCheck() {}

	private static Path core, data, kept;

	/** {@code -Ponly=time,joint} leaves out the others. */
	private static boolean does(String part) {
		String only = System.getProperty("teseract.test.only", "");
		return only.isEmpty() ? !part.equals("pauses") : List.of(only.split(",")).contains(part);
	}

	/** The first picture after a cut has nothing of the one before in it: a camera that leaps, a leap in the recording, another time of the day. A preview of the same moment knows nothing of any cut. */
	private static void cuts(UUID recording, Path out) {
		TestScene scene = new TestScene((name, args) -> tool(core, data, name, args), recording);
		double[] self = self(recording);
		scene.track("camera", null, List.of(TestScene.key(0, TestScene.place(self[0] - 9, self[1] + 9, self[2] - 9, -45, 25), "hold"), TestScene.key(1, TestScene.place(self[0] + 12, self[1] + 5, self[2] + 3, 100, 12), "hold"), TestScene.key(4, TestScene.place(self[0] + 12, self[1] + 5, self[2] + 3, 100, 12), "hold")));
		scene.track("time_of_day", null, List.of(TestScene.key(0, "4000", "hold"), TestScene.key(3, "13000", "hold")));
		scene.track("timelapse", null, List.of(TestScene.key(2, "200", "linear"), TestScene.key(3.5, "230", "linear")));
		List<Path> video = ExportTest.pictures(make(scene, settings(960, 540, 20, "png_sequence")).file);
		double[] times = {1, 2, 3};
		var items = tool(core, data, "preview_frames", "--scene_id", scene.id.toString(), "--t", TestScene.moments(times), "--width", "960", "--height", "540", "--out", out.toString()).getAsJsonArray("items");
		double most = 0;
		for (int i = 0; i < times.length; i++) {
			double now = ExportTest.picture(Path.of(items.get(i).getAsJsonObject().get("path").getAsString())).difference(ExportTest.picture(video.get((int) (times[i] * 20))));
			show("  the first picture after the cut at %.0f s: %.3f%% of the pixels differ from a preview", times[i], 100 * now);
			most = Math.max(most, now);
		}
		if (most > 0.01) throw new AssertionError("something of the picture before a cut is left after it");
	}

	private static double[] self(UUID recording) {
		for (var one : tool(core, data, "summary_at", "--recording_id", recording.toString(), "--tick", "200").getAsJsonArray("entities")) if (one.getAsJsonObject().get("kind").getAsString().equals("player")) {
			var pos = one.getAsJsonObject().getAsJsonArray("pos");
			return new double[] {pos.get(0).getAsDouble(), pos.get(1).getAsDouble(), pos.get(2).getAsDouble()};
		}
		throw new AssertionError("no player");
	}

	/** From the order to the finished file, in the person's own game with a camera that stands: first with a core and a game that have just begun, then once more in both. What each stage took is in the logs. */
	private static void takes(JsonObject profile, Map<String, String> development, Path folder, String[] known) throws Exception {
		Path exports = data.resolve("exports"), log = data.resolve("logs").resolve("core.log");
		try (WorkerProcess game = WorkerProcess.ofUser(profile, development, data, folder.resolve("person"), "person")) {
			PreviewCheck.until("the title screen", game, 120, () -> game.log().contains("person ready"));
			tell(game, "open " + known[0]);
			PreviewCheck.until("the recording", game, 60, () -> game.log().contains("person opened null"));
			// As in the editor: the scene has its settings before anybody asks for the video.
			String settings = "{\"width\": 1920, \"height\": 1080, \"fps\": 60, \"format\": \"mp4_h264\", \"bitrate_mbps\": 20}";
			tell(game, "tool scene_set_export_settings {\"scene_id\": \"" + known[1] + "\", \"settings\": " + settings + "}");
			StandInCore.sleep(3000);
			int before = game.log().split("person asks at ").length;
			for (int i = 0; i < 2; i++) {
				List<Path> there = files(exports);
				int asked = i;
				long lines = Files.lines(log).count();
				tell(game, "tool export_start {\"scene_ids\": [\"" + known[1] + "\"]" + " ".repeat(i) + "}");
				PreviewCheck.until("the order", game, 60, () -> game.log().split("person asks at ").length > asked + before);
				long since = Long.parseLong(game.log().split("person asks at ")[asked + before].lines().findFirst().orElseThrow().strip());
				long end = System.nanoTime() + 180_000_000_000L;
				Path made = null;
				while (made == null) {
					if (System.nanoTime() > end) throw new AssertionError("no video\n" + game.end());
					StandInCore.sleep(5);
					try (var all = Files.list(exports)) {
						for (Path one : all.toList()) if (one.toString().endsWith(".mp4") && (!there.contains(one)) && Files.size(one) > 0) made = one;
					}
				}
				long took = System.currentTimeMillis() - since;
				PreviewCheck.until("the game has its own work again", game, 60, () -> game.log().split("frames of a video in").length > asked + 1);
				StandInCore.sleep(2000);
				show("takes %s: %d ms, %.1f MB, load %.0f", i == 0 ? "first" : "second", took, Files.size(made) / 1e6, java.lang.management.ManagementFactory.getOperatingSystemMXBean().getSystemLoadAverage());
				Files.lines(log).skip(lines).filter(line -> line.contains("the job ")).forEach(line -> show("  core %s", line));
				game.log().lines().filter(line -> line.contains("frames of a video in")).skip(asked).forEach(line -> show("  game %s", line.replaceFirst("^.*Drew", "Drew")));
				// The empty name of the next one is not there yet.
				Files.delete(made);
			}
			String keep = System.getProperty("teseract.test.keep", "");
			if (!keep.isEmpty()) same(game, known, keep);
			// It ends by itself, so that a sampler in it (JAVA_TOOL_OPTIONS) can write down what it has seen.
			tell(game, "stop");
			game.process.waitFor(40, java.util.concurrent.TimeUnit.SECONDS);
		} finally {
			CoreEnd.end(core, data);
		}
	}

	/** {@code -Pkeep=<name>} with {@code -Pshared}: the pictures of a camera that moves, kept under this name beside the recording, and held against those that other builds have kept there. */
	private static void same(WorkerProcess game, String[] known, String name) throws Exception {
		Path all = Path.of(System.getProperty("teseract.test.shared")).toAbsolutePath(), mine = all.resolve("kept").resolve(name), file = all.resolve("moving.txt");
		if (!Files.exists(file)) Files.writeString(file, scene(UUID.fromString(known[0]), 10).id.toString());
		String scene = Files.readString(file);
		List<Path> there = files(data.resolve("exports"));
		tell(game, "tool export_start {\"scene_ids\": [\"" + scene + "\"], \"settings\": " + settings(960, 540, 20, "png_sequence") + "}");
		PreviewCheck.until("the pictures", game, 180, () -> {
			var now = tool(core, data, "exports_list").getAsJsonArray("items").get(0).getAsJsonObject();
			return now.get("scene_id").getAsString().equals(scene) && now.get("state").getAsString().equals("done");
		});
		List<Path> made = new java.util.ArrayList<>(files(data.resolve("exports")));
		made.removeAll(there);
		StandInCore.delete(mine);
		Files.createDirectories(mine);
		for (Path one : made) Files.move(one, mine.resolve(one.getFileName()));
		List<Path> pictures = pngs(mine);
		show("kept %d pictures as %s", pictures.size(), name);
		try (var others = Files.list(mine.getParent())) {
			for (Path other : others.filter(one -> !one.equals(mine)).sorted().toList()) {
				List<Path> theirs = pngs(other);
				if (theirs.size() != pictures.size()) throw new AssertionError(theirs.size() + " pictures in " + other);
				double[] differ = differences(theirs, pictures);
				show("  against %s: at most %.3f%% of the pixels of a picture differ, on average %.4f%%; pictures over 1%%: %s", other.getFileName(), 100 * java.util.Arrays.stream(differ).max().orElseThrow(), 100 * java.util.Arrays.stream(differ).average().orElseThrow(), over(differ));
				Path sound = other.resolve("sound.wav");
				try (var wavs = Files.list(mine)) {
					for (Path wav : wavs.filter(one -> one.toString().endsWith(".wav")).toList()) sound = wav;
				}
				try (var wavs = Files.list(other)) {
					for (Path wav : wavs.filter(one -> one.toString().endsWith(".wav")).toList()) show("  the sound is the same to the last bit: %s", Files.mismatch(wav, sound) == -1);
				}
			}
		}
	}

	private static List<Path> pngs(Path folder) throws IOException {
		return files(folder).stream().filter(one -> one.toString().endsWith(".png")).sorted().toList();
	}

	private static void tell(WorkerProcess game, String what) throws IOException {
		Path file = game.folder.resolve("do.txt"), next = game.folder.resolve("do.part");
		Files.writeString(next, what);
		Files.move(next, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
	}

	/** Closes the game and waits until it is gone. It must not have crashed, and its settings are what they were. */
	private static void quit(WorkerProcess game, String at) throws Exception {
		tell(game, "stop");
		if (!game.process.waitFor(40, java.util.concurrent.TimeUnit.SECONDS)) throw new AssertionError("the game does not close\n" + game.end());
		if (game.process.exitValue() != 0 || !game.log().contains("person stops at " + at)) throw new AssertionError("the game ended with " + game.process.exitValue() + ", and not at " + at + "\n" + game.end());
		try (var crashes = Files.exists(game.folder.resolve("crash-reports")) ? Files.list(game.folder.resolve("crash-reports")) : java.util.stream.Stream.<Path>empty()) {
			if (crashes.findAny().isPresent()) throw new AssertionError("a crash report\n" + game.end());
		}
		List<String> before = Files.readAllLines(game.folder.resolve("options-before.txt")), after = Files.readAllLines(game.folder.resolve("options.txt"));
		if (!before.equals(after)) throw new AssertionError("the settings are not as before: " + after.stream().filter(line -> !before.contains(line)).toList());
	}

	private static JsonObject status(String job) {
		// An unfinished video has a field for its error, so this is not like the other tools.
		try {
			Process process = new ProcessBuilder(core.toString(), "export_status", "--job_id", job, "--data", data.toString(), "--as", "claude-code", "--json").redirectErrorStream(true).start();
			return JsonParser.parseString(new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	private static List<Path> files(Path folder) throws IOException {
		if (!Files.exists(folder)) return List.of();
		try (var all = Files.walk(folder)) {
			return all.filter(Files::isRegularFile).toList();
		}
	}

	/** Somebody closes the own game in the middle of a video, and also while a recording is open. The video goes on in the next game. */
	private static void closed(JsonObject profile, Map<String, String> development, Path folder, UUID recording) throws Exception {
		TestScene scene = scene(recording, 8);
		Path home = folder.resolve("person"), exports = data.resolve("exports");
		List<Path> there = files(exports);
		String job;
		long kept;
		double took;
		try (WorkerProcess game = WorkerProcess.ofUser(profile, development, data, home, "person")) {
			PreviewCheck.until("the title screen", game, 120, () -> game.log().contains("person ready"));
			tell(game, "tool export_start {\"scene_ids\": [\"" + scene.id + "\"], \"settings\": " + settings(1920, 1080, 60, "mp4_h264") + "}");
			PreviewCheck.until("the order", game, 60, () -> game.log().contains("person export_start "));
			String answer = game.log().lines().filter(line -> line.contains("person export_start ")).findFirst().orElseThrow().replaceFirst("^.*person export_start ", "");
			JsonObject item = JsonParser.parseString(answer).getAsJsonObject().getAsJsonArray("items").get(0).getAsJsonObject();
			if (!item.has("job_id")) throw new AssertionError(answer);
			job = item.get("job_id").getAsString();
			PreviewCheck.until("some pictures", game, 120, () -> status(job).get("frames_done").getAsLong() >= 60);
			long since = System.nanoTime();
			quit(game, "ExportScreen");
			took = (System.nanoTime() - since) / 1e9;
		}
		JsonObject now = status(job);
		kept = now.get("frames_done").getAsLong();
		List<Path> more = new java.util.ArrayList<>(files(exports));
		more.removeAll(there);
		// The name is kept free with an empty file, and what is done lies in a hidden folder.
		for (Path one : List.copyOf(more)) if (one.startsWith(exports.resolve(".unfinished").resolve(job)) || Files.size(one) == 0) more.remove(one);
		if (kept < 60 || kept >= 480 || !List.of("failed", "paused").contains(now.get("state").getAsString())) throw new AssertionError("after the game was closed: " + now);
		if (!more.isEmpty() || !now.getAsJsonArray("output_paths").isEmpty()) throw new AssertionError("half a video is there: " + more + ", " + now);
		show("closed in the middle of a video, %.1f s until the game was gone: no crash, settings as before, no half file; the video is %s with %d of 480 pictures: %s", took, now.get("state").getAsString(), kept, now.get("error"));
		try (WorkerProcess game = WorkerProcess.ofUser(profile, development, data, home, "person")) {
			PreviewCheck.until("the title screen", game, 120, () -> game.log().contains("person ready"));
			tell(game, "open " + recording);
			PreviewCheck.until("the recording", game, 60, () -> game.log().contains("person opened null"));
			StandInCore.sleep(1000);
			quit(game, "");
		}
		try (WorkerProcess game = WorkerProcess.ofUser(profile, development, data, home, "person")) {
			PreviewCheck.until("the title screen", game, 120, () -> game.log().contains("person ready"));
			tell(game, "tool export_resume {\"job_id\": \"" + job + "\"}");
			PreviewCheck.until("the rest of the video", game, 180, () -> status(job).get("state").getAsString().equals("done"));
			quit(game, "");
		}
		Film.find(data);
		Path file = Path.of(status(job).getAsJsonArray("output_paths").get(0).getAsString());
		Film film = new Film(file, 1920, 1080);
		int frames = film.frames((_, _) -> {}), samples = film.sound().length / 2;
		show("closed while a recording was open: no crash, settings as before; gone on in the next game the video has %d pictures and %d samples", frames, samples);
		if (frames != 480 || Math.abs(samples - 8 * 48_000) > 1024) throw new AssertionError("the video is not whole");
	}

	/** Again and again to the same frame in the middle, which is where a graphics card has the most to do at once. Only if asked for. */
	private static void pauses(TestScene scene) {
		long[] often = java.util.stream.LongStream.rangeClosed(1, 24).map(i -> i * 7).toArray();
		Made made = make(scene, settings(960, 540, 20, "png_sequence"), often);
		show("a video with up to %d pauses came to its end after %.1f s", often.length, made.seconds);
	}

	private static JsonObject job(UUID id) {
		// An unfinished video has a field for its error, which is no error of the tool.
		try {
			Process process = new ProcessBuilder(core.toString(), "export_status", "--job_id", id.toString(), "--data", data.toString(), "--as", "claude-code", "--json").redirectErrorStream(true).start();
			JsonObject answer = JsonParser.parseString(new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
			return answer.has("items") ? answer.getAsJsonArray("items").get(0).getAsJsonObject() : answer;
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	private static void tell(String name, UUID id) {
		try {
			new ProcessBuilder(core.toString(), name, "--job_id", id.toString(), "--data", data.toString(), "--as", "claude-code", "--json").redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor();
		} catch (IOException | InterruptedException e) {
			throw new AssertionError(e);
		}
	}

	private record Made(Path file, double seconds, long memory, Optional<Boolean> loud) {}

	/** Orders a video and waits for it. Pauses at these frames and goes on. */
	private static Made make(TestScene scene, String settings, long... pauses) {
		long since = System.nanoTime(), memory = 0;
		JsonObject item = tool(core, data, "export_start", "--scene_ids", scene.id.toString(), "--settings", settings).getAsJsonArray("items").get(0).getAsJsonObject();
		if (!item.has("job_id")) throw new AssertionError(item.toString());
		UUID id = UUID.fromString(item.get("job_id").getAsString());
		boolean loud = false, known = false;
		int next = 0;
		while (true) {
			JsonObject job = job(id);
			String state = job.get("state").getAsString();
			if (state.equals("done")) return new Made(Path.of(job.getAsJsonArray("output_paths").get(0).getAsString()), (System.nanoTime() - since) / 1e9, memory, known ? Optional.of(loud) : Optional.empty());
			if (state.equals("failed") || state.equals("cancelled") || System.nanoTime() - since > 900_000_000_000L) throw new AssertionError(job.toString());
			if (state.equals("paused")) {
				show("  paused at %d", job.get("frames_done").getAsLong());
				tell("export_resume", id);
				next++;
			} else if (next < pauses.length && job.get("frames_done").getAsLong() >= pauses[next]) tell("export_pause", id);
			for (ProcessHandle game : hidden()) {
				memory = Math.max(memory, memory(game.pid()));
				Optional<Boolean> now = Desktop.usesSpeakers(game.pid());
				known |= now.isPresent();
				loud |= now.orElse(false);
			}
			StandInCore.sleep(150);
		}
	}

	/** The games that the core started. */
	private static List<ProcessHandle> hidden() {
		try {
			long pid = JsonParser.parseString(Files.readString(data.resolve("endpoint.json"))).getAsJsonObject().get("pid").getAsLong();
			return ProcessHandle.of(pid).map(one -> one.descendants().filter(child -> child.info().command().orElse("").contains("java")).toList()).orElse(List.of());
		} catch (IOException e) {
			return List.of();
		}
	}

	/** In MB, with its share of the graphics card's memory where that is the same. 0 where it cannot be told. */
	private static long memory(long pid) {
		if (System.getProperty("os.name").startsWith("Windows")) return 0;
		try {
			String text = new String(new ProcessBuilder("/bin/ps", "-o", "rss=", "-p", Long.toString(pid)).start().getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).strip();
			return text.isEmpty() ? 0 : Long.parseLong(text) / 1024;
		} catch (IOException e) {
			return 0;
		}
	}

	private static String settings(int width, int height, int fps, String format) {
		return String.format(Locale.ROOT, "{\"width\": %d, \"height\": %d, \"fps\": %d, \"format\": \"%s\"}", width, height, fps, format);
	}

	/** {@code <launch.cfg of Loom> <folder> <vulkan|opengl> <the real core> <seconds> [<shader pack> <mods for it>]}, from Gradle. */
	public static void main(String[] args) throws Exception {
		Map<String, String> development = new LinkedHashMap<>();
		JsonObject profile = WorkerCheck.profile(Path.of(args[0]), args[2], development);
		Path folder = Path.of(args[1]).toAbsolutePath(), pack = args.length > 5 ? Path.of(args[5]) : null;
		core = Path.of(args[3]);
		data = folder.resolve("teseract");
		kept = folder;
		double seconds = Double.parseDouble(args[4]);
		if (pack != null) profile.getAsJsonArray("jvm_args").add("-Dfabric.addMods=" + args[6]);
		String shared = System.getProperty("teseract.test.shared");
		Path known = shared == null ? null : Path.of(shared).toAbsolutePath().resolve("scene.txt");
		if (known != null) data = known.resolveSibling("teseract");
		if (known != null && Files.exists(known)) {
			System.setProperty("teseract.core.command", core.toString());
			takes(profile, development, folder, Files.readString(known).split(" "));
			return;
		}
		StandInCore.delete(data);
		Files.createDirectories(data);
		Files.writeString(data.resolve("settings.toml"), Film.setting() + "[advanced]\nworker_idle_seconds = 30\n");
		System.setProperty("teseract.core.command", core.toString());
		WorkerProcess game = WorkerProcess.ofUser(profile, development, data, folder.resolve("game"), "preview", own -> PreviewCheck.shaders(own, pack, true));
		try (game) {
			PreviewCheck.until("the user plays", game, 240, () -> game.log().contains("RESULT user second "));
			UUID id = UUID.fromString(game.log().lines().filter(line -> line.contains("RESULT user recording ")).findFirst().orElseThrow().replaceFirst("^.*recording ", "").strip());
			PreviewCheck.until("the recording is saved", game, 30, () -> tool(core, data, "recording_info", "--recording_id", id.toString()).get("state").getAsString().equals("finished"));
			// The numbers are for a computer that does nothing else.
			game.close();
			if (known != null) {
				TestScene still = new TestScene((name, more) -> tool(core, data, name, more), id);
				double[] self = self(id);
				still.track("camera", null, List.of(TestScene.key(0, TestScene.place(self[0] - 9, self[1] + 9, self[2] - 9, -45, 25), "hold")));
				tool(core, data, "scene_set_range", "--scene_id", still.id.toString(), "--in_point", "0", "--out_point", "30");
				Files.writeString(known, id + " " + still.id);
				show("the recording is ready");
				return;
			}
			TestScene busy = scene(id, seconds);
			for (int round = 0; round < (does("speed") ? 2 : 0); round++) {
				Made made = make(busy, settings(1920, 1080, 60, "mp4_h264"));
				Film.find(data);
				show("1920x1080 at 60 fps, %.0f s, %s, round %d: finished after %.1f s%s; the hidden game had %d MB at most; speakers in use: %s; %s", seconds, pack == null ? "without shaders" : "with " + pack.getFileName(), round + 1, made.seconds, round == 0 ? " with the start of a hidden game" : "", made.memory, made.loud.map(String::valueOf).orElse("cannot be told here"), new Film(made.file, 1920, 1080).about());
				if (made.loud.orElse(false)) throw new AssertionError("the hidden game uses the speakers");
				if (round == 0) Files.copy(made.file, folder.resolve(pack == null ? "plain.mp4" : "shaders.mp4"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
			}
			if (does("closed")) closed(profile, development, folder, id);
			if (does("time")) time(id);
			if (does("joint")) joint(busy);
			if (does("again")) again(scene(id, 1.5), Integer.getInteger("teseract.test.times", 60));
			if (does("queue")) queue(scene(id, 1.5), Integer.getInteger("teseract.test.times", 60) / 3);
			if (does("cuts")) cuts(id, folder.resolve("cuts-" + System.currentTimeMillis()));
			if (does("pauses")) pauses(busy);
			if (does("previews") && pack != null) {
				// Sodium stays. The next hidden game takes over that the user has switched the pack off.
				PreviewCheck.shaders(folder.resolve("game"), pack, false);
				long end = System.nanoTime() + 90_000_000_000L;
				while (!hidden().isEmpty()) {
					if (System.nanoTime() > end) throw new AssertionError("the hidden game stays");
					StandInCore.sleep(500);
				}
			}
			if (does("previews")) previews(busy, folder.resolve("previews-" + System.currentTimeMillis()), seconds);
		} finally {
			// It would stay for two minutes, and on Windows whoever started this check waits for it.
			CoreEnd.end(core, data);
		}
	}

	private static TestScene scene(UUID recording, double seconds) {
		TestScene scene = new TestScene((name, args) -> tool(core, data, name, args), recording);
		scene.track("orbit", "{\"target_uuid\": \"" + player(recording) + "\", \"start_angle\": 200}", List.of(TestScene.key(0, "{\"radius\": 9, \"height\": 5, \"degrees_per_second\": 12}", "linear"), TestScene.key(seconds, "{\"radius\": 15, \"height\": 8, \"degrees_per_second\": 12}", "linear")));
		scene.track("time_of_day", null, List.of(TestScene.key(0, "10500", "linear"), TestScene.key(seconds, "12300", "linear")));
		return scene;
	}

	private static String player(UUID recording) {
		for (var one : tool(core, data, "summary_at", "--recording_id", recording.toString(), "--tick", "10").getAsJsonArray("entities")) if (one.getAsJsonObject().get("kind").getAsString().equals("player")) return one.getAsJsonObject().get("uuid").getAsString();
		throw new AssertionError("no player");
	}

	/** The camera stands. A second at full speed, one at a tenth, and one in which the world is frozen: then nothing moves, neither leaves nor clouds nor water nor what a shader pack draws by its own clock. */
	private static void time(UUID recording) {
		TestScene scene = new TestScene((name, args) -> tool(core, data, name, args), recording);
		double[] self = self(recording);
		String place = TestScene.place(self[0] - 9, self[1] + 9, self[2] - 9, -45, 25);
		scene.track("camera", null, List.of(TestScene.key(0, place, "hold")));
		scene.track("time_of_day", null, List.of(TestScene.key(0, "4000", "hold")));
		scene.track("speed", null, List.of(TestScene.key(0, "1", "hold"), TestScene.key(2, "0.1", "hold"), TestScene.key(4, "0", "hold"), TestScene.key(8, "1", "hold"), TestScene.key(9, "1", "hold")));
		List<Picture> all = ExportTest.pictures(make(scene, settings(960, 540, 20, "png_sequence")).file).stream().map(ExportTest::picture).toList();
		double normal = change(all, 10, 40), slow = change(all, 50, 80), frozen = change(all, 100, 160), after = change(all, 161, 180);
		// A pack smooths edges with noise that is different on every picture, also when nothing moves. The middle of ten pictures is without it. For half a second after the world has stopped, what moved before is still in it.
		double moves = apart(all, 5, 25), crawls = apart(all, 45, 65), soon = (apart(all, 100, 110) + apart(all, 120, 130) + apart(all, 138, 148)) / 3, stands = apart(all, 100, 148);
		show("a camera that stands: from one picture to the next %.3f%% of the pixels change at full speed, %.3f%% at a tenth, %.3f%% while the world is frozen, %.3f%% when it goes on", 100 * normal, 100 * slow, 100 * frozen, 100 * after);
		show("  without the noise of the pack: %.3f%% after a second at full speed, %.3f%% after a second at a tenth, in a frozen world %.3f%% after half a second and %.3f%% after 2.4 seconds", 100 * moves, 100 * crawls, 100 * soon, 100 * stands);
		if (moves < 0.0005) throw new AssertionError("nothing moves at all");
		// What is left of the noise is there after half a second as well. A clock that runs on would have gone five times as far.
		if (frozen > 0.01 || stands > 2 * soon + 0.001 || stands > moves / 4 || crawls > moves) throw new AssertionError("something does not go by the time of the scene");
	}

	/** The part of the pixels that is different between the middle of ten pictures from here and of ten from there. */
	private static double apart(List<Picture> all, int from, int to) {
		int[] one = sum(all, from), other = sum(all, to);
		int count = 0;
		for (int i = 0; i < one.length; i += 3) if (Math.abs(one[i] - other[i]) > 30 || Math.abs(one[i + 1] - other[i + 1]) > 30 || Math.abs(one[i + 2] - other[i + 2]) > 30) count++;
		return count / (one.length / 3.0);
	}

	private static int[] sum(List<Picture> all, int from) {
		int[] sum = new int[all.getFirst().pixels().length * 3];
		for (Picture one : all.subList(from, from + 10)) for (int i = 0; i < one.pixels().length; i++) for (int part = 0; part < 3; part++) sum[3 * i + part] += one.pixels()[i] >> 8 * part & 255;
		return sum;
	}

	/** How much is different from picture to picture, on average. */
	private static double change(List<Picture> all, int from, int to) {
		return java.util.stream.IntStream.range(from, to).parallel().mapToDouble(i -> all.get(i).difference(all.get(i - 1))).average().orElseThrow();
	}

	private static double[] differences(List<Path> a, List<Path> b) {
		return java.util.stream.IntStream.range(0, a.size()).parallel().mapToDouble(i -> ExportTest.picture(a.get(i)).difference(ExportTest.picture(b.get(i)))).toArray();
	}

	/** Where two videos differ most, and keeps those two pictures. */
	private static void tell(String name, List<Path> a, List<Path> b, double[] all) {
		int worst = 0;
		for (int i = 0; i < all.length; i++) if (all[i] > all[worst]) worst = i;
		if (all[worst] <= 0.01) return;
		Picture one = ExportTest.picture(a.get(worst)), other = ExportTest.picture(b.get(worst));
		show("  %s: picture %d: %s", name, worst, where(one, other));
		one.save(kept.resolve(name + "-one.png"));
		other.save(kept.resolve(name + "-other.png"));
	}

	private static List<Integer> over(double[] all) {
		return java.util.stream.IntStream.range(0, all.length).filter(i -> all[i] > 0.01).boxed().toList();
	}

	/** How much of each part of a picture is different, in percent, 8 parts beside each other and 5 over each other, and the mean change of the brightness. */
	private static String where(Picture a, Picture b) {
		int[][] count = new int[5][8];
		long change = 0;
		for (int i = 0; i < a.pixels().length; i++) {
			int p = a.pixels()[i], q = b.pixels()[i], most = 0;
			for (int shift = 0; shift < 24; shift += 8) {
				int now = (q >> shift & 255) - (p >> shift & 255);
				most = Math.max(most, Math.abs(now));
				change += now;
			}
			if (most > 6) count[i / a.width() * 5 / a.height()][i % a.width() * 8 / a.width()]++;
		}
		StringBuilder text = new StringBuilder(String.format(Locale.ROOT, "brightness %+.3f, parts", change / 3.0 / a.pixels().length));
		for (int[] row : count) {
			text.append(" |");
			for (int one : row) text.append(' ').append(100 * one * 40 / a.pixels().length);
		}
		return text.toString();
	}

	/** The same short video again and again in the same game: every one has to look like the first. What a shader pack keeps is thrown away and made again between them. */
	private static void again(TestScene scene, int times) {
		String settings = settings(960, 540, 20, "png_sequence");
		List<Path> first = ExportTest.pictures(make(scene, settings).file);
		int bad = 0;
		for (int i = 0; i < times; i++) {
			List<Path> next = ExportTest.pictures(make(scene, settings).file);
			double[] all = differences(first, next);
			if (!over(all).isEmpty()) show("  video %d: up to %.3f%% of the pixels of a picture differ from the first video; over 1%%: %s", i + 2, 100 * java.util.Arrays.stream(all).max().orElseThrow(), over(all));
			if (!over(all).isEmpty()) tell("again-" + (i + 2), first, next, all);
			bad += over(all).size();
		}
		show("%d videos after the first: %d pictures of %d look different", times, bad, times * first.size());
		if (bad > 0) throw new AssertionError("the same video does not always look the same");
	}

	/**
	 * All ordered at once, so that the hidden game begins each one right after the one before. Between two videos it draws in the size of its window only a few times or not at all, and that is where Iris once took
	 * the pictures of the video before for those of the next one.
	 */
	private static void queue(TestScene scene, int times) {
		String settings = settings(960, 540, 20, "png_sequence");
		List<UUID> jobs = new java.util.ArrayList<>();
		for (int i = 0; i < times; i++) jobs.add(UUID.fromString(tool(core, data, "export_start", "--scene_ids", scene.id.toString(), "--settings", settings).getAsJsonArray("items").get(0).getAsJsonObject().get("job_id").getAsString()));
		List<Path> first = null;
		int bad = 0, wrong = 0, count = 0;
		for (int i = 0; i < times; i++) {
			JsonObject job = job(jobs.get(i));
			for (long since = System.nanoTime(); !job.get("state").getAsString().equals("done"); job = job(jobs.get(i))) {
				String state = job.get("state").getAsString();
				if (state.equals("failed") || state.equals("cancelled") || System.nanoTime() - since > 300_000_000_000L) throw new AssertionError(job.toString());
				StandInCore.sleep(300);
			}
			List<Path> next = ExportTest.pictures(Path.of(job.getAsJsonArray("output_paths").get(0).getAsString()));
			if (first == null) {
				first = next;
				continue;
			}
			double[] all = differences(first, next);
			count += all.length;
			if (over(all).isEmpty()) continue;
			show("  video %d of the queue: up to %.3f%% of the pixels of a picture differ from the first video; over 1%%: %s", i + 1, 100 * java.util.Arrays.stream(all).max().orElseThrow(), over(all));
			tell("queue-" + (i + 1), first, next, all);
			bad += over(all).size();
			wrong++;
		}
		show("%d videos ordered at once: %d pictures of %d look different, in %d videos", times, bad, count, wrong);
		if (bad > 0) throw new AssertionError("the same video does not always look the same");
	}

	/** In one go, once more, and with two pauses. */
	private static void joint(TestScene scene) throws IOException {
		String settings = settings(960, 540, 20, "png_sequence");
		Made whole = make(scene, settings), again = make(scene, settings), parts = make(scene, settings, 50, 120);
		List<Path> a = ExportTest.pictures(whole.file), b = ExportTest.pictures(again.file), c = ExportTest.pictures(parts.file);
		if (a.size() != b.size() || a.size() != c.size()) throw new AssertionError(a.size() + ", " + b.size() + ", " + c.size() + " pictures");
		double[] usual = differences(a, b), later = differences(a, c), last = differences(b, c);
		boolean sound = java.util.Arrays.equals(ExportTest.sound(whole.file), ExportTest.sound(parts.file));
		int worst = 0;
		for (int i = 0; i < later.length; i++) if (later[i] > later[worst]) worst = i;
		show("%d pictures with two pauses: at most %.3f%% of the pixels of a picture (number %d) differ from the video in one go, %.3f%% when it is just made again; the sound is the same to the last bit: %s", a.size(), 100 * later[worst], worst, 100 * java.util.Arrays.stream(usual).max().orElseThrow(), sound);
		show("  the second against the one with pauses: at most %.3f%%; pictures over 1%%: made again %s, with pauses %s, second against pauses %s", 100 * java.util.Arrays.stream(last).max().orElseThrow(), over(usual), over(later), over(last));
		tell("again", a, b, usual);
		tell("pauses", a, c, later);
		if (later[worst] > 0.01 || !over(usual).isEmpty() || !sound) throw new AssertionError("a pause leaves a trace, or the same video does not always look the same: " + java.util.Arrays.toString(later));
	}

	/** A preview comes from another place in the recording and waits longer until all land must be there. A picture of a video has to show the same. Without a shader pack, which draws a camera that moves in another way than one that stands. */
	private static void previews(TestScene scene, Path out, double seconds) throws IOException {
		List<Path> video = ExportTest.pictures(make(scene, settings(960, 540, 20, "png_sequence")).file);
		int count = 24;
		double[] times = java.util.stream.IntStream.range(0, count).mapToDouble(i -> Math.round((i + 0.5) / count * seconds * 20) / 20.0).toArray();
		var items = tool(core, data, "preview_frames", "--scene_id", scene.id.toString(), "--t", TestScene.moments(times), "--width", "960", "--height", "540", "--out", out.toString()).getAsJsonArray("items");
		double most = 0;
		for (int i = 0; i < count; i++) {
			Path path = Path.of(items.get(i).getAsJsonObject().get("path").getAsString());
			double now = ExportTest.picture(path).difference(ExportTest.picture(video.get((int) Math.round(times[i] * 20))));
			if (now > 0.01) show("  at %.2f s %.3f%% of the pixels differ from %s", times[i], 100 * now, path);
			most = Math.max(most, now);
		}
		show("%d pictures of the video against previews of the same moments: at most %.3f%% of the pixels differ", count, 100 * most);
		if (most > 0.01) throw new AssertionError("the video shows something else than the previews");
	}
}
