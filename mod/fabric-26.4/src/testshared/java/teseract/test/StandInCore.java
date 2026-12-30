package teseract.test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/**
 * The pretend core of {@code core/crates/teseract-link/stand-in}, for unit tests and game tests. Its README says what a script can
 * do and what {@code received.jsonl} holds. Every one has a results folder of its own, which it keeps when it is started again.
 *
 * <p>Either start it here ({@link #start}), or give {@link #command} to the mod and let the mod start it.
 */
public final class StandInCore implements AutoCloseable {
	/** One line of {@code received.jsonl}. {@code head} is empty where there was none. */
	public record Heard(String what, @Nullable String clientId, @Nullable String role, JsonObject head, int bodyBytes, @Nullable String body) {
		public String type() {
			return head.has("type") ? head.get("type").getAsString() : "";
		}

		public boolean is(String type) {
			return what.equals("message") && type().equals(type);
		}
	}

	private static final java.util.regex.Pattern START = java.util.regex.Pattern.compile("\\{\"at\":\"[^\"]*\",\"body\":");

	public final Path data;
	public final Path out;
	private final List<Process> running = new ArrayList<>();
	private boolean closed;

	/** {@code script} is JSON, or empty for a core that just takes everything. */
	public StandInCore(Path data, String name, String script) {
		this.data = data;
		out = folder().resolve(name);
		try {
			delete(out);
			Files.createDirectories(out);
			Files.writeString(out.resolve("script.json"), script.isBlank() ? "{}" : script);
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	/** Where all of them write. */
	public static Path folder() {
		return Path.of(System.getProperty("teseract.test.dir"));
	}

	private static String program() {
		String program = System.getProperty("teseract.test.stand-in");
		if (!Files.isRegularFile(Path.of(program)))
			throw new AssertionError(program + " is missing. In core/: cargo build -p teseract-link --bin teseract-stand-in-core");
		return program;
	}

	/** The program and its options, without the data folder. */
	public List<String> command() {
		return List.of(program(), "--out", out.toString(), "--script", out.resolve("script.json").toString());
	}

	/** Starts it from here. It may take a moment until it answers. */
	public synchronized StandInCore start() {
		if (closed) return this;
		List<String> command = new ArrayList<>(command());
		command.addAll(List.of("--data", data.toString()));
		try {
			running.add(new ProcessBuilder(command).redirectErrorStream(true)
					.redirectOutput(ProcessBuilder.Redirect.appendTo(out.resolve("output.txt").toFile())).start());
		} catch (IOException e) {
			throw new AssertionError(e);
		}
		return this;
	}

	/** Ends it as hard as the system can. */
	public synchronized void kill() {
		for (Process one : running) one.destroyForcibly();
		for (Process one : running) while (one.isAlive()) sleep(20);
		running.clear();
	}

	/** Makes it act now, for all games: one action as in a script, such as {@code "cut"} or {@code {"send": {"head": {…}}}}. */
	public void act(String action) {
		try {
			Files.writeString(out.resolve("control.jsonl"), action.replace("\n", " ") + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	/** Sends a message to all games. */
	public void send(String head) {
		act("{\"send\": {\"head\": " + head + "}}");
	}

	/** Asks all games something, without the {@code id}, and waits for the answer: {@code result} or {@code error}. The same warning as for {@link #await}. */
	public JsonObject ask(String head) {
		long before = count(one -> one.what.equals("answer"));
		act("{\"ask\": {\"head\": " + head + "}}");
		await("an answer", _ -> count(one -> one.what.equals("answer")) > before);
		return heard().stream().filter(one -> one.what.equals("answer")).toList().getLast().head;
	}

	/** Everything it has heard up to now. */
	public List<Heard> heard() {
		Path file = out.resolve("received.jsonl");
		List<Heard> all = new ArrayList<>();
		if (!Files.exists(file)) return all;
		String text;
		try {
			text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
		} catch (IOException e) {
			throw new AssertionError(e);
		}
		// The last line may still be growing.
		for (String line : text.substring(0, text.lastIndexOf('\n') + 1).split("\n")) {
			if (line.isBlank()) continue;
			// A killed core may have left half a line, and the next one wrote its first line behind it.
			JsonObject json = JsonParser.parseString(line.substring(START.matcher(line).results().mapToInt(java.util.regex.MatchResult::start).max().orElse(0))).getAsJsonObject();
			all.add(new Heard(json.get("what").getAsString(), text(json, "client_id"), text(json, "role"),
					json.get("head") instanceof JsonObject head ? head : new JsonObject(), json.get("body_bytes").getAsInt(), text(json, "body")));
		}
		return all;
	}

	private static @Nullable String text(JsonObject json, String name) {
		return json.get(name).isJsonNull() ? null : json.get(name).getAsString();
	}

	/** All messages of one kind. */
	public List<Heard> heard(String type) {
		return heard().stream().filter(one -> one.is(type)).toList();
	}

	public long count(Predicate<Heard> which) {
		return heard().stream().filter(which).count();
	}

	/** Waits until it has heard something like this, and returns the first one. Not in a game test, where the game must go on: see {@code GameCore}. */
	public Heard await(String what, Predicate<Heard> which) {
		long until = System.nanoTime() + Duration.ofSeconds(20).toNanos();
		while (System.nanoTime() < until) {
			for (Heard one : heard()) if (which.test(one)) return one;
			sleep(10);
		}
		throw new AssertionError("the core did not hear " + what + ". It heard:\n" + summary());
	}

	/** For messages of failed tests. */
	public String summary() {
		StringBuilder all = new StringBuilder();
		List<Heard> heard = heard();
		for (Heard one : heard.subList(Math.max(0, heard.size() - 40), heard.size())) {
			String head = one.head.toString();
			all.append(one.what).append(' ').append(head, 0, Math.min(300, head.length())).append('\n');
		}
		return all.toString();
	}

	public static void sleep(long millis) {
		try {
			Thread.sleep(millis);
		} catch (InterruptedException e) {
			throw new AssertionError(e);
		}
	}

	/** With everything in it. */
	public static void delete(Path folder) throws IOException {
		if (!Files.exists(folder)) return;
		try (var all = Files.walk(folder)) {
			for (Path one : all.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(one);
		}
	}

	@Override
	public synchronized void close() {
		closed = true;
		kill();
	}
}
