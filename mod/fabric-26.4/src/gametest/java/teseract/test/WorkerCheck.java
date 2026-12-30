package teseract.test;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import javax.imageio.ImageIO;

/**
 * Starts hidden games and looks at them from outside and from inside. {@link WorkerTest} uses it beside a running game. Alone
 * ({@code gradlew runWorkerCheck}) it needs no screen, so it also runs on a computer nobody is signed in to.
 */
final class WorkerCheck {
	/** Waits until something is true, however the caller has to wait. */
	interface Waiting {
		void until(String what, BooleanSupplier fine);
	}

	private final StandInCore core;
	private final JsonObject profile;
	private final Map<String, String> development;
	private final Waiting waiting;
	private final boolean windowless;
	private final String expected;

	/** {@code expected}: how the hidden game should draw in the end. */
	WorkerCheck(StandInCore core, JsonObject profile, Map<String, String> development, String expected, boolean windowless, Waiting waiting) {
		this.core = core;
		this.profile = profile;
		this.development = development;
		this.expected = expected;
		this.windowless = windowless;
		this.waiting = waiting;
	}

	static void check(boolean fine, String what) {
		if (!fine) throw new AssertionError(what);
	}

	private Path folder(String name) {
		return core.data.resolve("workers").resolve(name);
	}

	private List<StandInCore.Heard> from(WorkerProcess worker, String type) {
		return core.heard().stream().filter(heard -> worker.id.toString().equals(heard.clientId()) && (heard.what().equals(type) || heard.is(type))).toList();
	}

	private List<String> states(WorkerProcess worker) {
		return from(worker, "worker_state").stream().map(heard -> heard.head().get("state").getAsString()).toList();
	}

	private void until(WorkerProcess worker, String what, BooleanSupplier fine) {
		try {
			waiting.until(what, () -> fine.getAsBoolean() || !worker.process.isAlive());
		} catch (AssertionError e) {
			throw new AssertionError(e.getMessage() + "\n" + worker.end(), e);
		}
		check(fine.getAsBoolean(), what + ": the hidden game ended with " + (worker.process.isAlive() ? "-" : worker.process.exitValue()) + "\n" + worker.end());
	}

	private static void ended(WorkerProcess worker, Waiting waiting, int code) {
		waiting.until("the hidden game ends", () -> !worker.process.isAlive());
		check(worker.process.exitValue() == code, "ended with " + worker.process.exitValue() + "\n" + worker.end());
	}

	/** The whole life of a hidden game. Returns a line for the report. */
	String life() throws IOException {
		List<com.google.gson.JsonElement> args = profile.getAsJsonArray("game_args").asList();
		Path skin = SkinProbe.cached(Path.of(args.get(args.indexOf(new com.google.gson.JsonPrimitive("--assetsDir")) + 1).getAsString()));
		// The tests share this folder; the core gives hidden games one of their own.
		Files.deleteIfExists(skin);
		try {
			return life(skin);
		} finally {
			Files.deleteIfExists(skin);
		}
	}

	private String life(Path skin) throws IOException {
		try (SkinHost internet = new SkinHost(); WorkerProcess worker = new WorkerProcess(profile, development, core.data, folder("life"), internet.options()); Desktop desktop = new Desktop(worker.process.pid(), worker.folder)) {
			long start = System.nanoTime();
			until(worker, "it says hello", () -> !from(worker, "connected").isEmpty());
			check("worker".equals(from(worker, "connected").getFirst().role()), "its role");
			until(worker, "it is ready", () -> states(worker).contains("ready"));
			double ready = (System.nanoTime() - start) / 1e9;
			JsonObject state = from(worker, "worker_state").getLast().head();
			check(state.has("graphics") && state.get("graphics").getAsString().equals(expected), "it reports " + state);
			until(worker, "it draws", () -> Files.exists(worker.folder.resolve("picture-small.png")) && worker.folder.resolve("picture-small.png").toFile().length() > 0 && probes(worker).size() >= 6);
			check(states(worker).equals(List.of("starting", "ready", "busy", "ready")), "states " + states(worker));
			// Now it rests.
			long cpu = cpu(worker), since = System.nanoTime();
			waiting.until("it rests for ten seconds", () -> System.nanoTime() - since > 10_000_000_000L);
			double busy = (cpu(worker) - cpu) * 100.0 / (System.nanoTime() - since);
			for (JsonObject probe : probes(worker)) {
				check(probe.get("graphics").getAsString().equalsIgnoreCase(expected) && probe.get("windowless").getAsBoolean() == windowless
						&& probe.get("video_driver").getAsString().equals("offscreen") == windowless && (windowless || probe.get("hidden").getAsBoolean())
						&& !probe.get("keyboard").getAsBoolean() && !probe.get("mouse").getAsBoolean()
						&& !probe.get("mouse_grabbed").getAsBoolean() && !probe.get("paused").getAsBoolean() && probe.get("loopback").getAsBoolean() && probe.get("sound_running").getAsBoolean(), probe.toString());
			}
			int resting = probes(worker).getLast().get("fps").getAsInt();
			check(resting <= 5, resting + " frames a second at rest");
			picture(worker.folder.resolve("picture-large.png"), 1280, 720);
			picture(worker.folder.resolve("picture-small.png"), 640, 360);
			skins(worker, internet);
			check(Files.exists(skin), "the skin is kept for the next time");
			desktop.lines().forEach(line -> check(line.startsWith("seen=0 ") && line.endsWith("front=false"), "on the desktop: " + line));
			check(desktop.lines().size() > 20, "the desktop was watched: " + desktop.lines());
			check(!Desktop.usesSpeakers(worker.process.pid()).orElse(false), "it keeps the speakers open");
			check(from(worker, "launch_profile").isEmpty(), "it does not describe itself");
			core.send("{\"type\": \"worker_stop\"}");
			ended(worker, waiting, 0);
			check(states(worker).getLast().equals("stopping") && !from(worker, "goodbye").isEmpty(), "its last words: " + states(worker));
			Map<String, Long> seen = desktop.lines().stream().collect(Collectors.groupingBy(line -> line, TreeMap::new, Collectors.counting()));
			return String.format(Locale.ROOT, "%s, %s; ready after %.1f s; at rest %d fps and %.1f %% of one processor; desktop %s", expected, windowless ? "no window" : "hidden window", ready, resting, busy, seen);
		}
	}

	/** Players of a recording look as they do in the user's game, and the only thing the hidden game fetches for that is the picture. */
	private void skins(WorkerProcess worker, SkinHost internet) throws IOException {
		JsonObject last = probes(worker).getLast();
		check(last.get("skin").getAsString().startsWith("minecraft:skins/") && last.get("skin").getAsString().endsWith("SLIM"), "the recorded skin: " + last + " asked " + internet.asked() + "\n" + worker.end());
		check(!last.get("skin_unsigned").getAsString().contains(":skins/"), "without a signature: " + last);
		check(!last.get("skin_foreign").getAsString().contains(":skins/"), "from another host: " + last);
		check(internet.asked().equals(List.of("textures.minecraft.net/texture/" + SkinProbe.HASH)), "it asked for " + internet.asked());
		BufferedImage image = ImageIO.read(worker.folder.resolve("picture-skin.png").toFile());
		int count = 0;
		for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) if ((image.getRGB(x, y) & 0xFFFFFF) == SkinHost.COLOR) count++;
		check(count >= 64 * 64, "the face is drawn: " + count);
	}

	/** Without its core a hidden game ends, and no window or program is left behind. Also if its background threads have just begun to build shaders. */
	void endsWithItsCore(Runnable killCore) throws IOException {
		try (WorkerProcess worker = new WorkerProcess(profile, development, core.data, folder("orphan"), List.of())) {
			until(worker, "it is ready", () -> states(worker).contains("ready"));
			Files.writeString(worker.folder.resolve(WorkerProbe.RELOAD), "");
			long before = System.nanoTime();
			killCore.run();
			ended(worker, waiting, 0);
			check(worker.log().contains("ms for its background threads"), "it did not wait for them: " + worker.end());
			check(System.nanoTime() - before < 15_000_000_000L, "it took too long to end");
		}
	}

	/** Nobody answers, as when the core died right after it had started the game. The game says so and ends before it opens the graphics card. */
	void endsWithoutACore() throws IOException {
		Path nobody = core.data.resolveSibling("nobody");
		try (WorkerProcess worker = new WorkerProcess(profile, development, nobody, nobody.resolve("workers").resolve("1"), List.of())) {
			ended(worker, waiting, 6);
			check(worker.log().contains("No core answers, so the hidden game ends before it has begun"), "it does not say why: " + worker.end());
			check(!worker.log().contains("Using graphics backend"), "it has opened the graphics card: " + worker.end());
		}
	}

	/** In the user's own folder it would change the user's settings, so it does not even begin. */
	void refusesAForeignFolder() throws IOException {
		try (WorkerProcess worker = new WorkerProcess(profile, development, core.data, core.data.resolveSibling("foreign"), List.of())) {
			ended(worker, waiting, 4);
		}
	}

	/** Java does not know it for another program on a Mac, but {@code ps} does: minutes, seconds and hundredths. */
	private static long cpu(WorkerProcess worker) throws IOException {
		var known = worker.process.info().totalCpuDuration();
		if (known.isPresent()) return known.get().toNanos();
		Process ps = new ProcessBuilder("/bin/ps", "-o", "time=", "-p", Long.toString(worker.process.pid())).start();
		double seconds = 0;
		for (String part : new String(ps.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.US_ASCII).strip().split(":")) seconds = seconds * 60 + Double.parseDouble(part);
		return (long) (seconds * 1e9);
	}

	private static List<JsonObject> probes(WorkerProcess worker) {
		try {
			if (!Files.exists(worker.probe)) return List.of();
			return Files.readString(worker.probe).lines().map(line -> JsonParser.parseString(line).getAsJsonObject()).toList();
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	/** It has this size, and something is on it. */
	private static void picture(Path file, int width, int height) throws IOException {
		BufferedImage image = ImageIO.read(file.toFile());
		check(image.getWidth() == width && image.getHeight() == height, file + " is " + image.getWidth() + "x" + image.getHeight());
		Set<Integer> colors = new HashSet<>();
		for (int y = 0; y < height; y += 7) for (int x = 0; x < width; x += 7) colors.add(image.getRGB(x, y));
		check(colors.size() > 200, file + " has only " + colors.size() + " colors");
	}

	/** The settings Loom gives a game in a development environment, and its extra arguments. */
	private static Map<String, String> loom(Path config, JsonArray arguments) throws IOException {
		Map<String, String> settings = new LinkedHashMap<>();
		String section = "";
		for (String line : Files.readAllLines(config)) {
			if (line.isBlank()) continue;
			if (!Character.isWhitespace(line.charAt(0))) section = line.strip();
			else if (section.endsWith("Args")) arguments.add(line.strip());
			else if (section.equals("commonProperties") || section.equals("clientProperties")) settings.put(line.strip().split("=", 2)[0], line.strip().split("=", 2)[1]);
		}
		return settings;
	}

	/** How to start a game with the class path of this program. Fills {@code development} with what Loom adds. */
	static JsonObject profile(Path config, String graphics, Map<String, String> development) throws IOException {
		JsonObject profile = new JsonObject();
		JsonArray game = new JsonArray(), jvm = new JsonArray(), path = new JsonArray();
		development.putAll(loom(config, game));
		List.of("--version", "26.4.1", "--graphicsBackend", graphics.toUpperCase(Locale.ROOT)).forEach(game::add);
		if (System.getProperty("os.name").startsWith("Mac")) jvm.add("-XstartOnFirstThread");
		jvm.add("--enable-native-access=ALL-UNNAMED");
		for (String entry : System.getProperty("java.class.path").split(File.pathSeparator)) path.add(entry);
		profile.addProperty("java", ProcessHandle.current().info().command().orElseThrow());
		profile.addProperty("main_class", "net.fabricmc.loader.impl.launch.knot.KnotClient");
		profile.add("jvm_args", jvm);
		profile.add("class_path", path);
		profile.add("game_args", game);
		return profile;
	}

	/** {@code <launch.cfg of Loom> <data folder> <vulkan|opengl> [<expected graphics>]}. The class path of this program is that of the game. */
	public static void main(String[] args) throws Exception {
		String wanted = args[2], expected = args.length > 3 ? args[3] : wanted;
		Map<String, String> development = new LinkedHashMap<>();
		JsonObject profile = profile(Path.of(args[0]), wanted, development);
		try (StandInCore core = new StandInCore(Path.of(args[1]).toAbsolutePath(), "worker-check", "").start()) {
			core.await("its start", heard -> heard.what().equals("started"));
			WorkerCheck check = new WorkerCheck(core, profile, development, expected, expected.equals("vulkan"), (what, fine) -> {
				long end = System.nanoTime() + 90_000_000_000L;
				while (!fine.getAsBoolean()) {
					check(System.nanoTime() < end, "waited in vain: " + what);
					StandInCore.sleep(50);
				}
			});
			System.out.println("RESULT wanted " + wanted + ": " + check.life());
			check.refusesAForeignFolder();
			System.out.println("RESULT a foreign folder is refused");
			check.endsWithItsCore(core::kill);
			System.out.println("RESULT it ends with its core");
		}
	}
}
