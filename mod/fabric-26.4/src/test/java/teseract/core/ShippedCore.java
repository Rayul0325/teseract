package teseract.core;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import teseract.link.CoreClient;

/**
 * Tries the core inside a finished mod file, which has to be on the class path: takes it out and starts it with the code
 * that the game uses, asks it something as a person and as an AI program, and ends it. {@code gradlew runShippedCore}
 * does this. Without Gradle: {@code java -cp <mod file>:<test classes>:<slf4j-api and gson> teseract.core.ShippedCore <folder>}
 */
public final class ShippedCore {
	private ShippedCore() {}

	@SuppressWarnings("SystemOut")
	public static void main(String[] args) throws Exception {
		Path place = Files.createDirectories(Path.of(args[0]).toAbsolutePath());
		// A name like the ones that users have.
		Path data = Files.createTempDirectory(place, "테서렉트 folder ");
		ClassLoader loader = ShippedCore.class.getClassLoader();
		String version = find("\"teseract:core_version\":\\s*\"([^\"]+)\"", new String(read(loader.getResource("fabric.mod.json")), StandardCharsets.UTF_8));
		CoreProgram core = new CoreProgram(data, version, loader::getResource);

		long began = System.nanoTime();
		Path program = core.install();
		long taken = System.nanoTime();
		CoreClient.Started started = core.start();
		OptionalInt code = started.exitCode();
		while (code.isEmpty()) {
			if (System.nanoTime() - taken > TimeUnit.SECONDS.toNanos(30)) throw new IllegalStateException("the core does not answer");
			Thread.sleep(10);
			code = started.exitCode();
		}
		long answered = System.nanoTime();
		if (code.getAsInt() != 0) throw new IllegalStateException("the core ended with " + code.getAsInt());
		long pid = Long.parseLong(find("\"pid\":\\s*(\\d+)", Files.readString(data.resolve("endpoint.json"))));
		try {
			System.out.printf("%s %s, taken out in %d ms, answered after %d ms (half a second of it is waiting on purpose)%n",
					System.getProperty("os.name"), System.getProperty("os.arch"), (taken - began) / 1_000_000, (answered - taken) / 1_000_000);
			String status = run(program, data, "", "status", "--json");
			if (!version.equals(find("\"[a-z_]*version\":\\s*\"([^\"]+)\"", status))) throw new IllegalStateException("another version: " + status);
			run(program, data, "", "settings_get", "--json");
			String hello = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-11-25\",\"capabilities\":{},\"clientInfo\":{\"name\":\"shipped-core\",\"version\":\"1\"}}}\n";
			System.out.println("mcp: " + find("(\"serverInfo\":\\s*\\{[^}]*\\})", run(program, data, hello, "mcp")));
		} finally {
			ProcessHandle.of(pid).ifPresent(process -> {
				process.destroy();
				process.onExit().orTimeout(20, TimeUnit.SECONDS).join();
			});
		}
		System.out.println("The core of the finished mod file works here.");
	}

	private static String run(Path program, Path data, String input, String... words) throws IOException, InterruptedException {
		List<String> command = new ArrayList<>(List.of(program.toString(), "--data", data.toString()));
		command.addAll(List.of(words));
		Process process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT).start();
		try (var to = process.getOutputStream()) {
			to.write(input.getBytes(StandardCharsets.UTF_8));
		}
		String said = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
		if (process.waitFor() != 0) throw new IllegalStateException(String.join(" ", words) + " ended with " + process.exitValue() + ": " + said);
		return said;
	}

	private static byte[] read(URL from) throws IOException {
		try (InputStream in = from.openStream()) {
			return in.readAllBytes();
		}
	}

	private static String find(String pattern, String text) {
		Matcher matcher = Pattern.compile(pattern).matcher(text);
		if (!matcher.find()) throw new IllegalStateException("no " + pattern + " in " + text);
		return matcher.group(1);
	}
}
