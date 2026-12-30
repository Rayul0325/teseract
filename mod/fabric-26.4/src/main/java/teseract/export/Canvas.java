package teseract.export;

import com.mojang.blaze3d.pipeline.MainTarget;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.Window;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.Minecraft;
import org.jspecify.annotations.Nullable;
import teseract.export.mixin.RendererAccess;

/**
 * What the game draws on while a video is made. The pictures have the size of the video, whatever the size of the window, and never get to the screen. In the user's game a menu is drawn in between, on
 * a canvas of its own in the size of the window. The window itself is never touched, so there is nothing to put back.
 */
public final class Canvas {
	private Canvas() {}

	/** The game begins at this size, and a menu that is smaller cannot be used. */
	private static final int LEAST_WIDTH = 320, LEAST_HEIGHT = 240;
	private static final double USUAL_WIDTH = 1920, USUAL_HEIGHT = 1080;

	private static int width, height, scale;
	/** A picture of the video is being drawn. */
	private static boolean on;
	/** Tests look at the menu. */
	static @Nullable RenderTarget menu;
	private static @Nullable RenderTarget video;

	/** From now on, {@link #draw} makes pictures of this size. */
	static void begin(Minecraft game, int width, int height) {
		Canvas.width = width;
		Canvas.height = height;
		scale = scale(width, height, game.options.guiScale().get(), game.isEnforceUnicode());
	}

	/** What the recorded player had on the screen is as large on the picture as in a window of 1920 x 1080 with the same setting. */
	static int scale(int width, int height, int wanted, boolean even) {
		int most = Math.max(1, Math.min(width / LEAST_WIDTH, height / LEAST_HEIGHT));
		int scale = wanted <= 0 ? most : Math.clamp(Math.round(wanted * Math.min(width / USUAL_WIDTH, height / USUAL_HEIGHT)), 1, most);
		return even && scale % 2 != 0 ? scale + 1 : scale;
	}

	/** Runs {@code picture}, which draws one frame of the game, with the size of the video. */
	static void draw(Runnable picture) {
		on = true;
		try {
			picture.run();
		} finally {
			on = false;
		}
	}

	/** Draws the open menu on the window. The picture of the video stays where it is meanwhile. */
	static void drawMenu(Minecraft game) {
		Window window = game.getWindow();
		int width = window.getWidth(), height = window.getHeight();
		if (window.isIconified() || width < 1 || height < 1) return;
		if (menu == null) menu = new MainTarget(width, height);
		else if (menu.width != width || menu.height != height) menu.resize(width, height);
		RendererAccess renderer = (RendererAccess) game.gameRenderer;
		RenderTarget own = game.gameRenderer.mainRenderTarget();
		video = own;
		renderer.teseract$target(menu);
		try {
			game.renderFrame(false);
		} finally {
			renderer.teseract$target(own);
			video = null;
		}
	}

	/** The last picture of the video, for the menu while it is drawn. */
	static @Nullable GpuTextureView picture() {
		return video == null || video.width != width || video.height != height ? null : video.getColorTextureView();
	}

	static void end() {
		if (menu != null) menu.destroyBuffers();
		menu = null;
	}

	// ---- for the mixins

	public static boolean isOn() {
		return on;
	}

	public static int width() {
		return width;
	}

	public static int height() {
		return height;
	}

	public static int scale() {
		return scale;
	}
}
