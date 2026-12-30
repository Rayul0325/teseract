package teseract.core;

import java.io.File;
import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import net.fabricmc.loader.api.FabricLoader;
import org.jspecify.annotations.Nullable;
import teseract.link.ToCore;

/** How this game was started, so that the core can start a hidden one like it. Nothing about the account is in it. */
final class LaunchDescription {
	private LaunchDescription() {}

	/** Options that say who is playing, or how to get through a proxy as whom. */
	private static final Set<String> LOGIN = Set.of("username", "uuid", "xuid", "clientid", "usertype", "userproperties", "profileproperties");
	/** Any option with one of these in its name. */
	private static final List<String> SECRET = List.of("token", "password", "secret", "credential", "session", "proxyuser", "proxypass");
	/** Options for this one start: which world or server to open at once, how to draw, how large. A hidden game gets its own. */
	private static final Set<String> ONLY_NOW = Set.of("quickplaypath", "quickplaysingleplayer", "quickplaymultiplayer", "quickplayrealms",
			"server", "port", "graphicsbackend", "fullscreen", "width", "height", "fullscreenwidth", "fullscreenheight");

	/** {@code graphics} is how the game really draws, whatever its settings say. */
	static ToCore.Launch ofThisGame(@Nullable String graphics) {
		FabricLoader loader = FabricLoader.getInstance();
		// The command line of the process is not asked: on a Mac it shows the token, on Windows nothing at all.
		String java = ProcessHandle.current().info().command().orElseGet(() -> Path.of(System.getProperty("java.home"), "bin", "java").toString());
		// The core starts its game in another folder.
		String classPath = Arrays.stream(System.getProperty("java.class.path").split(Pattern.quote(File.pathSeparator)))
				.map(entry -> Path.of(entry).toAbsolutePath().toString()).collect(Collectors.joining(File.pathSeparator));
		return describe(System.getProperty("os.name"), java, ManagementFactory.getRuntimeMXBean().getInputArguments(), classPath,
				List.of(loader.getLaunchArguments(false)), loader.getGameDir().toAbsolutePath().normalize().toString(), graphics,
				ManagementFactory.getRuntimeMXBean().getStartTime());
	}

	static ToCore.Launch describe(String system, String java, List<String> jvmArgs, String classPath, List<String> gameArgs, String gameDir,
			@Nullable String graphics, long startedAt) {
		List<String> secrets = new ArrayList<>();
		List<String> jvm = withoutLogin(jvmArgs, secrets), game = withoutLogin(gameArgs, secrets);
		// A launcher may repeat a secret where nobody expects it.
		jvm = withoutRepeated(jvm, secrets);
		game = withoutRepeated(game, secrets);
		jvm.removeIf(arg -> arg.startsWith("-Dteseract."));
		// Java does not report this one, and on a Mac no window library works without it.
		if (system.startsWith("Mac") && !jvm.contains("-XstartOnFirstThread")) jvm.add("-XstartOnFirstThread");
		game = without(game, ONLY_NOW);
		if (graphics != null) game.addAll(List.of("--graphicsBackend", graphics.toUpperCase(Locale.ROOT)));
		return new ToCore.Launch(java, List.copyOf(jvm), List.of(classPath.split(Pattern.quote(File.pathSeparator))),
				"net.fabricmc.loader.impl.launch.knot.KnotClient", List.copyOf(game), gameDir, startedAt);
	}

	/**
	 * Leaves out {@code --name value}, {@code --name=value} and {@code -Dname=value} for all names above. What was left out goes
	 * into {@code removed}. The core does the same once more when it reads the description.
	 */
	static List<String> withoutLogin(List<String> args, List<String> removed) {
		List<String> kept = new ArrayList<>();
		for (int i = 0; i < args.size(); i++) {
			String arg = args.get(i);
			String name = nameOf(arg);
			boolean login = name.startsWith("--") && LOGIN.contains(name.substring(2)) || name.startsWith("-") && SECRET.stream().anyMatch(name::contains);
			if (!login) {
				kept.add(arg);
				continue;
			}
			int equals = arg.indexOf('=');
			if (equals >= 0) removed.add(arg.substring(equals + 1));
			else if (arg.startsWith("--") && hasValue(args, i)) removed.add(args.get(++i));
		}
		return kept;
	}

	private static List<String> without(List<String> args, Set<String> names) {
		List<String> kept = new ArrayList<>();
		for (int i = 0; i < args.size(); i++) {
			String name = nameOf(args.get(i));
			if (!name.startsWith("--") || !names.contains(name.substring(2))) kept.add(args.get(i));
			else if (args.get(i).indexOf('=') < 0 && hasValue(args, i)) i++;
		}
		return kept;
	}

	private static boolean hasValue(List<String> args, int at) {
		return at + 1 < args.size() && !args.get(at + 1).startsWith("--");
	}

	private static String nameOf(String arg) {
		return arg.split("=", 2)[0].toLowerCase(Locale.ROOT);
	}

	/** Leaves out {@code Steve}, {@code --nick Steve}, {@code --nick=Steve} and {@code -Dnick=Steve} if {@code Steve} was left out before. */
	private static List<String> withoutRepeated(List<String> args, List<String> secrets) {
		List<String> kept = new ArrayList<>();
		for (String arg : args) {
			int equals = arg.startsWith("-") ? arg.indexOf('=') : -1;
			if (!repeats(arg, secrets) && !(equals >= 0 && repeats(arg.substring(equals + 1), secrets))) {
				kept.add(arg);
				continue;
			}
			// Without its value, the option would take the next one for it.
			if (equals < 0 && !kept.isEmpty() && kept.getLast().startsWith("--") && kept.getLast().indexOf('=') < 0) kept.removeLast();
		}
		return kept;
	}

	/** Long ones may hide inside of something. Short ones only count as a whole: a name can also be part of a folder. */
	private static boolean repeats(String text, List<String> secrets) {
		return secrets.stream().anyMatch(secret -> !secret.isEmpty() && (text.equals(secret) || secret.length() >= 12 && text.contains(secret)));
	}
}
