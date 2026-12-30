package teseract.test;

import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.RenderSystem;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import org.lwjgl.openal.ALC10;
import org.lwjgl.openal.SOFTLoopback;
import org.lwjgl.sdl.SDLKeyboard;
import org.lwjgl.sdl.SDLMouse;
import org.lwjgl.sdl.SDLVideo;
import teseract.core.Core;
import teseract.worker.HiddenWindow;
import teseract.worker.SilentSound;
import teseract.worker.Worker;

/** Inside a hidden game: writes down every second what it looks like from there, and draws two pictures of different sizes. */
public final class WorkerProbe implements ClientModInitializer {
	private int ticks, frames;
	private Worker.Work work;
	private SkinProbe skins;

	/** If this file is beside the probe, the hidden game loads its resources anew in the moment in which it ends. */
	static final String RELOAD = "reload.txt";

	@Override
	public void onInitializeClient() {
		String file = System.getProperty("teseract.test.probe");
		String quit = System.getProperty("teseract.test.quit");
		if (quit != null) ClientTickEvents.END_CLIENT_TICK.register(game -> {
			if (Files.exists(Path.of(quit))) game.stop();
		});
		// As when the world of a recording with resource packs of a server closes: the game begins to load, and closes the graphics device right after.
		if (file != null) ClientLifecycleEvents.CLIENT_STOPPING.register(game -> {
			if (Files.exists(Path.of(file).resolveSibling(RELOAD))) game.reloadResourcePacks();
		});
		if (file != null) ClientTickEvents.END_CLIENT_TICK.register(game -> tick(game, Path.of(file)));
		// The real core ends by itself when nobody needs it. The stand-in does not, so a test game takes it along.
		if (!Worker.isActive() && !Core.isOff()) Runtime.getRuntime().addShutdownHook(new Thread(() -> {
			// After a crash the link still lives and would start the next one.
			Core.client().close();
			ProcessHandle core = Core.program().last();
			if (core != null) core.destroyForcibly();
		}));
	}

	private void tick(Minecraft game, Path file) {
		if (!game.isGameLoadFinished() || game.gui.overlay() != null) return;
		ticks++;
		// As a part of the mod would do it: hold the work, choose a size, draw, let go.
		if (ticks == 40) {
			work = Worker.work();
			HiddenWindow.resize(1280, 720);
			skins = new SkinProbe();
			SkinProbe.skin(skins.recorded);
			SkinProbe.skin(skins.foreign);
		}
		if (ticks == 64) skins.show(game);
		if (ticks == 72) shot(game, file.resolveSibling("picture-skin.png"));
		if (ticks == 76) game.gui.setScreen(new net.minecraft.client.gui.screens.TitleScreen());
		if (ticks == 60) shot(game, file.resolveSibling("picture-large.png"));
		if (ticks == 80) {
			HiddenWindow.resize(640, 360);
			work.close();
		}
		if (ticks == 100) shot(game, file.resolveSibling("picture-small.png"));
		if (ticks % 20 == 0) write(game, file, skins);
	}

	private static void write(Minecraft game, Path file, SkinProbe skins) {
		Window window = game.getWindow();
		JsonObject now = new JsonObject();
		now.addProperty("graphics", RenderSystem.getDevice().getDeviceInfo().backendName());
		now.addProperty("video_driver", SDLVideo.SDL_GetCurrentVideoDriver());
		now.addProperty("windowless", HiddenWindow.isWindowless());
		now.addProperty("hidden", (SDLVideo.SDL_GetWindowFlags(window.handle()) & SDLVideo.SDL_WINDOW_HIDDEN) != 0);
		now.addProperty("keyboard", SDLKeyboard.SDL_GetKeyboardFocus() != 0);
		now.addProperty("mouse", SDLMouse.SDL_GetMouseFocus() != 0);
		now.addProperty("mouse_grabbed", game.mouseHandler.isMouseGrabbed());
		long sound = SilentSound.device();
		now.addProperty("loopback", sound != 0 && SOFTLoopback.alcIsRenderFormatSupportedSOFT(sound, SilentSound.RATE, SOFTLoopback.ALC_STEREO_SOFT, SOFTLoopback.ALC_FLOAT_SOFT));
		now.addProperty("sound_running", sound != 0 && ALC10.alcGetCurrentContext() != 0 && ALC10.alcGetContextsDevice(ALC10.alcGetCurrentContext()) == sound);
		now.addProperty("fps", game.getFps());
		now.addProperty("paused", game.isPaused());
		if (skins != null) {
			now.addProperty("skin", SkinProbe.skin(skins.recorded));
			now.addProperty("skin_unsigned", SkinProbe.skin(skins.unsigned));
			now.addProperty("skin_foreign", SkinProbe.skin(skins.foreign));
		}
		try {
			Files.writeString(file, now + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	private static void shot(Minecraft game, Path file) {
		Screenshot.takeScreenshot(game.gameRenderer.mainRenderTarget(), image -> {
			try (NativeImage picture = image) {
				picture.writeToFile(file);
			} catch (IOException e) {
				throw new AssertionError(e);
			}
		});
	}
}
