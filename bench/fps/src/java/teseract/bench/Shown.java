package teseract.bench;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.client.Screenshot;

/** The next picture on its way to the screen, for whoever asks, or many of them as a film. */
public final class Shown extends RenderTarget {
	/** So many pictures of a film may wait to be written. Each takes some megabytes. */
	private static final int WAITING = 24;

	private static final String[] POINTER = {
		"#", "##", "#.#", "#..#", "#...#", "#....#", "#.....#", "#......#", "#.......#", "#........#", "#.........#", "#......#####", "#...#..#", "#..##..#", "#.#  #..#", "##   #..#", "#     #..#", "      #..#", "       ##"
	};

	private static Consumer<NativeImage> wanted;
	private static Path folder;
	private static int fps;
	private static long began, last;
	private static Supplier<String> mouse;
	private static List<String> places = new ArrayList<>();
	private static ExecutorService writers;
	private static final AtomicInteger waiting = new AtomicInteger();
	private static volatile String wrong;

	private Shown(GpuTextureView picture) {
		super("shown", picture.texture().getFormat(), null);
		width = picture.getWidth(0);
		height = picture.getHeight(0);
		colorTexture = picture.texture();
	}

	static void ask(Consumer<NativeImage> then) {
		wanted = then;
	}

	/** From now on so many pictures in a second go into this folder, each named after its place in the film. {@code mouse}: where it is and which button is down, for {@code mouse.txt}. */
	static void film(Path to, int each, Supplier<String> mouse) throws IOException {
		if (folder != null) throw new IllegalStateException("there is a film already");
		Files.createDirectories(to);
		Shown.mouse = mouse;
		places = new ArrayList<>();
		writers = Executors.newFixedThreadPool(3);
		wrong = null;
		fps = each;
		began = System.nanoTime();
		last = -1;
		folder = to;
	}

	/** Ends the film. Null as long as pictures are still being written; ask again. */
	static String film() throws IOException {
		if (writers == null) return "no film";
		fps = 0;
		if (waiting.get() > 0) return null;
		writers.shutdown();
		writers = null;
		Files.write(folder.resolve("mouse.txt"), places);
		folder = null;
		if (wrong != null) throw new IOException(wrong);
		return places.size() + " pictures of " + (last + 1);
	}

	/** The pointer belongs to the system and is on no picture of the game. This one is drawn where the hand has the mouse; in the game itself, without a screen, there is none. */
	private static void point(NativeImage image, String[] at) {
		float x = Float.parseFloat(at[0]), y = Float.parseFloat(at[1]), size = image.getWidth() / 1280F;
		if (x <= 0 && y <= 0) return;
		for (int row = 0; row < POINTER.length * size; row++) {
			String line = POINTER[(int) (row / size)];
			for (int column = 0; column < line.length() * size; column++) {
				char what = line.charAt((int) (column / size));
				int px = (int) x + column, py = (int) y + row;
				if (what != ' ' && px < image.getWidth() && py < image.getHeight()) image.setPixelABGR(px, py, what == '#' ? 0xFF000000 : 0xFFFFFFFF);
			}
		}
	}

	/** For every picture. */
	public static void passes(GpuTextureView picture) {
		if (wanted != null) {
			Consumer<NativeImage> then = wanted;
			wanted = null;
			Screenshot.takeScreenshot(new Shown(picture), then);
		} else if (fps > 0) {
			long now = (System.nanoTime() - began) * fps / 1_000_000_000L;
			if (now == last || waiting.get() >= WAITING) return;
			last = now;
			String at = mouse.get();
			places.add(now + " " + at);
			waiting.incrementAndGet();
			Path file = folder.resolve(String.format(java.util.Locale.ROOT, "%05d.png", now));
			Screenshot.takeScreenshot(new Shown(picture), image -> writers.execute(() -> {
				try (image) {
					point(image, at.split(" "));
					image.writeToFile(file);
				} catch (IOException | RuntimeException e) {
					wrong = e.toString();
				} finally {
					waiting.decrementAndGet();
				}
			}));
		}
	}
}
