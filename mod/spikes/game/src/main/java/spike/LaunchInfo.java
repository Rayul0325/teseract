package spike;

import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.loader.api.FabricLoader;

/** Question 4: writes how this game was started, without the login arguments. One argument per line. */
final class LaunchInfo {
	private LaunchInfo() {}

	static void write() {
		if (!Boolean.getBoolean("spike.launchinfo")) return;
		try {
			List<String> lines = new ArrayList<>();
			lines.add(ProcessHandle.current().info().command().orElse(System.getProperty("java.home") + "/bin/java"));
			// Java does not report this one on a Mac, and without it the window library cannot start.
			List<String> seen = ProcessHandle.current().info().arguments().map(List::of).orElse(List.of());
			if (seen.contains("-XstartOnFirstThread")) lines.add("-XstartOnFirstThread");
			lines.addAll(ManagementFactory.getRuntimeMXBean().getInputArguments());
			lines.add("-cp");
			lines.add(System.getProperty("java.class.path"));
			lines.add("net.fabricmc.loader.impl.launch.knot.KnotClient");
			String[] sanitized = FabricLoader.getInstance().getLaunchArguments(true);
			lines.addAll(List.of(sanitized));
			Files.write(Spike.OUT.resolve("launch.txt"), lines);
			String[] full = FabricLoader.getInstance().getLaunchArguments(false);
			List<String> removed = new ArrayList<>();
			for (String a : full) if (a.startsWith("--") && !List.of(sanitized).contains(a)) removed.add(a);
			Spike.LOG.info("SPIKE launch info written; names removed by getLaunchArguments(true): {}", removed);
			Spike.LOG.info("SPIKE process info: arguments visible={} commandLine visible={}",
					ProcessHandle.current().info().arguments().isPresent(), ProcessHandle.current().info().commandLine().isPresent());
		} catch (Exception e) {
			Spike.LOG.error("SPIKE launch info failed", e);
		}
	}
}
