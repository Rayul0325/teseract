package teseract.core;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.OptionalInt;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import teseract.link.CoreClient;

/**
 * The core as a program: the one inside the mod file, its copy in the data folder, and starting it.
 *
 * <p>In the mod file it is {@code teseract-core/<target>/teseract}, with {@code .exe} on Windows. The targets are
 * {@code macos-arm64}, {@code macos-x86_64}, {@code windows-x86_64} and {@code linux-x86_64}. All have the version that
 * {@code fabric.mod.json} names as {@code teseract:core_version}. The copy is {@code bin/teseract}, and
 * {@code bin/teseract.version} beside it holds its version.
 *
 * <p>Whether it still runs is asked, never told: Java tells the end of a program ({@code Process.onExit}) on a thread of its own with 128 KB of stack. That
 * was too little in games on Windows now and then, and then whoever waits is never told. Only an option on the command line gives that thread more, and
 * players cannot be asked for one. {@code CoreProgramTest} sees to it that nothing in the mod uses it.
 *
 * <p>{@code -Dteseract.core.command} replaces it: the program and its first options, with {@code |} between them. Nothing
 * is copied then. Tests start the stand-in core this way, and may change the setting while the game runs.
 */
public final class CoreProgram implements CoreClient.Starter {
	private static final Logger LOG = LoggerFactory.getLogger("teseract");
	public static final String COMMAND = "teseract.core.command";
	/** Reasons for {@link CoreTexts}. */
	static final String NO_PROGRAM = "no_program", CANNOT_WRITE = "cannot_write", CANNOT_RUN = "cannot_run";

	private final Path data;
	private final String version;
	private final Function<String, @Nullable URL> modFile;
	private volatile @Nullable Process last;

	/** {@code version} is that of the program in the mod file, which {@code modFile} finds by its path. */
	CoreProgram(Path data, String version, Function<String, @Nullable URL> modFile) {
		this.data = data;
		this.version = version;
		this.modFile = modFile;
	}

	/** The core this game started last, if any. For tests: they kill it. */
	public @Nullable ProcessHandle last() {
		Process process = last;
		return process == null ? null : process.toHandle();
	}

	@Override
	public CoreClient.Started start() throws CoreClient.CannotStart {
		List<String> command = new ArrayList<>();
		String set = System.getProperty(COMMAND);
		if (set != null) command.addAll(List.of(set.split("\\|")));
		else command.add(install().toString());
		command.addAll(List.of("core", "--data", data.toString()));
		try {
			DataFolder.make(data);
		} catch (IOException e) {
			throw new CoreClient.CannotStart(CANNOT_WRITE, "cannot make " + data, e);
		}
		ProcessBuilder builder = new ProcessBuilder(command).directory(data.toFile());
		builder.redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD);
		// Some launchers hand over secrets this way. The core has no use for them.
		builder.environment().keySet().removeIf(CoreProgram::isSecret);
		try {
			Process process = builder.start();
			process.getOutputStream().close();
			last = process;
			LOG.info("Started the core, process {}", process.pid());
			return () -> process.isAlive() ? OptionalInt.empty() : OptionalInt.of(process.exitValue());
		} catch (IOException e) {
			throw new CoreClient.CannotStart(CANNOT_RUN, "cannot start " + command.getFirst(), e);
		}
	}

	static boolean isSecret(String name) {
		String lower = name.toLowerCase(Locale.ROOT);
		return lower.contains("token") || lower.contains("password") || lower.contains("secret") || lower.contains("credential");
	}

	/** The part of the path in the mod file that names this computer's kind, or null if there is no core for it. */
	static @Nullable String target(String system, String processor) {
		String os = system.toLowerCase(Locale.ROOT);
		boolean arm = processor.equals("aarch64") || processor.equals("arm64");
		boolean intel = processor.equals("amd64") || processor.equals("x86_64");
		if (os.startsWith("mac")) return arm ? "macos-arm64" : intel ? "macos-x86_64" : null;
		// Windows on ARM runs programs for x86-64 too.
		if (os.startsWith("windows")) return intel || arm ? "windows-x86_64" : null;
		return os.startsWith("linux") && intel ? "linux-x86_64" : null;
	}

	/** Makes sure that the copy in the data folder is at least as new as the one in the mod file, and returns it. */
	Path install() throws CoreClient.CannotStart {
		return install(target(System.getProperty("os.name"), System.getProperty("os.arch")));
	}

	Path install(@Nullable String target) throws CoreClient.CannotStart {
		String name = target != null && target.startsWith("windows") ? "teseract.exe" : "teseract";
		Path bin = data.resolve("bin"), program = bin.resolve(name), note = bin.resolve("teseract.version");
		URL inside = target == null ? null : modFile.apply("teseract-core/" + target + "/" + name);
		if (inside == null) {
			// Someone may have put the core there by hand.
			if (Files.isRegularFile(program)) return program;
			throw new CoreClient.CannotStart(NO_PROGRAM, "this mod file has no core for " + System.getProperty("os.name") + " " + System.getProperty("os.arch"), null);
		}
		try {
			DataFolder.make(bin);
			try (FileChannel channel = FileChannel.open(bin.resolve("teseract.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
					FileLock _ = lock(channel)) {
				if (isGood(program, note, inside)) return program;
				byte[] bytes;
				try (InputStream in = inside.openStream()) {
					bytes = in.readAllBytes();
				}
				replace(bin, program, note, bytes);
				LOG.info("Put the core {} into {}", version, bin);
			}
			return program;
		} catch (IOException e) {
			throw new CoreClient.CannotStart(CANNOT_WRITE, "cannot put the core into " + bin, e);
		}
	}

	/** Two games may start at the same moment. */
	private static FileLock lock(FileChannel channel) throws IOException {
		for (int tries = 0; tries < 200; tries++) {
			try {
				FileLock lock = channel.tryLock();
				if (lock != null) return lock;
			} catch (OverlappingFileLockException e) {
				// Another thread of this game.
			}
			try {
				Thread.sleep(50);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				break;
			}
		}
		throw new IOException("another game holds the folder");
	}

	private boolean isGood(Path program, Path note, URL inside) throws IOException {
		if (!Files.isRegularFile(program) || !Files.isRegularFile(note)) return false;
		String installed = Files.readString(note).strip();
		if (Versions.isOlder(version, installed)) return true;
		if (Versions.isOlder(installed, version) || !installed.equals(version)) return false;
		// The same version: only a file that was damaged or half written differs.
		try (InputStream there = Files.newInputStream(program); InputStream here = inside.openStream()) {
			byte[] a = new byte[1 << 16], b = new byte[1 << 16];
			while (true) {
				int n = there.readNBytes(a, 0, a.length), m = here.readNBytes(b, 0, b.length);
				if (n != m || !java.util.Arrays.equals(a, 0, n, b, 0, m)) return false;
				if (n == 0) return true;
			}
		}
	}

	private void replace(Path bin, Path program, Path note, byte[] bytes) throws IOException {
		Path fresh = Files.createTempFile(bin, "teseract-", ".new");
		try {
			Files.write(fresh, bytes);
			if (Files.getFileStore(fresh).supportsFileAttributeView("posix")) Files.setPosixFilePermissions(fresh, PosixFilePermissions.fromString("rwx------"));
			// Without its note, a program counts as old. So a break at any point here only means that this is done again.
			Files.deleteIfExists(note);
			try {
				move(fresh, program);
			} catch (IOException inUse) {
				// Windows does not let go of a program that runs, but it may be renamed. The running one is not disturbed.
				move(program, bin.resolve("teseract-" + System.nanoTime() + ".old"));
				move(fresh, program);
			}
			Files.write(note, (version + "\n").getBytes(StandardCharsets.UTF_8));
		} finally {
			Files.deleteIfExists(fresh);
		}
		try (DirectoryStream<Path> leftovers = Files.newDirectoryStream(bin, "teseract-*.{old,new}")) {
			for (Path one : leftovers) {
				try {
					Files.delete(one);
				} catch (IOException stillRunning) {
					// Next time.
				}
			}
		}
	}

	private static void move(Path from, Path to) throws IOException {
		try {
			Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
		} catch (AtomicMoveNotSupportedException e) {
			Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
		}
	}
}
