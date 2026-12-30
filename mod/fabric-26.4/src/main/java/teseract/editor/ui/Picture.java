package teseract.editor.ui;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import net.minecraft.util.Util;
import org.jspecify.annotations.Nullable;
import org.slf4j.LoggerFactory;
import teseract.core.DataFolder;

/** A picture on the graphics card that the editor shows: the game's own, or a small one of a scene. Close it when nobody shows it any more. */
public final class Picture implements AutoCloseable {
	private static final int USAGE = GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_COPY_SRC | GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_RENDER_ATTACHMENT;

	private @Nullable GpuTexture texture;
	private @Nullable GpuTextureView view;
	private int width, height;

	@Nullable GpuTextureView view() {
		return view;
	}

	/** Its width divided by its height. */
	float shape() {
		return height == 0 ? 16 / 9F : (float) width / height;
	}

	public boolean isThere() {
		return view != null;
	}

	/** An empty one of this size. */
	private GpuTextureView size(int width, int height) {
		if (view != null && this.width == width && this.height == height) return view;
		close();
		this.width = width;
		this.height = height;
		texture = RenderSystem.getDevice().createTexture("Teseract picture", USAGE, GpuFormat.RGBA8_UNORM, width, height, 1, 1);
		return view = RenderSystem.getDevice().createTextureView(texture);
	}

	/**
	 * Takes over what the game has drawn. It is drawn rather than copied: the game leaves holes in the alpha channel, for stars for example, that would show through.
	 */
	public void take(RenderTarget game) {
		GpuTextureView from = game.getColorTextureView();
		if (from != null) Paint.copy(from, size(game.width, game.height), game.width, game.height, false);
	}

	/** A small one of this picture, at least so wide. Null if there is nothing to see yet. */
	public @Nullable Picture small(int least) {
		return small(least, false);
	}

	/** It gets there in halves, so that nothing flickers. */
	private @Nullable Picture small(int least, boolean turned) {
		return view == null ? null : small(view, width, height, least, turned);
	}

	private static @Nullable Picture small(GpuTextureView from, int w, int h, int least, boolean turned) {
		Picture last = null;
		do {
			if (w / 2 >= least) {
				w /= 2;
				h = Math.max(1, h / 2);
			}
			Picture next = new Picture();
			GpuTextureView to = next.size(w, h);
			Paint.copy(from, to, w, h, turned && last == null);
			if (last != null) last.close();
			last = next;
			from = to;
		} while (w / 2 >= least);
		return last;
	}

	/** A small one of a PNG. Files begin with the upper row, pictures of the game with the lower one. */
	public static @Nullable Picture read(byte[] png, int least) throws IOException {
		try (NativeImage image = NativeImage.read(png); Picture whole = new Picture()) {
			whole.size(image.getWidth(), image.getHeight());
			if (whole.texture != null) image.writeToGpuTexture(RenderSystem.getDevice().createCommandEncoder(), whole.texture);
			return whole.small(least, true);
		}
	}

	/** The same for a file. Reads it on another thread; {@code then} gets the picture a moment later, or null if there is none. */
	public static void read(Path file, int least, java.util.function.Consumer<@Nullable Picture> then) {
		Util.ioPool().execute(() -> {
			NativeImage image = null;
			try {
				if (Files.isRegularFile(file)) image = NativeImage.read(Files.readAllBytes(file));
			} catch (IOException e) {
				LoggerFactory.getLogger("teseract").warn("The picture {} cannot be read", file, e);
			}
			NativeImage found = image;
			net.minecraft.client.Minecraft.getInstance().execute(() -> {
				Picture made = null;
				if (found != null) {
					try (found; Picture whole = new Picture()) {
						whole.size(found.getWidth(), found.getHeight());
						if (whole.texture != null) found.writeToGpuTexture(RenderSystem.getDevice().createCommandEncoder(), whole.texture);
						made = whole.small(least, true);
					}
				}
				then.accept(made);
			});
		});
	}

	/** A small one of what the game has just drawn, at least so wide. */
	public static @Nullable Picture small(RenderTarget game, int least) {
		GpuTextureView from = game.getColorTextureView();
		return from == null ? null : small(from, game.width, game.height, least, false);
	}

	/** How much there is to see on a picture, from 0 on. {@link #PLAIN} or less is one color, or as good as that: the sky, or the inside of a block. */
	public static final double PLAIN = 0.5;

	/** Counts colors that can be told apart, and how far they are from each other. Looks only at some hundred points. */
	static double richness(int width, int height, java.util.function.IntBinaryOperator color) {
		int across = 48, down = 27, count = across * down;
		java.util.Set<Integer> colors = new java.util.HashSet<>();
		double sum = 0, squares = 0;
		for (int i = 0; i < count; i++) {
			int one = color.applyAsInt((i % across * 2 + 1) * width / (2 * across), (i / across * 2 + 1) * height / (2 * down));
			int a = one & 0xFF, b = one >> 8 & 0xFF, c = one >> 16 & 0xFF;
			colors.add(a >> 3 << 10 | b >> 3 << 5 | c >> 3);
			double light = (a + b + c) / 3.0;
			sum += light;
			squares += light * light;
		}
		double spread = Math.sqrt(Math.max(0, squares / count - sum / count * (sum / count)));
		return Math.min(colors.size() / 24.0, spread / 4) * (1 + spread / 64);
	}

	/** How long the slowest copy to the memory took since somebody set this to 0, for tests. */
	public static long slowest;

	/** What came of {@link #save}. After {@code FAILED} it makes no sense to try again. */
	public enum Saved { KEPT, NOT_WANTED, FAILED }

	/** Whether this file is a picture that can be shown. Reads all of it. */
	public static boolean isWhole(Path file) {
		if (!Files.isRegularFile(file)) return false;
		try (NativeImage image = NativeImage.read(Files.readAllBytes(file))) {
			return image.getWidth() > 0;
		} catch (IOException e) {
			return false;
		}
	}

	/**
	 * Writes it into a PNG file, a moment later and on another thread. {@code wanted} gets its {@link #richness} there and says whether it is worth keeping, {@code then} hears afterwards what
	 * came of it. Whatever goes wrong is only told to the log: these pictures are nice to have.
	 */
	public void save(Path file, java.util.function.DoublePredicate wanted, java.util.function.Consumer<Saved> then) {
		GpuTexture from = texture;
		if (from == null) return;
		int w = width, h = height, each = GpuFormat.RGBA8_UNORM.blockSize();
		GpuBuffer buffer = RenderSystem.getDevice().createBuffer(() -> "Teseract small picture", GpuBuffer.USAGE_COPY_DST | GpuBuffer.USAGE_MAP_READ, (long) w * h * each);
		RenderSystem.getDevice().createCommandEncoder().copyTextureToBuffer(from, buffer, 0, 0);
		RenderSystem.queueFencedTask(() -> {
			// The game waits for the copy of the bytes and for nothing else.
			long before = System.nanoTime();
			java.nio.ByteBuffer copy = org.lwjgl.system.MemoryUtil.memAlloc(w * h * each);
			try (buffer; var read = buffer.map(true, false)) {
				org.lwjgl.system.MemoryUtil.memCopy(org.lwjgl.system.MemoryUtil.memAddress(read.data()), org.lwjgl.system.MemoryUtil.memAddress(copy), copy.remaining());
			}
			slowest = Math.max(slowest, System.nanoTime() - before);
			Util.ioPool().execute(() -> {
				Saved came = Saved.NOT_WANTED;
				try (NativeImage image = new NativeImage(w, h, false)) {
					for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) image.setPixelABGR(x, h - y - 1, copy.getInt((x + y * w) * each) | 0xFF000000);
					if (wanted.test(richness(w, h, image::getPixel))) {
						teseract.core.DataFolder.make(file.getParent());
						// Never half a picture under the real name, and never that of another game.
						Path fresh = file.resolveSibling(file.getFileName() + "." + ProcessHandle.current().pid() + ".new");
						image.writeToFile(fresh);
						Files.move(fresh, file, StandardCopyOption.REPLACE_EXISTING);
						came = Saved.KEPT;
					}
				} catch (IOException e) {
					came = Saved.FAILED;
					LoggerFactory.getLogger("teseract").warn("A small picture cannot be written", e);
				} finally {
					org.lwjgl.system.MemoryUtil.memFree(copy);
				}
				then.accept(came);
			});
		});
	}

	@Override
	public void close() {
		if (view != null) view.close();
		if (texture != null) texture.close();
		view = null;
		texture = null;
	}
}
