package teseract.clock;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Measures what Teseract adds to the start of the game: with and without it, in turns, so that other work on the computer
 * hits both alike. {@code <launch.cfg of Loom> <folder> <rounds> <class path without Teseract> <what Teseract adds to it> <core command>}
 */
final class StartBench {
	private static final Pattern RESULT = Pattern.compile("START window (\\d+) menu (\\d+) cpu (\\d+)");

	private StartBench() {}

	public static void main(String[] args) throws Exception {
		Path folder = Path.of(args[1]);
		int rounds = Integer.parseInt(args[2]);
		Map<String, List<long[]>> all = new TreeMap<>();
		// The first round only fills caches.
		for (int round = 0; round <= rounds; round++) {
			List<String> kinds = new ArrayList<>(List.of("without", "with"));
			if (round % 2 == 1) kinds = kinds.reversed();
			for (String kind : kinds) {
				boolean with = kind.equals("with");
				long[] took = run(args[0], folder.resolve(kind), with ? args[4] + File.pathSeparator + args[3] : args[3], with ? args[5] : null);
				if (round > 0) all.computeIfAbsent(kind, _ -> new ArrayList<>()).add(took);
			}
		}
		// The stand-in core does not end by itself.
		Files.writeString(Path.of(args[5].split("\\|")[2]).resolve("control.jsonl"), "\"stop\"\n");
		String[] names = {"window", "menu", "cpu"};
		for (int i = 0; i < names.length; i++) {
			int part = i;
			double without = middle(all.get("without").stream().mapToDouble(took -> took[part]).toArray()), with = middle(all.get("with").stream().mapToDouble(took -> took[part]).toArray());
			double[] pairs = new double[rounds];
			for (int round = 0; round < rounds; round++) pairs[round] = all.get("with").get(round)[part] - all.get("without").get(round)[part];
			java.util.Arrays.sort(pairs);
			System.out.printf(Locale.ROOT, "RESULT %s: without %.0f ms, with %.0f ms; difference in each round: middle %+.0f, quarter to quarter %+.0f to %+.0f (%d rounds)%n", names[i], without, with, middle(pairs),
					pairs[rounds / 4], pairs[rounds - 1 - rounds / 4], rounds);
		}
	}

	private static double middle(double[] all) {
		double[] sorted = all.clone();
		java.util.Arrays.sort(sorted);
		return (sorted[(sorted.length - 1) / 2] + sorted[sorted.length / 2]) / 2;
	}

	private static long[] run(String config, Path folder, String classPath, String core) throws IOException, InterruptedException {
		Files.createDirectories(folder);
		Files.writeString(folder.resolve("options.txt"), "soundCategory_master:0.0\nonboardAccessibility:false\npauseOnLostFocus:false\n");
		List<String> command = new ArrayList<>(List.of(ProcessHandle.current().info().command().orElseThrow()));
		if (System.getProperty("os.name").startsWith("Mac")) command.add("-XstartOnFirstThread");
		List<String> game = new ArrayList<>();
		String section = "";
		for (String line : Files.readAllLines(Path.of(config))) {
			if (line.isBlank()) continue;
			if (!Character.isWhitespace(line.charAt(0))) section = line.strip();
			else if (section.endsWith("Args")) game.add(line.strip());
			else if (section.endsWith("Properties")) command.add("-D" + line.strip());
		}
		command.addAll(List.of("-Xmx2G", "--enable-native-access=ALL-UNNAMED"));
		if (core != null) command.addAll(List.of("-Dteseract.data=" + folder.resolve("teseract"), "-Dteseract.core.command=" + core));
		command.addAll(List.of("-cp", classPath, "net.fabricmc.loader.impl.launch.knot.KnotClient"));
		command.addAll(game);
		command.addAll(List.of("--version", "26.4.1", "--gameDir", folder.toString(), "--accessToken", "none", "--offlineDeveloperMode"));
		Path output = folder.resolve("output.txt");
		Process process = new ProcessBuilder(command).directory(folder.toFile()).redirectErrorStream(true).redirectOutput(output.toFile()).start();
		if (!process.waitFor(120, TimeUnit.SECONDS)) process.destroyForcibly();
		Matcher found = RESULT.matcher(Files.readString(output));
		if (!found.find()) throw new IllegalStateException("no result, see " + output);
		Matcher own = Pattern.compile("Teseract is set up after (\\d+) ms").matcher(Files.readString(output));
		if (own.find()) System.out.println("RESULT on the game's thread while it starts: " + own.group(1) + " ms");
		return new long[] {Long.parseLong(found.group(1)), Long.parseLong(found.group(2)), Long.parseLong(found.group(3))};
	}
}
