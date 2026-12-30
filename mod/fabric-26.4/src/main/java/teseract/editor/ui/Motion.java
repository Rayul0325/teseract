package teseract.editor.ui;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import org.slf4j.LoggerFactory;

/** Whether things may move on this computer. Whoever has asked the system for less movement gets none. */
final class Motion {
	private Motion() {}

	private static volatile boolean still = Boolean.getBoolean("teseract.editor.still");
	private static boolean asked;

	static boolean isStill() {
		return still;
	}

	/** Asks the system, once and on another thread. Until it has answered, and wherever it cannot be asked, things move. */
	static synchronized void ask() {
		if (asked || still) return;
		asked = true;
		String system = System.getProperty("os.name").toLowerCase(Locale.ROOT);
		Thread.ofPlatform().daemon().name("teseract-motion").start(() -> {
			try {
				still = system.contains("mac") ? "1".equals(said("/usr/bin/defaults", "read", "com.apple.universalaccess", "reduceMotion"))
						// "Animation effects" of Windows is one bit of a row of them: the second one of the fifth byte.
						: system.contains("win") ? lessOnWindows(said("reg", "query", "HKCU\\Control Panel\\Desktop", "/v", "UserPreferencesMask"))
						: "false".equals(said("gsettings", "get", "org.gnome.desktop.interface", "enable-animations"));
			} catch (IOException | InterruptedException | RuntimeException e) {
				LoggerFactory.getLogger("teseract").debug("Whether this system wants less movement is not known: {}", e.toString());
			}
		});
	}

	static boolean lessOnWindows(String said) {
		String[] words = said.strip().split("\\s+");
		String mask = words[words.length - 1];
		return mask.matches("[0-9A-Fa-f]{10,}") && (Integer.parseInt(mask.substring(8, 10), 16) & 2) == 0;
	}

	private static String said(String... command) throws IOException, InterruptedException {
		Process process = new ProcessBuilder(List.of(command)).redirectError(ProcessBuilder.Redirect.DISCARD).start();
		process.getOutputStream().close();
		if (!process.waitFor(5, TimeUnit.SECONDS)) {
			process.destroyForcibly();
			return "";
		}
		return new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
	}
}
