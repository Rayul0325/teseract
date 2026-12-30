package teseract.test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Looks at the desktop from outside while a program runs: whether it ever has a window that can be seen, or is the front
 * program. Writes one line for every quarter of a second.
 */
final class Desktop implements AutoCloseable {
	private static final String MAC = """
			ObjC.import('CoreGraphics'); ObjC.import('AppKit');
			function run(argv) {
			  const pid = Number(argv[0]), out = $.NSFileHandle.fileHandleWithStandardOutput;
			  const count = kind => ObjC.deepUnwrap(ObjC.castRefToObject($.CGWindowListCopyWindowInfo(kind, 0))).filter(w => w.kCGWindowOwnerPID === pid).length;
			  while (true) {
			    const front = Number($.NSWorkspace.sharedWorkspace.frontmostApplication.processIdentifier) === pid;
			    out.writeData($(`seen=${count(1)} hidden=${count(0)} front=${front}\\n`).dataUsingEncoding(4));
			    $.NSRunLoop.currentRunLoop.runUntilDate($.NSDate.dateWithTimeIntervalSinceNow(0.25));
			  }
			}
			""";
	private static final String WINDOWS = """
			import ctypes, sys, time
			from ctypes import wintypes as w
			u = ctypes.WinDLL("user32")
			u.GetForegroundWindow.restype = w.HWND
			u.GetWindowThreadProcessId.argtypes = [w.HWND, ctypes.POINTER(w.DWORD)]
			u.IsWindowVisible.argtypes = [w.HWND]
			me = int(sys.argv[1])
			def owner(h):
			    p = w.DWORD()
			    u.GetWindowThreadProcessId(h, ctypes.byref(p))
			    return p.value
			while True:
			    found = []
			    @ctypes.WINFUNCTYPE(w.BOOL, w.HWND, w.LPARAM)
			    def each(h, _):
			        if owner(h) == me: found.append(bool(u.IsWindowVisible(h)))
			        return True
			    u.EnumWindows(each, 0)
			    print("seen=%d hidden=%d front=%s" % (sum(found), len(found), "true" if owner(u.GetForegroundWindow()) == me else "false"), flush=True)
			    time.sleep(0.25)
			""";

	private final Process process;
	private final Path output;

	Desktop(long pid, Path folder) throws IOException {
		boolean mac = System.getProperty("os.name").toLowerCase(Locale.ROOT).startsWith("mac");
		Path script = folder.resolve(mac ? "desktop.js" : "desktop.py");
		Files.writeString(script, mac ? MAC : WINDOWS);
		output = folder.resolve("desktop.txt");
		List<String> command = mac ? List.of("/usr/bin/osascript", "-l", "JavaScript", script.toString(), Long.toString(pid))
				: List.of("python", "-I", script.toString(), Long.toString(pid));
		process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output.toFile()).start();
	}

	List<String> lines() {
		try {
			return Files.readString(output, StandardCharsets.UTF_8).lines().filter(line -> !line.isBlank()).toList();
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	/** Whether this program keeps the speakers of a Mac open. Empty on other systems. */
	static java.util.Optional<Boolean> usesSpeakers(long pid) {
		if (!System.getProperty("os.name").startsWith("Mac")) return java.util.Optional.empty();
		try {
			Process look = new ProcessBuilder("/usr/bin/pmset", "-g", "assertions").redirectErrorStream(true).start();
			String all = new String(look.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
			return java.util.Optional.of(all.lines().anyMatch(line -> line.contains("coreaudiod") || line.contains("Created for PID") ? line.contains("PID: " + pid + ".") : false));
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	@Override
	public void close() {
		process.destroy();
		try {
			process.waitFor(5, TimeUnit.SECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}
}
