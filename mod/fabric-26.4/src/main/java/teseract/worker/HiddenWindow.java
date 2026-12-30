package teseract.worker;

import com.mojang.renderpearl.api.device.BackendCreationException;
import com.mojang.renderpearl.api.device.GpuBackend;
import com.mojang.renderpearl.api.device.GpuDebugOptions;
import com.mojang.renderpearl.api.device.GpuDevice;
import java.util.function.Supplier;
import net.minecraft.client.PreferredGraphicsApi;
import org.jspecify.annotations.Nullable;
import org.lwjgl.sdl.SDLError;
import org.lwjgl.sdl.SDLHints;
import org.lwjgl.sdl.SDLInit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * How a hidden game draws without anybody seeing it. Vulkan needs no window at all: SDL's {@code offscreen} driver makes
 * one that exists only in name. OpenGL needs a real window, which is made hidden and never shown. If that is not possible,
 * for example on a computer nobody is signed in to, the game draws with Vulkan and without a window.
 */
public final class HiddenWindow {
	private HiddenWindow() {}

	private static final Logger LOG = LoggerFactory.getLogger("teseract");
	private static final int VIDEO = SDLInit.SDL_INIT_VIDEO;
	/** The picture of a hidden game at rest. Small, because nobody looks at it. */
	private static int width = 640, height = 360;
	private static boolean windowless;

	/** Whether there is no window at all, not even a hidden one. */
	public static boolean isWindowless() {
		return windowless;
	}

	public static int width() {
		return width;
	}

	public static int height() {
		return height;
	}

	/** Sets the size of every picture from the next frame on, whatever the size of the window. Only in a hidden game, on the game's thread. */
	public static void resize(int width, int height) {
		if (!Worker.isActive()) throw new IllegalStateException("only a hidden game has no real window");
		HiddenWindow.width = width;
		HiddenWindow.height = height;
		((Resizable) (Object) net.minecraft.client.Minecraft.getInstance().getWindow()).teseract$resize();
	}

	/** Added to the game's window. */
	public interface Resizable {
		void teseract$resize();
	}

	/** Around the start of the window library, once it is known how the game wants to draw. */
	public static <T> T start(PreferredGraphicsApi graphics, Supplier<T> library) {
		// On a Mac: no icon in the Dock, and never the front program.
		SDLHints.SDL_SetHintWithPriority("SDL_MAC_BACKGROUND_APP", "1", SDLHints.SDL_HINT_OVERRIDE);
		if (graphics != PreferredGraphicsApi.OPENGL) {
			windowless(true);
			return library.get();
		}
		try {
			return library.get();
		} catch (IllegalStateException noScreen) {
			LOG.warn("OpenGL needs a screen, and there is none ({}). Drawing with Vulkan and without a window.", noScreen.getMessage());
			windowless(true);
			return library.get();
		}
	}

	private static void windowless(boolean on) {
		windowless = on;
		SDLHints.SDL_SetHintWithPriority("SDL_VIDEO_DRIVER", on ? "offscreen" : null, SDLHints.SDL_HINT_OVERRIDE);
	}

	/** Which ways of drawing to try. Without a window only Vulkan works. After OpenGL failed, the window goes too. */
	public static GpuBackend[] backends(GpuBackend[] wanted) {
		GpuBackend vulkan = null, opengl = null;
		for (GpuBackend one : wanted) {
			if (one instanceof com.mojang.renderpearl.backend.vulkan.VulkanBackend) vulkan = one;
			else opengl = one;
		}
		if (vulkan == null || opengl == null) return wanted;
		return windowless ? new GpuBackend[] {vulkan} : new GpuBackend[] {opengl, new WithoutWindow(vulkan)};
	}

	private record WithoutWindow(GpuBackend vulkan) implements GpuBackend {
		@Override
		public String getName() {
			return vulkan.getName();
		}

		@Override
		public void loadLibrary() throws BackendCreationException {
			if (!windowless) {
				LOG.warn("OpenGL does not work in a hidden window here. Drawing with Vulkan and without a window.");
				SDLInit.SDL_QuitSubSystem(VIDEO);
				windowless(true);
				if (!SDLInit.SDL_InitSubSystem(VIDEO)) LOG.error("The window library did not start again: {}", SDLError.SDL_GetError());
			}
			vulkan.loadLibrary();
		}

		@Override
		public void unloadLibrary() {
			vulkan.unloadLibrary();
		}

		@Override
		public long createWindow(@Nullable String title, int width, int height, long flags) {
			return vulkan.createWindow(title, width, height, flags);
		}

		@Override
		public GpuDevice createDevice(String name, int version, GpuDebugOptions options) throws BackendCreationException {
			return vulkan.createDevice(name, version, options);
		}
	}
}
