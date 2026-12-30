package teseract.bench;

import com.mojang.renderpearl.api.device.GpuSurface;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.api.CommandEncoderBackend;
import com.mojang.renderpearl.backend.api.GpuSurfaceBackend;
import java.util.Collection;
import java.util.EnumSet;

/** In the place of a screen, on a computer nobody is signed in to. The game draws into its own picture as always. */
public final class NoScreen implements GpuSurfaceBackend {
	/** The same word as for the tests of the mod. The environment needs SDL_VIDEO_DRIVER=offscreen as well. Only with Vulkan. */
	public static final boolean WANTED = System.getProperty("teseract.test.windowless") != null;

	@Override
	public boolean isDXGI() {
		return false;
	}

	@Override
	public void configure(GpuSurface.Configuration config) {}

	@Override
	public boolean isSuboptimal() {
		return false;
	}

	@Override
	public void acquireNextTexture() {}

	@Override
	public void blitFromTexture(CommandEncoderBackend encoder, GpuTextureView picture) {}

	@Override
	public void present() {}

	@Override
	public Collection<GpuSurface.PresentMode> supportedPresentModes() {
		return EnumSet.of(GpuSurface.PresentMode.IMMEDIATE, GpuSurface.PresentMode.FIFO);
	}

	@Override
	public void close() {}
}
