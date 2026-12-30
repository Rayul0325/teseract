package teseract.editor.windows;

import static teseract.editor.Say.say;
import static teseract.editor.ui.Theme.*;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.locale.Language;
import org.jspecify.annotations.Nullable;
import teseract.editor.Editor;
import teseract.editor.EditorWindow;
import teseract.editor.Say;
import teseract.editor.Studio;
import teseract.editor.model.Keys;
import teseract.editor.model.Keys.Action;
import teseract.editor.ui.Ui;
import teseract.editor.ui.Ui.Font;
import teseract.editor.ui.Ui.Look;
import teseract.record.RecordKeys;

/** What the keys do, and how to give something another key. */
final class KeysWindow implements EditorWindow {
	/** These belong to the game's own list of keys, and are changed there. */
	private static final List<KeyMapping> GAME = List.of(RecordKeys.START, RecordKeys.PAUSE, RecordKeys.MARKER, RecordKeys.CANCEL, Editor.OPEN);

	/** What gets the next key that is pressed: an {@link Action} or a {@link KeyMapping}. */
	private @Nullable Object waits;
	private boolean unsaved;

	@Override
	public int width() {
		return 620;
	}

	@Override
	public int height() {
		return 760;
	}

	@Override
	public void opened(@Nullable Studio studio) {
		waits = null;
	}

	@Override
	public float draw(Ui ui, @Nullable Studio studio, float x, float y, float w, float h) {
		Keys keys = Editor.keys();
		String all = say("keys.reset_all");
		float bw = ui.buttonWidth(Font.SMALL, all), foot = ui.p(52), right = x + w - ui.p(12), begin = ui.beginScroll("keys", x, y, w, h - foot), top = begin;
		if (unsaved) top = ui.paragraph(Font.SMALL, x, top, w - ui.p(12), YELLOW_1100, say("keys.unsaved")) + ui.p(6);
		top = title(ui, x, top, say("keys.editor"));
		for (Action one : Action.values()) {
			String clash = keys.clashes(one).stream().map(other -> say("keys." + other.id())).collect(Collectors.joining(", "));
			top = row(ui, one, one.id(), say("keys." + one.id()), keys.of(one).stream().map(Say::key).collect(Collectors.joining(say("keys.or"))), clash, keys.isUsual(one), x, top, right);
		}
		top = ui.paragraph(Font.SMALL, x, top + ui.p(8), w - ui.p(12), DETAIL, say("keys.mouse")) + ui.p(6);
		top = ui.paragraph(Font.SMALL, x, top, w - ui.p(12), DETAIL, say("keys.in_flight", Say.key(Action.CAMERA), Say.key(Action.GUIDES))) + ui.p(16);
		top = title(ui, x, top, say("keys.game"));
		for (KeyMapping one : GAME) top = row(ui, one, one.getName(), Language.getInstance().getOrDefault(one.getName()), one.getTranslatedKeyMessage().getString(), clashes(one), one.isDefault(), x, top, right);
		ui.endScroll(top);
		boolean usual = Arrays.stream(Action.values()).allMatch(keys::isUsual) && GAME.stream().allMatch(KeyMapping::isDefault);
		if (ui.button("resetall", x - ui.p(10), y + h - ui.p(28), bw, ui.p(28), all, Look.QUIET, !usual)) {
			keys.resetAll();
			for (KeyMapping one : GAME) one.setKey(one.getDefaultKey());
			waits = null;
			save();
			saveGame();
		}
		return top - begin + foot;
	}

	private static float title(Ui ui, float x, float y, String text) {
		ui.text(Font.BOLD, x, y + ui.p(10), INK, text);
		return y + ui.p(30);
	}

	private float row(Ui ui, Object what, String id, String name, String key, String clash, boolean usual, float x, float y, float right) {
		boolean mine = waits == what;
		float mid = y + ui.p(16), kw = ui.p(190), rw = ui.p(28), kx = right - rw - ui.p(6) - kw;
		ui.text(Font.REGULAR, x, mid, TEXT, ui.fit(Font.REGULAR, name, kx - x - ui.p(8)));
		if (ui.button("key " + id, kx, y + ui.p(2), kw, ui.p(28), mine ? say("keys.press") : key, mine ? Look.PICKED : Look.PLAIN, true)) waits = mine ? null : what;
		ui.tip(say("keys.change.tip"));
		boolean back = !usual && ui.button("reset " + id, right - rw, y + ui.p(2), rw, ui.p(28), Ui.Sign.UNDO, Look.QUIET, true);
		if (!usual) ui.tip(say("keys.reset"));
		if (back) {
			if (what instanceof Action action) {
				Editor.keys().reset(action);
				save();
			} else if (what instanceof KeyMapping mapping) {
				mapping.setKey(mapping.getDefaultKey());
				saveGame();
			}
			waits = null;
		}
		y += ui.p(34);
		if (!clash.isEmpty()) y = ui.paragraph(Font.SMALL, x, y - ui.p(4), right - x, YELLOW_1100, say("keys.clash", clash)) + ui.p(4);
		return y;
	}

	/** Other things in the game with the same key. Those for finding faults work only together with F3, so they are in nobody's way. */
	private static String clashes(KeyMapping one) {
		if (one.isUnbound()) return "";
		List<String> all = new ArrayList<>();
		for (KeyMapping other : Minecraft.getInstance().options.keyMappings) if (other != one && other.getCategory() != KeyMapping.Category.DEBUG && other.same(one)) all.add(Language.getInstance().getOrDefault(other.getName()));
		return String.join(", ", all);
	}

	private void save() {
		unsaved = !Editor.saveKeys();
	}

	private static void saveGame() {
		KeyMapping.resetMapping();
		Minecraft.getInstance().options.save();
	}

	@Override
	public boolean key(KeyEvent event) {
		Object what = waits;
		if (what == null || event.repeat() || isHeldDown(event.key())) return what != null;
		waits = null;
		if (what instanceof Action action) {
			Editor.keys().set(action, pressed(event));
			save();
		} else if (what instanceof KeyMapping mapping) {
			mapping.setKey(InputConstants.getKey(event));
			saveGame();
		}
		return true;
	}

	private static Keys.Combo pressed(KeyEvent event) {
		return Say.pressed(event);
	}

	/** Shift and the like are pressed together with another key. */
	private static boolean isHeldDown(int key) {
		return key >= InputConstants.KEY_LCONTROL && key <= InputConstants.KEY_RGUI;
	}

	@Override
	public boolean escape() {
		boolean was = waits != null;
		waits = null;
		return was;
	}
}
