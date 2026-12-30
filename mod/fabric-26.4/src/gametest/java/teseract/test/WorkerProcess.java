package teseract.test;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** A hidden game, started the way the core will do it: from the description that the user's game gave. See section 11 of the protocol. */
final class WorkerProcess implements AutoCloseable {
	/** As soon as this file is in its folder, the game quits. */
	static final String QUIT = "quit.txt";
	final UUID id = UUID.randomUUID();
	final Path folder;
	final Path output;
	final Path probe;
	final Process process;

	/**
	 * {@code profile} is that of a {@code launch_profile}. {@code development} are the settings that Loom adds in a development environment and that
	 * a real installation does not need.
	 */
	WorkerProcess(JsonObject profile, Map<String, String> development, Path data, Path folder, List<String> more) throws IOException {
		this(profile, development, data, folder, more, null, _ -> {});
	}

	/** Not a hidden game but a second one of the user, which records by itself. {@code end} is what happens to it, see {@link SecondGame}. */
	static WorkerProcess ofUser(JsonObject profile, Map<String, String> development, Path data, Path folder, String end) throws IOException {
		return ofUser(profile, development, data, folder, end, _ -> {});
	}

	/** {@code prepare} may put files into its folder. */
	static WorkerProcess ofUser(JsonObject profile, Map<String, String> development, Path data, Path folder, String end, java.util.function.Consumer<Path> prepare) throws IOException {
		return new WorkerProcess(profile, development, data, folder, List.of(), end, prepare);
	}

	/** One that goes to a server right away, see {@link OtherServerTest}. */
	static WorkerProcess onServer(JsonObject profile, Map<String, String> development, Path data, Path folder, String address) throws IOException {
		return new WorkerProcess(profile, development, data, folder, List.of("--quickPlayMultiplayer", address), "server", _ -> {});
	}

	private WorkerProcess(JsonObject profile, Map<String, String> development, Path data, Path folder, List<String> more, @org.jspecify.annotations.Nullable String second, java.util.function.Consumer<Path> prepare) throws IOException {
		this.folder = folder;
		output = folder.resolve("output.txt");
		probe = folder.resolve("probe.jsonl");
		// Whatever an earlier run left would look like a result.
		if (Files.exists(folder)) try (var old = Files.walk(folder)) {
			for (Path one : old.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(one);
		}
		Files.createDirectories(folder);
		// What a user may have set. The sound stays off all the same, in case that the mod fails at what is tested here.
		// As a player has it, but as fast as it goes.
		if ("bench".equals(second) || "preview".equals(second) || "person".equals(second)) Files.writeString(folder.resolve("options.txt"), "soundCategory_master:0.0\nonboardAccessibility:false\npauseOnLostFocus:false\nrenderDistance:12\nsimulationDistance:8\nenableVsync:false\nmaxFps:260\ninactivityFpsLimit:\"minimized\"\n");
		else if (second != null) Files.writeString(folder.resolve("options.txt"), "soundCategory_master:0.0\nonboardAccessibility:false\npauseOnLostFocus:false\nrenderDistance:6\nsimulationDistance:5\n");
		else Files.writeString(folder.resolve("options.txt"), "soundCategory_master:0.0\nfullscreen:true\nnarrator:1\npauseOnLostFocus:true\nenableVsync:true\nmaxFps:260\n");
		prepare.accept(folder);
		List<String> command = new ArrayList<>();
		for (String arg : texts(profile, "jvm_args")) {
			if (!arg.startsWith("-Xmx") && !arg.startsWith("-Dfabric.dli.") && !arg.startsWith("-Dfabric.client.gametest")) command.add(arg);
		}
		development.forEach((name, value) -> command.add("-D" + name + "=" + value));
		command.addAll(List.of("bench".equals(second) ? "-Xmx3G" : "-Xmx1G", "-XX:ActiveProcessorCount=7", "-Dteseract.data=" + data));
		for (String name : List.of("teseract.test.rounds", "teseract.test.parts", "teseract.test.walk", "teseract.test.points", "teseract.test.ticks", "teseract.test.out", "teseract.test.windowless", "teseract.test.content", "teseract.core.command")) if (System.getProperty(name) != null) command.add("-D" + name + "=" + System.getProperty(name));
		command.add("-Dteseract.test.quit=" + folder.resolve(QUIT));
		command.addAll(second == null ? List.of("-Dteseract.worker=" + id, "-Dteseract.test.probe=" + probe) : List.of("-Dteseract.test.second=" + second));
		command.addAll(List.of("-cp", String.join(File.pathSeparator, texts(profile, "class_path")), profile.get("main_class").getAsString()));
		List<String> game = texts(profile, "game_args");
		for (int i = 0; i < game.size(); i++) {
			if (game.get(i).equals("--gameDir")) i++;
			else command.add(game.get(i));
		}
		command.addAll(List.of("--gameDir", folder.toString(), "--accessToken", "none", "--offlineDeveloperMode"));
		command.addAll(more);
		// The class path is too long for a command line on Windows.
		Path args = folder.resolve("args.txt");
		Files.write(args, command.stream().map(arg -> '"' + arg.replace("\\", "\\\\").replace("\"", "\\\"") + '"').toList());
		ProcessBuilder builder = new ProcessBuilder(profile.get("java").getAsString(), "@" + args).directory(folder.toFile()).redirectErrorStream(true).redirectOutput(output.toFile());
		if (second != null && System.getProperty("teseract.test.windowless") != null) builder.environment().put("SDL_VIDEO_DRIVER", "offscreen");
		process = builder.start();
	}

	private static List<String> texts(JsonObject from, String name) {
		JsonArray all = from.getAsJsonArray(name);
		return all.asList().stream().map(one -> one.getAsString()).toList();
	}

	String log() {
		try {
			return Files.exists(output) ? Files.readString(output) : "";
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	/** The end of the log, for messages. */
	String end() {
		List<String> lines = log().lines().toList();
		return String.join("\n", lines.subList(Math.max(0, lines.size() - 60), lines.size()));
	}

	/** Asks it to quit as a player does, see {@link WorkerProbe}. By force only if it does not, since it draws. */
	@Override
	public void close() {
		try {
			if (process.isAlive()) {
				Files.writeString(folder.resolve(QUIT), "");
				if (process.waitFor(20, TimeUnit.SECONDS)) return;
				org.slf4j.LoggerFactory.getLogger("teseract-test").warn("a second game did not quit when it was asked, and is ended by force: {}", folder);
			}
			process.destroyForcibly();
			process.waitFor(20, TimeUnit.SECONDS);
		} catch (IOException e) {
			throw new AssertionError(e);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}
}
