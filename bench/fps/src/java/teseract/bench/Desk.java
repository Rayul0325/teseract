package teseract.bench;

import org.lwjgl.sdl.SDLEvents;
import org.lwjgl.sdl.SDLKeyboard;
import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.sdl.SDL_Event;
import org.lwjgl.system.JNI;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.Platform;
import org.lwjgl.system.macosx.ObjCRuntime;

/** Mouse and keys as they come from the system, for the screens of other mods. They go only to this game, and the mouse of the computer stays where it is. */
final class Desk {
	private Desk() {}

	private static void send(java.util.function.Consumer<SDL_Event> what) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			SDL_Event event = SDL_Event.calloc(stack);
			what.accept(event);
			SDLEvents.SDL_PushEvent(event);
		}
	}

	private static float lastX, lastY;

	/** In units of the desktop, from the corner of the window. */
	static void move(long window, float x, float y) {
		float byX = x - lastX, byY = y - lastY;
		lastX = x;
		lastY = y;
		moveBy(window, byX, byY);
	}

	/** From where it is. What a mouse does while a game has taken it: the place says nothing then. */
	static void turn(long window, float byX, float byY) {
		moveBy(window, byX, byY);
	}

	private static void moveBy(long window, float byX, float byY) {
		float x = lastX, y = lastY;
		send(event -> event.motion().set(SDLEvents.SDL_EVENT_MOUSE_MOTION, System.nanoTime(), SDLVideo.SDL_GetWindowID(window), 0, 0, x, y, byX, byY));
	}

	static void button(long window, float x, float y, int button, boolean down) {
		send(event -> event.button().set(down ? SDLEvents.SDL_EVENT_MOUSE_BUTTON_DOWN : SDLEvents.SDL_EVENT_MOUSE_BUTTON_UP, System.nanoTime(), SDLVideo.SDL_GetWindowID(window), 0, (byte) button, down, (byte) 1, x, y));
	}

	/** {@code modifiers}: 0x40 for Control, 0x400 for Command. */
	static void key(long window, int scancode, int modifiers, boolean down) {
		send(event -> event.key().set(down ? SDLEvents.SDL_EVENT_KEY_DOWN : SDLEvents.SDL_EVENT_KEY_UP, System.nanoTime(), SDLVideo.SDL_GetWindowID(window), 0, scancode, SDLKeyboard.SDL_GetKeyFromScancode(scancode, (short) 0, false), (short) modifiers, (short) 0, down, false));
	}

	static void type(long window, String text) {
		// The system reads the letters only when the event is taken, so they are never given back. It is a handful of bytes.
		send(event -> event.text().set(SDLEvents.SDL_EVENT_TEXT_INPUT, System.nanoTime(), SDLVideo.SDL_GetWindowID(window), MemoryUtil.memUTF8(text)));
	}

	// ---- the question of a Mac where to save a file

	private static final long SEND = Platform.get() == Platform.MACOSX ? ObjCRuntime.getLibrary().getFunctionAddress("objc_msgSend") : 0;

	private static long ask(long who, String what) {
		return JNI.invokePPP(who, ObjCRuntime.sel_getUid(what), SEND);
	}

	private static long ask(long who, String what, long with) {
		return JNI.invokePPPP(who, ObjCRuntime.sel_getUid(what), with, SEND);
	}

	private static long text(String text) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			return ask(ObjCRuntime.objc_getClass("NSString"), "stringWithUTF8String:", MemoryUtil.memAddress(stack.UTF8(text)));
		}
	}

	/** Chooses a folder and a name, and presses "Save". False if nobody asks. Only for a window of this very game. */
	static boolean save(String folder, String name) {
		if (SEND == 0) return false;
		long windows = ask(ask(ObjCRuntime.objc_getClass("NSApplication"), "sharedApplication"), "windows"), panel = ObjCRuntime.objc_getClass("NSSavePanel");
		for (long i = 0, count = ask(windows, "count"); i < count; i++) {
			long window = ask(windows, "objectAtIndex:", i);
			if ((ask(window, "isKindOfClass:", panel) & 0xFF) == 0 || (ask(window, "isVisible") & 0xFF) == 0) continue;
			ask(window, "setDirectoryURL:", ask(ObjCRuntime.objc_getClass("NSURL"), "fileURLWithPath:", text(folder)));
			ask(window, "setNameFieldStringValue:", text(name));
			// A question that hangs on the window of the game ends as if "Save" was pressed. There is no other way without the rights to use the keyboard of the Mac.
			long parent = ask(window, "sheetParent");
			if (parent == 0) return false;
			JNI.invokePPPPV(parent, ObjCRuntime.sel_getUid("endSheet:returnCode:"), window, 1, SEND);
			return true;
		}
		return false;
	}
}
