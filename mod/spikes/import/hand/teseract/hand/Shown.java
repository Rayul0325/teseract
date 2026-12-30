package teseract.hand;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.util.function.Consumer;
import net.minecraft.client.Screenshot;

/** The next picture on its way to the screen, for whoever asks. */
public final class Shown extends RenderTarget {
	private static Consumer<NativeImage> wanted;

	private Shown(GpuTextureView picture) {
		super("shown", picture.texture().getFormat(), null);
		width = picture.getWidth(0);
		height = picture.getHeight(0);
		colorTexture = picture.texture();
	}

	static void ask(Consumer<NativeImage> then) {
		wanted = then;
	}

	/** For every picture. */
	public static void passes(GpuTextureView picture) {
		if (wanted == null) return;
		Consumer<NativeImage> then = wanted;
		wanted = null;
		Screenshot.takeScreenshot(new Shown(picture), then);
	}
}
