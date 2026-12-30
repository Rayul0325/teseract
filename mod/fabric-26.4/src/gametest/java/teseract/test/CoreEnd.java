package teseract.test;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Ends a real core without taking its hidden games along by force. On Windows a program that is ended takes everything in its job with it at once, and there a computer
 * crashed right after a game was ended while the graphics card drew for it. So first the hidden games close as they do when nobody needs them, and then the core
 * goes, which draws nothing itself.
 */
final class CoreEnd {
	private CoreEnd() {}

	private static final Logger LOG = LoggerFactory.getLogger("teseract-test");
	private static final Set<String> OVER = Set.of("done", "failed", "cancelled");

	/** The core of this folder, or null if none runs. */
	static @Nullable ProcessHandle core(Path data) {
		try {
			return ProcessHandle.of(JsonParser.parseString(Files.readString(data.resolve("endpoint.json"))).getAsJsonObject().get("pid").getAsLong()).filter(ProcessHandle::isAlive).orElse(null);
		} catch (IOException | RuntimeException none) {
			return null;
		}
	}

	/** Ends the core of this folder, whatever it still does. */
	static void end(Path program, Path data) {
		ProcessHandle core = core(data);
		if (core == null) return;
		if (!letGamesGo(program, data, true)) LOG.warn("RESULT the hidden games of a core did not close when asked, and are ended with it by force: {}", data);
		core.destroyForcibly();
		RealCore.awaitEnd(core);
	}

	/** Waits until the core has no hidden game any more. {@code videos}: also those that draw a video, which is called off. False if one is still there after a minute, or if the core does not answer. */
	static boolean letGamesGo(Path program, Path data, boolean videos) {
		if (core(data) == null) return true;
		JsonObject status = tool(program, data, "status");
		if (status == null) return false;
		if (games(status) == 0) return true;
		try {
			// No tool changes how long an idle game stays. But the core reads the whole file again when any setting is set.
			Path file = data.resolve("settings.toml");
			Files.writeString(file, idleSoon(Files.exists(file) ? Files.readString(file) : ""));
		} catch (IOException e) {
			throw new AssertionError(e);
		}
		tool(program, data, "settings_set", "--key", "worker_max", "--value", status.getAsJsonObject("background_games").get("most").getAsString());
		long end = System.nanoTime() + 60_000_000_000L;
		while (System.nanoTime() < end) {
			if (videos && tool(program, data, "export_status") instanceof JsonObject all && all.has("items")) {
				for (JsonElement one : all.getAsJsonArray("items")) {
					JsonObject job = one.getAsJsonObject();
					if (!OVER.contains(job.get("state").getAsString())) tool(program, data, "export_cancel", "--job_id", job.get("job_id").getAsString());
				}
			}
			status = tool(program, data, "status");
			if (status == null) return core(data) == null;
			if (games(status) == 0) return true;
			try {
				Thread.sleep(200);
			} catch (InterruptedException e) {
				throw new AssertionError(e);
			}
		}
		return false;
	}

	private static int games(JsonObject status) {
		return status.getAsJsonObject("background_games").getAsJsonArray("games").size();
	}

	static String idleSoon(String settings) {
		String idle = "worker_idle_seconds = 3", line = "(?m)^\\s*worker_idle_seconds\\s*=.*$", part = "(?m)^\\s*\\[advanced\\]\\s*$";
		if (settings.lines().anyMatch(one -> one.strip().startsWith("worker_idle_seconds"))) return settings.replaceFirst(line, idle);
		if (settings.lines().anyMatch(one -> one.strip().equals("[advanced]"))) return settings.replaceFirst(part, "[advanced]\n" + idle);
		return settings + "\n[advanced]\n" + idle + "\n";
	}

	/** The answer, or null if there is none that makes sense within half a minute. */
	private static @Nullable JsonObject tool(Path program, Path data, String name, String... args) {
		try {
			List<String> command = new ArrayList<>(List.of(program.toString(), name));
			command.addAll(List.of(args));
			command.addAll(List.of("--data", data.toString(), "--as", "claude-code", "--json"));
			Path out = Files.createTempFile("teseract-end", ".json");
			try {
				Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(out.toFile()).start();
				if (!process.waitFor(30, TimeUnit.SECONDS)) {
					process.destroyForcibly();
					return null;
				}
				JsonObject answer = JsonParser.parseString(Files.readString(out)).getAsJsonObject();
				return answer.has("error") && !answer.has("state") ? null : answer;
			} finally {
				Files.deleteIfExists(out);
			}
		} catch (IOException | RuntimeException e) {
			LOG.warn("the core gave no answer to {}: {}", name, e.toString());
			return null;
		} catch (InterruptedException e) {
			throw new AssertionError(e);
		}
	}
}
