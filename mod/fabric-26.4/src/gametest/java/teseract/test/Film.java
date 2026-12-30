package teseract.test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntBinaryOperator;
import java.util.stream.Stream;

/** Looks into a finished video with ffmpeg, as any player does. */
final class Film {
	private static final int RATE = 48_000;
	private static Path ffmpeg;

	/** Where one was put by an earlier run, so that not every run has to fetch it. {@code -PffmpegPath=<file>} names another one. */
	private static final Path KEPT = Path.of(System.getProperty("teseract.test.dir", ".")).toAbsolutePath().getParent().resolveSibling("ffmpeg-for-tests");

	interface Look {
		/** {@code pixels} gives the color at a column and a row from the top. */
		void at(int frame, IntBinaryOperator pixels);
	}

	private final Path file;
	final int width, height;

	Film(Path file, int width, int height) {
		this.file = file;
		this.width = width;
		this.height = height;
	}

	private static String name() {
		return System.getProperty("os.name").startsWith("Windows") ? "ffmpeg.exe" : "ffmpeg";
	}

	/** The line for the settings of a core that spares it the download. */
	static String setting() {
		String named = System.getProperty("teseract.test.ffmpeg", "");
		Path one = named.isEmpty() ? KEPT.resolve(name()) : Path.of(named);
		if (!Files.isRegularFile(one)) return "";
		ffmpeg = one;
		return "ffmpeg_path = '" + one + "'\n";
	}

	/** The program itself, for a test that puts something before it. */
	static Path program() {
		check();
		return java.util.Objects.requireNonNull(ffmpeg);
	}

	private static void check() {
		if (setting().isEmpty()) throw new AssertionError("there is no ffmpeg for the tests at " + KEPT);
	}

	/** After the first video, the core has one. */
	static void find(Path data) {
		if (ffmpeg != null) return;
		try (Stream<Path> all = Files.walk(data.resolve("bin"))) {
			Path one = all.filter(file -> file.getFileName().toString().startsWith("ffmpeg") && Files.isRegularFile(file) && Files.isExecutable(file)).findFirst().orElseThrow();
			Files.createDirectories(KEPT);
			ffmpeg = Files.copy(one, KEPT.resolve(name()), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	private Process run(String... args) throws IOException {
		List<String> command = new ArrayList<>(List.of(ffmpeg.toString(), "-v", "error", "-i", file.toString()));
		command.addAll(List.of(args));
		command.add("-");
		return new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT).start();
	}

	/** Gives every picture in its order. The result is how many there are. */
	int frames(Look look) {
		try {
			Process process = run("-an", "-f", "rawvideo", "-pix_fmt", "rgb24", "-fps_mode", "passthrough");
			int count = 0;
			try (InputStream in = process.getInputStream()) {
				byte[] picture = new byte[width * height * 3];
				while (true) {
					int size = in.readNBytes(picture, 0, picture.length);
					if (size == 0) break;
					if (size < picture.length) throw new AssertionError("a part of a picture: another size?");
					look.at(count++, (x, y) -> {
						int at = (y * width + x) * 3;
						return (picture[at] & 255) << 16 | (picture[at + 1] & 255) << 8 | picture[at + 2] & 255;
					});
				}
			}
			return count;
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	/** Left and right in turn, 48000 of each for a second. */
	float[] sound() {
		try {
			Process process = run("-vn", "-f", "f32le", "-ac", "2", "-ar", Integer.toString(RATE));
			byte[] all;
			try (InputStream in = process.getInputStream()) {
				all = in.readAllBytes();
			}
			float[] sound = new float[all.length / 4];
			ByteBuffer.wrap(all).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(sound);
			return sound;
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	/** What ffmpeg says about the file. */
	String about() {
		try {
			Process process = new ProcessBuilder(ffmpeg.toString(), "-hide_banner", "-i", file.toString()).redirectErrorStream(true).start();
			return new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).lines().filter(line -> line.contains("Stream #") || line.contains("Duration")).map(String::strip).reduce("", (a, b) -> a + " | " + b);
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	/** The sample of each sound that begins after at least a twentieth of a second of silence. */
	static List<Integer> begins(float[] sound, double loud) {
		List<Integer> all = new ArrayList<>();
		int quiet = RATE;
		for (int i = 0; i < sound.length / 2; i++) {
			boolean heard = Math.abs(sound[2 * i]) > loud || Math.abs(sound[2 * i + 1]) > loud;
			if (heard && quiet > RATE / 20) all.add(i);
			quiet = heard ? 0 : quiet + 1;
		}
		return all;
	}
}
