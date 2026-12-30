package teseract.test;

import com.google.gson.JsonObject;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Starts a game beside nothing else, lets it record in real time, and lets it play and compare its own recording. It needs no screen with Vulkan:
 * {@code gradlew runRecordCheck -Pgraphics=vulkan -Pwindowless}.
 */
final class RecordCheck {
	private RecordCheck() {}

	/** {@code <launch.cfg of Loom> <folder> <vulkan|opengl> [<the real core>]}, from Gradle. With the real core the game opens its recording as a user does. */
	public static void main(String[] args) throws Exception {
		Map<String, String> development = new LinkedHashMap<>();
		JsonObject profile = WorkerCheck.profile(Path.of(args[0]), args[2], development);
		Path folder = Path.of(args[1]).toAbsolutePath();
		if (args.length > 3) {
			System.setProperty("teseract.core.command", args[3]);
			try (WorkerProcess game = WorkerProcess.ofUser(profile, development, folder.resolve("teseract"), folder.resolve("game"), args.length > 4 ? "hour" + args[4] : "replay")) {
				if (!game.process.waitFor(args.length > 4 ? 100 : 8, TimeUnit.MINUTES)) throw new AssertionError("it takes too long\n" + game.end());
				show(game, "replay done");
				if (game.process.exitValue() != 0) throw new AssertionError("it ended with " + game.process.exitValue() + "\n" + game.end());
			}
			return;
		}
		try (StandInCore core = new StandInCore(folder.resolve("teseract"), "check", "").start()) {
			core.await("its start", heard -> heard.what().equals("started"));
			System.setProperty("teseract.test.out", core.out.toString());
			try (WorkerProcess game = WorkerProcess.ofUser(profile, development, core.data, folder.resolve("game"), "check")) {
				if (!game.process.waitFor(5, TimeUnit.MINUTES)) throw new AssertionError("it takes too long\n" + game.end());
				show(game, " 0 ticks of the replay and 0 of the summary differ");
			}
		}
	}

	private static void show(WorkerProcess game, String good) {
		List<String> results = game.log().lines().filter(line -> line.contains("RESULT") || line.contains("Using graphics backend")).toList();
		results.forEach(line -> System.out.println(line.replaceFirst("^.*\\((teseract-test|Minecraft)\\) ", "")));
		if (results.stream().noneMatch(line -> line.contains(good))) throw new AssertionError("it ended with " + game.process.exitValue() + "\n" + game.end());
	}
}
