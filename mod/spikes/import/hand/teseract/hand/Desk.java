package teseract.hand;

import org.lwjgl.sdl.SDLEvents;
import org.lwjgl.sdl.SDLKeyboard;
import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.sdl.SDL_Event;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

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

	/** In units of the desktop, from the corner of the window. */
	static void move(long window, float x, float y) {
		send(event -> event.motion().set(SDLEvents.SDL_EVENT_MOUSE_MOTION, System.nanoTime(), SDLVideo.SDL_GetWindowID(window), 0, 0, x, y, 1, 1));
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
}
