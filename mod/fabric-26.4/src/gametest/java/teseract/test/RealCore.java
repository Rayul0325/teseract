package teseract.test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import teseract.core.Core;
import teseract.core.CoreProgram;
import teseract.core.DataFolder;

/** The real core program for a game test, in place of the stand-in. What the mod starts only starts the core, so the core is found by the number in {@code endpoint.json}. */
final class RealCore implements AutoCloseable {
	private static final Path PROGRAM = Path.of(System.getProperty("teseract.test.core", ""));
	final Path data = DataFolder.find();
	private final ClientGameTestContext context;

	static boolean isThere() {
		return Files.isRegularFile(PROGRAM);
	}

	/** {@code setting} is a line for {@code settings.toml}, or empty. Returns when the game is connected. */
	RealCore(ClientGameTestContext context, String setting) {
		this.context = context;
		try {
			Files.createDirectories(data);
			// The guide for the first time lies over pictures that tests compare. Only its own test wants it.
			Files.writeString(data.resolve("settings.toml"), setting.contains("show_onboarding") ? setting : "show_onboarding = false\n" + setting);
		} catch (IOException e) {
			throw new AssertionError(e);
		}
		ProcessHandle before = Core.program().last();
		System.setProperty(CoreProgram.COMMAND, PROGRAM.toString());
		if (before != null) before.destroyForcibly();
		Core.client().retryNow();
		connected();
	}

	/** Waits until the game is connected to a core that is alive. Right after {@link #kill} the game may not have noticed yet, and still says that it is connected to the old one. */
	void connected() {
		GameCore.until(context, "the real core", () -> process() != null && context.computeOnClient(_ -> Core.client().isConnected()));
	}

	/** The core itself, or null if it does not run. */
	ProcessHandle process() {
		return CoreEnd.core(data);
	}

	/** As hard as the system can. The mod notices and starts it again. On Windows its hidden games close before, see {@link CoreEnd}. */
	void kill() {
		ProcessHandle core = process();
		if (core == null) throw new AssertionError("no core to kill");
		if (!ProcessHandle.current().supportsNormalTermination()) {
			if (!CoreEnd.letGamesGo(PROGRAM, data, false)) org.slf4j.LoggerFactory.getLogger("teseract-test").warn("RESULT the hidden games of a core did not close when asked, and are ended with it by force: {}", data);
		}
		core.destroyForcibly();
		GameCore.until(context, "the core is gone", () -> !core.isAlive());
	}

	/** Kills it and waits for the next one. */
	void killAndReturn() {
		kill();
		connected();
	}

	private final java.util.Map<Process, Path> begun = new java.util.HashMap<>();

	/** Uses a tool on the command line, as Claude Code or a script would, while the game goes on. The answer, or {@code {"error": …}}. */
	JsonObject tool(String name, String... args) {
		Process process = begin(name, args);
		GameCore.until(context, name, () -> !process.isAlive());
		return answer(process);
	}

	/** An argument for {@link ProcessBuilder}. On Windows Java leaves out the quotes inside of it, which every JSON has. */
	static String quoted(String arg) {
		return System.getProperty("os.name").startsWith("Windows") ? arg.replace("\"", "\\\"") : arg;
	}

	/** Only begins it. */
	Process begin(String name, String... args) {
		try {
			List<String> command = new ArrayList<>(List.of(PROGRAM.toString(), name));
			for (String arg : args) command.add(quoted(arg));
			command.addAll(List.of("--data", data.toString(), "--as", "claude-code", "--json"));
			Path out = Files.createTempFile("teseract-tool", ".json");
			Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(out.toFile()).start();
			begun.put(process, out);
			return process;
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	/** What it said, once it has ended. */
	JsonObject answer(Process process) {
		try {
			Path out = begun.remove(process);
			String text = Files.readString(out);
			Files.delete(out);
			try {
				return JsonParser.parseString(text).getAsJsonObject();
			} catch (RuntimeException e) {
				throw new AssertionError(process.info().commandLine() + " ended with " + process.exitValue() + " and said: " + text, e);
			}
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	/** The same, and it has to work. */
	JsonObject ok(String name, String... args) {
		JsonObject answer = tool(name, args);
		if (answer.has("error")) throw new AssertionError(name + ": " + answer);
		return answer;
	}

	/** Asks again and again. The thread of Java that would tell has so small a stack that it broke once, and then nobody ever hears of the end. */
	static void awaitEnd(ProcessHandle process) {
		long end = System.nanoTime() + 60_000_000_000L;
		while (process.isAlive()) {
			if (System.nanoTime() > end) throw new AssertionError(process.pid() + " does not end");
			try {
				Thread.sleep(20);
			} catch (InterruptedException e) {
				throw new AssertionError(e);
			}
		}
	}

	/** Ends this core and puts the stand-in back. */
	@Override
	public void close() {
		System.setProperty(CoreProgram.COMMAND, "/nothing/yet");
		CoreEnd.end(PROGRAM, data);
		GameCore.start(context, "default", "");
	}
}
