package teseract.worker;

import com.mojang.renderpearl.api.device.GpuSurface;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.api.CommandEncoderBackend;
import com.mojang.renderpearl.backend.api.GpuSurfaceBackend;
import java.util.Collection;
import java.util.EnumSet;

/** A screen that is not there. The game draws into its own picture as always, and showing it does nothing. */
public final class NoSurface implements GpuSurfaceBackend {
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
