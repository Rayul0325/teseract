package teseract.editor;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.platform.cursor.CursorType;
import com.mojang.blaze3d.platform.cursor.CursorTypes;
import java.util.Objects;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.InputQuirks;
import net.minecraft.client.input.InputWithModifiers;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.PreeditEvent;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;
import org.slf4j.LoggerFactory;
import teseract.editor.model.Line;
import teseract.editor.ui.Host;
import teseract.editor.ui.Ui;
import teseract.replay.Replays;

/** A screen of the game that Dear ImGui draws. It brings the mouse, the keys and the letters of the game there. */
abstract class UiScreen extends Screen {
	private static final int MOST_FAILURES = 3;
	private static boolean used;

	private final Host host;
	private int failures;
	private boolean writes;
	/** The buttons of the mouse that are held, as bits, and when somebody last did anything. */
	private int held;
	private long touched;

	/** Something is held with the mouse, or somebody types. */
	final boolean isHeld() {
		return held != 0 || ui().isTyping();
	}

	/** Somebody drags, types, or has done something a moment ago. Nobody takes the screen away then. */
	final boolean isBusy() {
		return isHeld() || System.nanoTime() - touched < 700_000_000L;
	}

	/** Only after {@link Host#get} has given one. */
	UiScreen(Component title) {
		super(title);
		host = Objects.requireNonNull(Host.get());
		used = true;
	}

	/** Whether any was ever opened. Until then nothing of this is even looked at. */
	static boolean isUsed() {
		return used;
	}

	final Host host() {
		return host;
	}

	final Ui ui() {
		return host.ui();
	}

	/** Everything on the screen, in every frame. */
	protected abstract void draw(Ui ui);

	/** A key that is not for a text. False if it means nothing. */
	protected abstract boolean key(KeyEvent event);

	/** Escape, when there is no text and no popup to give up. */
	protected abstract void escape();

	protected void wheel(double x, double y) {
		host.wheel(x, y);
	}

	// ---- drawing

	/** Puts what was built in this frame on the picture of the game. */
	static void drawShown() {
		Minecraft game = Minecraft.getInstance();
		if (!(game.gui.screen() instanceof UiScreen screen) || game.gui.overlay() != null) return;
		RenderTarget target = game.gameRenderer.mainRenderTarget();
		if (target.getColorTextureView() != null) screen.host.draw(target.getColorTextureView(), target.width, target.height);
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor graphics) {}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics) {
		Window window = minecraft.getWindow();
		Ui ui = host.ui();
		ui.shift = InputConstants.isKeyDown(InputConstants.KEY_LSHIFT) || InputConstants.isKeyDown(InputConstants.KEY_RSHIFT);
		ui.alt = alt();
		ui.control = isCommandDown();
		float x = (float) (minecraft.mouseHandler.getScaledXPos(window) * window.getWidth() / window.getGuiScaledWidth()), y = (float) (minecraft.mouseHandler.getScaledYPos(window) * window.getHeight() / window.getGuiScaledHeight());
		long before = System.nanoTime();
		try {
			host.frame(window, x, y, this::draw);
			failures = 0;
		} catch (RuntimeException e) {
			LoggerFactory.getLogger("teseract").error("The editor could not be drawn", e);
			// Once can be bad luck. Again and again means that nobody could do anything here any more.
			if (++failures >= MOST_FAILURES) Editor.broke();
			return;
		}
		built = System.nanoTime() - before;
		CursorType pointer = switch (ui.pointer()) {
			case ARROW -> null;
			case HAND -> CursorTypes.POINTING_HAND;
			case TEXT -> CursorTypes.IBEAM;
			case SIDEWAYS -> CursorTypes.RESIZE_EW;
			case UPDOWN -> CursorTypes.RESIZE_NS;
			case CROSS -> CursorTypes.CROSSHAIR;
		};
		if (pointer != null) graphics.requestCursor(pointer);
		letters(window);
	}

	/** How long the last frame took to build, for tests. */
	static long built;

	/** The input method of the system is on only while somebody types, and its window belongs to the caret. */
	private void letters(Window window) {
		boolean now = ui().isTyping();
		if (now != writes) {
			writes = now;
			minecraft.textInputManager().onTextInputFocusChange(this, now);
		}
		float[] at = ui().typingAt();
		if (at == null) return;
		double scale = window.getGuiScale();
		minecraft.textInputManager().setTextInputArea((int) (at[0] / scale), (int) (at[1] / scale), (int) (at[0] / scale) + 1, (int) ((at[1] + at[2]) / scale));
	}

	@Override
	public void removed() {
		if (writes) minecraft.textInputManager().onTextInputFocusChange(this, false);
		writes = false;
		held = 0;
		host.leave();
	}

	/** Every key is for this screen, except those for pictures and the whole screen. Or the game opens the list of friends for an O, also in the middle of a name. */
	@Override
	public boolean isInputCaptured() {
		return true;
	}

	// ---- the mouse

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		int button = button(event);
		touched = System.nanoTime();
		if (button >= 0) held |= 1 << button;
		if (button >= 0) host.button(button, true);
		return true;
	}

	@Override
	public boolean mouseReleased(MouseButtonEvent event) {
		int button = button(event);
		touched = System.nanoTime();
		if (button >= 0) held &= ~(1 << button);
		if (button >= 0) host.button(button, false);
		return true;
	}

	/** The game counts left, middle, right from 1, ImGui left, right, middle from 0. */
	private static int button(MouseButtonEvent event) {
		return event.isLeftMouse() ? 0 : event.isRightMouse() ? 1 : event.isMiddleMouse() ? 2 : -1;
	}

	@Override
	public boolean mouseScrolled(double x, double y, double sideways, double down) {
		wheel(-sideways, down);
		return true;
	}

	// ---- keys and letters

	/** The key that goes with a letter for a command: Control, or Command on a Mac. */
	static boolean command(InputWithModifiers event) {
		return event.hasControlDownWithQuirk() || isCommandDown();
	}

	/** Whether a key is held that nobody flies with: Alt, or Command on a Mac. */
	static boolean holdsMore() {
		return alt() || InputQuirks.REPLACE_CTRL_KEY_WITH_CMD_KEY && isCommandDown();
	}

	private static boolean isCommandDown() {
		return InputQuirks.REPLACE_CTRL_KEY_WITH_CMD_KEY ? InputConstants.isKeyDown(InputConstants.KEY_LGUI) || InputConstants.isKeyDown(InputConstants.KEY_RGUI)
				: InputConstants.isKeyDown(InputConstants.KEY_LCONTROL) || InputConstants.isKeyDown(InputConstants.KEY_RCONTROL);
	}

	static boolean shift(InputWithModifiers event) {
		return event.hasShiftDown() || InputConstants.isKeyDown(InputConstants.KEY_LSHIFT) || InputConstants.isKeyDown(InputConstants.KEY_RSHIFT);
	}

	static boolean alt() {
		return InputConstants.isKeyDown(InputConstants.KEY_LALT) || InputConstants.isKeyDown(InputConstants.KEY_RALT);
	}

	/** Whether this key has that letter. Where a keyboard has other letters than Latin ones, its place counts. */
	static boolean is(KeyEvent event, int place, int letter) {
		return event.keycode() == letter || (event.keycode() < InputConstants.KEYCODE_A || event.keycode() > InputConstants.KEYCODE_Z) && event.key() == place;
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		touched = System.nanoTime();
		if (event.isEscape()) {
			if (!ui().escape()) escape();
			return true;
		}
		Line line = ui().isTyping() ? ui().line() : null;
		if (line != null) {
			write(line, event);
			return true;
		}
		return key(event);
	}

	private void write(Line line, KeyEvent event) {
		boolean command = command(event), shift = shift(event), word = event.hasAltDown() || command;
		// These keys belong to the input method while it puts a letter together.
		if (!line.composing().isEmpty()) return;
		switch (event.key()) {
			case InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER, InputConstants.KEY_TAB -> ui().enter();
			case InputConstants.KEY_BACKSPACE -> line.back(word);
			case InputConstants.KEY_DELETE -> line.delete();
			case InputConstants.KEY_LEFT -> line.left(word, shift);
			case InputConstants.KEY_RIGHT -> line.right(word, shift);
			case InputConstants.KEY_HOME, InputConstants.KEY_UP -> line.go(0, shift);
			case InputConstants.KEY_END, InputConstants.KEY_DOWN -> line.go(line.text().length(), shift);
			default -> {
				if (!command) return;
				if (is(event, InputConstants.KEY_A, InputConstants.KEYCODE_A)) line.all();
				else if (is(event, InputConstants.KEY_C, InputConstants.KEYCODE_C)) copy(line.picked());
				else if (is(event, InputConstants.KEY_X, InputConstants.KEYCODE_X)) copy(line.cut());
				else if (is(event, InputConstants.KEY_V, InputConstants.KEYCODE_V)) line.type(minecraft.keyboardHandler.getClipboard());
			}
		}
	}

	private void copy(String text) {
		if (!text.isEmpty()) minecraft.keyboardHandler.setClipboard(text);
	}

	@Override
	public boolean charTyped(CharacterEvent event) {
		if (!ui().isTyping()) return false;
		ui().type(event.codepoint());
		return true;
	}

	@Override
	public boolean preeditUpdated(@Nullable PreeditEvent event) {
		ui().compose(event == null ? "" : event.fullText());
		return true;
	}

	/** As behind the game's own menus: a world that belongs to the player alone waits. */
	@Override
	public boolean isPauseScreen() {
		return !Replays.isOn() && !Editor.runsOn();
	}
}
