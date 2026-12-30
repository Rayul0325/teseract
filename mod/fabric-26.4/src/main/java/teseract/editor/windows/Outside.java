package teseract.editor.windows;

import com.mojang.blaze3d.Blaze3D;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import org.jspecify.annotations.Nullable;
import org.lwjgl.PointerBuffer;
import org.lwjgl.sdl.SDLDialog;
import org.lwjgl.sdl.SDL_DialogFileCallback;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.LoggerFactory;

/** What the system does for us: windows for picking a file, the file manager, the browser. Only on the game's thread. */
public final class Outside {
	private Outside() {}

	/** Tests put their own things here, because nobody can click in a window of the system. */
	interface Hands {
		void open(Path folder);

		void open(URI page);

		/** {@code then} hears the path, or null if the user gave up. */
		void pick(boolean folder, @Nullable String start, Consumer<@Nullable String> then);
	}

	static Hands hands = new Hands() {
		@Override
		public void open(Path folder) {
			Blaze3D.openPath(folder);
		}

		@Override
		public void open(URI page) {
			ConfirmLinkScreen.confirmLinkNow(Minecraft.getInstance().gui.screen(), page, true);
		}

		@Override
		public void pick(boolean folder, @Nullable String start, Consumer<@Nullable String> then) {
			choose(folder, start, then);
		}
	};

	/** The answer can come on any thread and long after this, so the callback lives until then. */
	private static @Nullable SDL_DialogFileCallback waits;

	private static void choose(boolean folder, @Nullable String start, Consumer<@Nullable String> then) {
		if (waits != null) return;
		SDL_DialogFileCallback callback = SDL_DialogFileCallback.create((_, files, _) -> {
			// A list of texts that ends with null. No list at all is an error.
			String first = null;
			if (files != MemoryUtil.NULL) {
				PointerBuffer all = MemoryUtil.memPointerBuffer(files, 1);
				if (all.get(0) != MemoryUtil.NULL) first = MemoryUtil.memUTF8(all.get(0));
			} else {
				LoggerFactory.getLogger("teseract").warn("The system has no window for picking files: {}", org.lwjgl.sdl.SDLError.SDL_GetError());
			}
			String picked = first;
			Minecraft.getInstance().schedule(() -> {
				SDL_DialogFileCallback done = waits;
				waits = null;
				if (done != null) done.free();
				then.accept(picked);
			});
		});
		waits = callback;
		long window = Minecraft.getInstance().getWindow().handle();
		if (folder) SDLDialog.SDL_ShowOpenFolderDialog(callback, MemoryUtil.NULL, window, start, false);
		else SDLDialog.SDL_ShowOpenFileDialog(callback, MemoryUtil.NULL, window, null, start, false);
	}

	/** Opens a video with whatever the system has for it. What is a folder of pictures is shown there instead. */
	static void watch(Path file) {
		if (Files.isRegularFile(file)) hands.open(file);
		else show(file);
	}

	/** Lets the user pick a file. {@code then} hears the path, or null if the user gave up. */
	public static void pickFile(@Nullable Path start, Consumer<@Nullable String> then) {
		hands.pick(false, start == null ? null : start + java.io.File.separator, then);
	}

	/** Shows where a file is. */
	static void show(Path file) {
		Path folder = Files.isDirectory(file) ? file : file.getParent();
		if (folder != null) hands.open(folder);
	}
}
