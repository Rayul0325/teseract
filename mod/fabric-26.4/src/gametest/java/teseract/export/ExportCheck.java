package teseract.export;

import com.mojang.blaze3d.pipeline.RenderTarget;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import org.jspecify.annotations.Nullable;
import teseract.replay.ReplayCheck.Picture;

/** Looks into a video that is being made. Lives here to reach it. Only on the game's thread. */
public final class ExportCheck {
	private ExportCheck() {}

	/** What is still there of a video that should be over. */
	public static java.util.List<String> left() {
		java.util.List<String> all = new java.util.ArrayList<>();
		if (Exports.drawing() != null) all.add("a drawing");
		if (Hearing.isOn()) all.add("ears");
		if (Canvas.menu != null || Canvas.isOn()) all.add("a canvas");
		for (Thread one : Thread.getAllStackTraces().keySet()) if (one.getName().equals("teseract-video")) all.add("a writer");
		return all;
	}

	/** Draws as between videos that follow each other: some pictures in the size of a video, and then only two in the size of the window. */
	public static void sizes(Minecraft game, int times) {
		Canvas.begin(game, 960, 540);
		for (int i = 0; i < times; i++) {
			for (int picture = 0; picture < 4; picture++) Canvas.draw(() -> game.renderFrame(true));
			for (int picture = 0; picture < 2; picture++) game.renderFrame(true);
		}
	}

	/**
	 * Gives the card much to do that is quickly said, and asks all the time whether it is done, as a video does for its pictures. The next work follows at once: what the last questions have left behind meets the
	 * first ones about it. In a video that happens once in many thousand pictures, when the computer is busy.
	 */
	public static void asks(int times) {
		var device = com.mojang.blaze3d.systems.RenderSystem.getDevice();
		int usage = com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_COPY_SRC | com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_COPY_DST;
		try (var from = device.createBuffer(() -> "Teseract test", usage, 128 << 20); var to = device.createBuffer(() -> "Teseract test", usage, 128 << 20)) {
			for (int i = 0; i < times; i++) {
				var encoder = device.createCommandEncoder();
				for (int copy = 0; copy < 3; copy++) encoder.copyToBuffer(from.slice(), to.slice());
				var fence = encoder.createFence();
				encoder.submit();
				for (long end = System.nanoTime() + 1_000_000_000; !fence.awaitCompletion(0) && System.nanoTime() < end; ) Thread.onSpinWait();
				fence.close();
			}
		}
	}

	/** Every picture of the videos in this game, before the core has it: red, green, blue and one more, the lowest row first. On the thread that takes it there. Null for no more. */
	public static void watch(java.util.function.@Nullable BiConsumer<Integer, java.nio.ByteBuffer> watch) {
		Pictures.watch = watch == null ? null : watch::accept;
	}

	/** What sounds in the video now, with its volume. */
	public static java.util.Map<String, Float> sounding() {
		return Hearing.sounding();
	}

	/** What the user sees in the window while a video is drawn. Null if it is not drawn now. */
	public static @Nullable CompletableFuture<Picture> menu() {
		RenderTarget menu = Canvas.menu;
		if (menu == null) return null;
		CompletableFuture<Picture> done = new CompletableFuture<>();
		Screenshot.takeScreenshot(menu, image -> {
			try (image) {
				done.complete(new Picture(image.getWidth(), image.getHeight(), image.getPixels()));
			}
		});
		return done;
	}
}
