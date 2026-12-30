import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Writes down what real Java makes of the way a background game is started. */
public final class Pretend {
	public static void main(String[] args) throws Exception {
		List<String> lines = new ArrayList<>();
		int there = 0, missing = 0;
		for (String entry : System.getProperty("java.class.path").split(File.pathSeparator)) {
			if (Files.exists(Path.of(entry))) there++; else missing++;
		}
		lines.add("class path " + there + " missing " + missing);
		lines.add("heap " + Runtime.getRuntime().maxMemory() / (1 << 20));
		lines.add("odd " + System.getProperty("odd"));
		lines.add("data " + Files.isDirectory(Path.of(System.getProperty("teseract.data"))));
		// As the mod checks it.
		Path data = Path.of(System.getProperty("teseract.data")).toAbsolutePath().normalize();
		lines.add("below " + Path.of(args[java.util.Arrays.asList(args).indexOf("--gameDir") + 1]).toAbsolutePath().normalize().startsWith(data.resolve("workers")));
		lines.add("worker " + java.util.UUID.fromString(System.getProperty("teseract.worker")).version());
		lines.add("folder " + Path.of("").toRealPath().equals(Path.of(System.getProperty("teseract.data"), "workers", "1").toRealPath()));
		lines.add("args " + String.join("|", args));
		// Java's own idea of what it was started with is what other mods can see.
		lines.add("input " + java.lang.management.ManagementFactory.getRuntimeMXBean().getInputArguments().size());
		Files.write(Path.of("report.new"), lines);
		System.out.println("한글 출력");
		Files.move(Path.of("report.new"), Path.of("report.txt"));
		Thread.sleep(60_000);
	}
}
