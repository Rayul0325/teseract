package teseract.editor;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;
import teseract.core.Corner;
import teseract.editor.model.Keys.Action;
import teseract.editor.model.Times;
import teseract.replay.ReplayKeys;
import teseract.replay.Replays;

/**
 * The recording without the editor: the whole window is the world, the mouse looks around without a button, and the keys fly. There is no screen then, as when somebody plays. Time goes on as it did, and the keys
 * of the editor for time still work; everything that edits waits until the editor is back. The key that led here leads out, and so does Escape.
 *
 * <p>It ends when the screen of the editor comes back, whatever the reason: {@link #end} is the only way out, and takes back all that {@link #enter} has changed. What somebody can do in here besides looking belongs between the two: the flight is the
 * {@link teseract.replay.Viewer}'s, the clicks of all other keys are thrown away by {@link ReplayKeys#taken}.
 */
public final class Inside {
	private Inside() {}

	/** So long after the last movement a question does not come yet. */
	private static final long MOVES = 700_000_000L;

	/** A picture was asked for while a word was on the screen. It is taken from the first frame without it. */
	private static @Nullable KeyEvent picture;
	private static double speed;
	private static float yaw, pitch;
	private static double x, y, z;
	private static long movedAt;

	private static @Nullable Studio now() {
		EditorScreen screen = Editor.current();
		return screen != null && screen.studio().isInside() ? screen.studio() : null;
	}

	/** Out of the editor's screen, into its recording. */
	static void enter(EditorScreen screen) {
		Studio studio = screen.studio();
		if (studio.replay() == null) {
			studio.say(Say.say("inside.none"), Say.say("no_picture.rest"), false);
			return;
		}
		Minecraft game = Minecraft.getInstance();
		if (studio.isInside() || game.gui.screen() != screen || !studio.goInside()) return;
		ReplayKeys.taken(true);
		Corner.alone(true);
		Corner.word(Component.translatable("teseract.editor.inside.back", Say.key(Action.HIDE)));
		look(studio);
		movedAt = 0;
		game.gui.setScreen(null);
	}

	/** Nothing happens if nobody is there. */
	static void end(Studio studio) {
		if (!studio.isInside()) return;
		studio.comeBack();
		ReplayKeys.taken(false);
		Corner.alone(false);
		picture = null;
	}

	/** Somebody has flown or looked around a moment ago. */
	static boolean isBusy() {
		return System.nanoTime() - movedAt < MOVES;
	}

	/** True if the camera is not where it was the last time. */
	private static boolean look(Studio studio) {
		var flight = java.util.Objects.requireNonNull(studio.replay()).viewer().flight();
		boolean moved = flight.x() != x || flight.y() != y || flight.z() != z || flight.yaw() != yaw || flight.pitch() != pitch;
		x = flight.x();
		y = flight.y();
		z = flight.z();
		yaw = flight.yaw();
		pitch = flight.pitch();
		speed = flight.speed();
		return moved;
	}

	/** Before every frame of the recording. */
	static void frame(Studio studio) {
		if (!studio.isInside()) return;
		double before = speed;
		if (look(studio)) movedAt = System.nanoTime();
		if (before != speed) say("flight.speed", Times.number(speed, 1));
	}

	/** The camera was put down at this moment of the video, or it was not. {@code upright}: without its lean. */
	static void kept(boolean done, boolean upright, double t, double fps) {
		say(!done ? "camera.kept.not" : upright ? "camera.kept.upright" : "camera.kept", Times.code(t, fps));
	}

	private static void say(String key, Object... with) {
		Corner.word(Component.translatable("teseract.editor." + key, with));
	}

	/** After every frame that was drawn with all that lies over the world. */
	static void drawn() {
		KeyEvent wanted = picture;
		if (wanted == null || Corner.hasWord()) return;
		picture = null;
		// With everything that the game and other mods do for that key.
		Replays.afterFrame(() -> Minecraft.getInstance().handleGlobalKeyPress(com.mojang.blaze3d.platform.InputConstants.getKey(wanted), wanted.hasControlDownWithQuirk()));
	}

	/** Something that the game would write into the chat, such as where a picture was saved. The chat is that of the recording. True if it was said here. */
	public static boolean said(Component text) {
		EditorScreen screen = Editor.current();
		if (screen == null || screen.studio().replay() == null || !Replays.isOn()) return false;
		if (screen.studio().isInside()) Corner.word(text);
		else screen.studio().say(text.getString(), "", false);
		return true;
	}

	/** A key went down, or is held. True if it was for the editor, and the game must not hear of it. */
	public static boolean pressed(KeyEvent event) {
		Studio studio = now();
		Minecraft game = Minecraft.getInstance();
		if (studio == null || game.gui.screen() != null || game.gui.overlay() != null || event.isEscape()) return false;
		Options options = game.options;
		if (options.keyScreenshot.matches(event) && !event.repeat() && Corner.hasWord()) {
			Corner.word(null);
			picture = event;
			return true;
		}
		Action action = Editor.keys().find(Say.pressed(event));
		// With F3 a key is one for finding faults.
		if (action == null || options.keyDebugModifier.isDown()) return false;
		if (action == Action.HIDE) {
			if (!event.repeat()) game.gui.setScreen(Editor.current());
			return true;
		}
		for (KeyMapping one : new KeyMapping[] {options.keyUp, options.keyDown, options.keyLeft, options.keyRight, options.keyJump, options.keyShift}) if (one.matches(event)) return false;
		if (event.repeat() && !action.repeats) return true;
		if (action == Action.CAMERA) {
			// Whoever flies goes on flying. The word that it worked comes with the answer of the core, and why it cannot be is said at once.
			Studio.Note before = studio.note();
			studio.putCamera();
			Studio.Note now = studio.note();
			if (now != null && now != before) Corner.word(Component.literal(now.text()));
			return true;
		}
		if (studio.marks(action)) {
			say("keys." + action.id());
			return true;
		}
		if (!studio.time(action)) return false;
		switch (action) {
			case SLOWER, FASTER, SHUTTLE_BACK, SHUTTLE_ON, SLOW_BACK, SLOW_ON -> say("pace.now", Say.pace(studio.speed()));
			default -> {}
		}
		return true;
	}
}
