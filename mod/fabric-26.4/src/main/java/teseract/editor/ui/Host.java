package teseract.editor.ui;

import com.mojang.blaze3d.platform.Window;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import imgui.ImFont;
import imgui.ImFontAtlas;
import imgui.ImFontConfig;
import imgui.ImGui;
import imgui.ImGuiIO;
import imgui.assertion.ImAssertCallback;
import imgui.flag.ImGuiBackendFlags;
import imgui.internal.ImGuiContext;
import imgui.type.ImInt;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.lwjgl.sdl.SDLVideo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Dear ImGui in this game: loaded when it is needed for the first time, and then kept. It is set up in real pixels, so that letters are sharp at every size. Only on the game's
 * thread.
 */
public final class Host {
	private static final Logger LOG = LoggerFactory.getLogger("teseract");
	/** The least room in units that the editor is made for. In a smaller window everything gets smaller, down to a limit. */
	private static final float ROOM_X = 1180, ROOM_Y = 660, LEAST = 0.75F;
	/** ImGui counts the whole line of a font, design systems the body of the letters. These are 18, 14 and 12 in Spectrum ({@code font-size-300}, {@code -100} and {@code -75}), and never less. */
	private static final double TITLE = 21.5, LINE = 17, SMALL = 14.6;
	/** {@code workflow-icon-size-100} and {@code -75} */
	static final double SIGN = 20, SMALL_SIGN = 16;

	private static @Nullable Host host;
	private static @Nullable Throwable broken;
	/** What ImGui complained about, for tests. */
	private static int complaints;

	private final Letters letters;
	private final Ui ui;
	private ImGuiContext context;
	private float scale;
	private long last = System.nanoTime();
	private boolean drawn;
	private long fontNanos;

	private static @Nullable CompletableFuture<Void> preparing;

	/** Everything that would make the game stop for a moment, on another thread. When the future ends, {@link #get} can be called; whether it went well says that. */
	public static CompletableFuture<Void> prepare() {
		if (host != null || broken != null) return CompletableFuture.completedFuture(null);
		if (preparing != null) return preparing;
		CompletableFuture<Void> done = new CompletableFuture<>();
		preparing = done;
		Thread.ofPlatform().daemon().name("teseract-imgui").start(() -> {
			try {
				NativeFile.prepare();
			} catch (IOException | RuntimeException | LinkageError e) {
				// It is tried once more on the game's thread, and then the user hears about it.
				LOG.warn("The native file of Dear ImGui cannot be prepared: {}", e.toString());
			} finally {
				done.complete(null);
			}
		});
		return done;
	}

	/** Null if this computer cannot run it. Then {@link #problem} says why, and it is not tried again. */
	public static @Nullable Host get() {
		if (host == null && broken == null) {
			try {
				long before = System.nanoTime();
				NativeFile.prepare();
				NativeFile.load();
				long loaded = System.nanoTime();
				host = new Host();
				LOG.info("Dear ImGui {} is ready after {} ms, {} of them for its native file", ImGui.getVersion(), (System.nanoTime() - before) / 1_000_000, (loaded - before) / 1_000_000);
			} catch (IOException | LinkageError | RuntimeException e) {
				broken = e;
				LOG.error("The editor cannot be drawn on this computer", e);
			}
		}
		return host;
	}

	public static @Nullable Throwable problem() {
		return broken;
	}

	/** Whether it was ever needed. */
	public static boolean isLoaded() {
		return host != null;
	}

	public static int complaints() {
		return complaints;
	}

	private Host() throws IOException {
		Motion.ask();
		letters = new Letters(new String(read("font/letters.txt"), StandardCharsets.UTF_8));
		ui = new Ui(letters);
		// The usual answer to a broken rule is to end the whole program. Nobody's game ends because of a menu.
		ImGui.setAssertCallback(new ImAssertCallback() {
			@Override
			public void imAssert(String rule, int line, String file) {
				if (complaints++ < 20) LOG.error("Dear ImGui: {} ({}:{})", rule, file, line, new Throwable());
			}

			@Override
			public void imAssertCallback(String rule, int line, String file) {}
		});
		context = begin();
	}

	private static ImGuiContext begin() {
		ImGuiContext before = ImGui.getCurrentContext();
		ImGuiContext context = ImGui.createContext();
		ImGui.setCurrentContext(context);
		ImGuiIO io = ImGui.getIO();
		io.setIniFilename(null);
		io.addBackendFlags(ImGuiBackendFlags.RendererHasVtxOffset | ImGuiBackendFlags.HasMouseCursors);
		ImGui.setCurrentContext(before);
		return context;
	}

	static byte[] read(String name) throws IOException {
		try (InputStream in = Host.class.getResourceAsStream("/assets/teseract-editor/" + name)) {
			if (in == null) throw new IOException("this mod file has no " + name);
			return in.readAllBytes();
		}
	}

	public Ui ui() {
		return ui;
	}

	/** Pixels for one unit. */
	public float scale() {
		return scale;
	}

	/** How long the last font sheet took to make. */
	public long fontNanos() {
		return fontNanos;
	}

	/** As large as the system shows everything else, but never so large that the editor has no room. */
	private static float scale(Window window) {
		float asked = Float.parseFloat(System.getProperty("teseract.editor.scale", "0"));
		if (!(asked > 0)) asked = SDLVideo.SDL_GetWindowDisplayScale(window.handle());
		if (!(asked > 0)) asked = 1;
		float room = Math.min(window.getWidth() / ROOM_X, window.getHeight() / ROOM_Y);
		// In steps, so that the letters are not made anew at every move while somebody changes the size of the window.
		return Math.max(LEAST, (float) Math.floor(Math.min(asked, Math.max(room, LEAST)) * 8) / 8);
	}

	private void fonts(float scale) {
		long before = System.nanoTime();
		ImFontAtlas atlas = ImGui.getIO().getFonts();
		atlas.clear();
		short[] ranges = letters.ranges();
		int title = (int) Math.round(TITLE * scale), line = (int) Math.round(LINE * scale), small = (int) Math.round(SMALL * scale), sign = (int) Math.round(SIGN * scale), smallSign = (int) Math.round(SMALL_SIGN * scale);
		try {
			byte[] regular = read("font/pretendard-regular.ttf"), semibold = read("font/pretendard-semibold.ttf"), signs = read("font/signs.ttf");
			short[] all = {(short) Ui.Sign.FIRST, (short) (Ui.Sign.FIRST + Ui.Sign.values().length - 1), 0};
			ui.fonts(font(atlas, semibold, title, ranges), font(atlas, regular, line, ranges), font(atlas, semibold, line, ranges), font(atlas, regular, small, ranges), font(atlas, signs, sign, all), font(atlas, signs, smallSign, all),
					new int[] {title, line, small, sign, smallSign}, scale);
		} catch (IOException e) {
			throw new IllegalStateException(e);
		}
		ImInt w = new ImInt(), h = new ImInt();
		Paint.font(atlas.getTexDataAsAlpha8(w, h), w.get(), h.get());
		atlas.setTexID(Paint.FONT);
		atlas.clearTexData();
		if (this.scale != scale) Theme.apply(ImGui.getStyle(), scale);
		this.scale = scale;
		fontNanos = System.nanoTime() - before;
		LOG.debug("Font sheet {}x{} for {} in {} ms", w, h, scale, fontNanos / 1_000_000);
	}

	private static ImFont font(ImFontAtlas atlas, byte[] file, int size, short[] ranges) {
		ImFontConfig config = new ImFontConfig();
		config.setPixelSnapH(true);
		config.setOversampleH(1);
		config.setOversampleV(1);
		ImFont font = atlas.addFontFromMemoryTTF(file, size, config, ranges);
		config.destroy();
		return font;
	}

	/** Builds one frame. The mouse is in pixels. If {@code screen} breaks, everything begins anew with the next frame and the error goes on to the caller. */
	public void frame(Window window, float mouseX, float mouseY, Consumer<Ui> screen) {
		ImGuiContext before = ImGui.getCurrentContext();
		ImGui.setCurrentContext(context);
		drawn = false;
		boolean open = false;
		try {
			float wanted = scale(window);
			if (letters.needsMore() || wanted != scale) fonts(wanted);
			ImGuiIO io = ImGui.getIO();
			io.setDisplaySize(window.getWidth(), window.getHeight());
			io.setDisplayFramebufferScale(1, 1);
			io.addMousePosEvent(mouseX, mouseY);
			// A letter that is not on the sheet yet may turn up. Then the sheet is made and the frame once more, so that nobody sees it missing.
			for (int tries = 0; tries < 2; tries++) {
				if (tries > 0) fonts(scale);
				long now = System.nanoTime();
				io.setDeltaTime(Math.clamp((now - last) / 1e9F, 1e-4F, 0.5F));
				last = now;
				Paint.forget();
				ImGui.newFrame();
				open = true;
				ui.begin(window.getWidth(), window.getHeight());
				screen.accept(ui);
				ui.end();
				ImGui.render();
				open = false;
				if (!letters.needsMore()) break;
			}
			drawn = true;
		} catch (RuntimeException e) {
			if (open) ImGui.endFrame();
			ImGui.destroyContext(context);
			context = begin();
			scale = 0;
			ui.forget();
			throw e;
		} finally {
			ImGui.setCurrentContext(before);
		}
	}

	/** Puts the last frame on a picture. */
	public void draw(GpuTextureView target, int width, int height) {
		if (!drawn) return;
		ImGuiContext before = ImGui.getCurrentContext();
		ImGui.setCurrentContext(context);
		try {
			Paint.draw(ImGui.getDrawData(), target, width, height);
		} finally {
			ImGui.setCurrentContext(before);
		}
	}

	/** Something happened to the mouse. {@code button} counts from 0. */
	public void button(int button, boolean down) {
		with(io -> io.addMouseButtonEvent(button, down));
	}

	public void wheel(double x, double y) {
		with(io -> io.addMouseWheelEvent((float) x, (float) y));
	}

	private void with(Consumer<ImGuiIO> news) {
		ImGuiContext before = ImGui.getCurrentContext();
		ImGui.setCurrentContext(context);
		try {
			news.accept(ImGui.getIO());
		} finally {
			ImGui.setCurrentContext(before);
		}
	}

	/** The screen is gone: nothing is held down or typed any more, and there is nothing to draw. */
	public void leave() {
		for (int i = 0; i < 3; i++) button(i, false);
		drawn = false;
		ui.forget();
	}
}
