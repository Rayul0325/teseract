package teseract.editor.model;

import static com.mojang.blaze3d.platform.InputConstants.*;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** What each key does in the editor. The user can give every action another key. */
public final class Keys {
	/** A key by its place on the keyboard. {@code command} is Control, or Command on a Mac; with it the key is known by its letter instead. */
	public record Combo(int key, boolean command, boolean shift, boolean alt) {
		public Combo(int key, boolean command, boolean shift) {
			this(key, command, shift, false);
		}

		/** What was pressed. {@code letter} is what the key means on this keyboard. */
		public static Combo of(int place, int letter, boolean command, boolean shift, boolean alt) {
			// Where a keyboard has other letters than Latin ones, its place counts.
			return new Combo(command && letter >= KEYCODE_A && letter <= KEYCODE_Z ? KEY_A + letter - KEYCODE_A : place, command, shift, alt);
		}

		String write() {
			return (command ? "command+" : "") + (shift ? "shift+" : "") + (alt ? "alt+" : "") + key;
		}

		static @Nullable Combo read(String text) {
			try {
				return new Combo(Integer.parseInt(text.substring(text.lastIndexOf('+') + 1)), text.contains("command+"), text.contains("shift+"), text.contains("alt+"));
			} catch (NumberFormatException e) {
				return null;
			}
		}
	}

	private static Combo key(int key) {
		return new Combo(key, false, false);
	}

	private static Combo shift(int key) {
		return new Combo(key, false, true);
	}

	private static Combo command(int key) {
		return new Combo(key, true, false);
	}

	private static Combo alt(int key, boolean shift) {
		return new Combo(key, false, shift, true);
	}

	/** In the order in which the user sees them. The first key of each is the one that is shown. Whatever Premiere Pro has as well has its key from there; where a Mac has another one there, both work. */
	public enum Action {
		PLAY(false, key(KEY_SPACE)), SHUTTLE_BACK(false, key(KEY_J)), STOP(false, key(KEY_K)), SHUTTLE_ON(false, key(KEY_L)), SLOW_BACK(false, shift(KEY_J)), SLOW_ON(false, shift(KEY_L)),
		SLOWER(false, key(KEY_LBRACKET)), FASTER(false, key(KEY_RBRACKET)), BACK(true, key(KEY_LEFT)), FORWARD(true, key(KEY_RIGHT)), FIVE_BACK(true, shift(KEY_LEFT)), FIVE_FORWARD(true, shift(KEY_RIGHT)), TICK_BACK(true, key(KEY_COMMA)), TICK_FORWARD(true, key(KEY_PERIOD)),
		SECOND_BACK(true, shift(KEY_COMMA)), SECOND_FORWARD(true, shift(KEY_PERIOD)), KEY_BEFORE(true, key(KEY_UP)), KEY_AFTER(true, key(KEY_DOWN)), START(false, key(KEY_HOME)),
		END(false, key(KEY_END)), CAMERA(false, key(KEY_C)), VIEW(false, key(KEY_V)), MARK_IN(false, key(KEY_I)), MARK_OUT(false, key(KEY_O)),
		GO_IN(false, shift(KEY_I)), GO_OUT(false, shift(KEY_O)), CLEAR_IN(false, new Combo(KEY_I, true, true), alt(KEY_I, false)), CLEAR_OUT(false, new Combo(KEY_O, true, true), alt(KEY_O, false)),
		CLEAR_BOTH(false, new Combo(KEY_X, true, true), alt(KEY_X, false)), MARKER(false, key(KEY_M)), MARKER_AFTER(true, shift(KEY_M)), MARKER_BEFORE(true, new Combo(KEY_M, true, true)), UNDO(true, command(KEY_Z)),
		REDO(true, new Combo(KEY_Z, true, true), command(KEY_Y)), COPY(false, command(KEY_C)), CUT(false, command(KEY_X)), PASTE(false, command(KEY_V)), ALL(false, command(KEY_A)), DELETE(false, key(KEY_DELETE), key(KEY_BACKSPACE)),
		ZOOM_IN(true, key(KEY_EQUALS), key(KEY_ADD)), ZOOM_OUT(true, key(KEY_MINUS)), ZOOM_ALL(false, key(KEY_BACKSLASH)), EXPORT(false, command(KEY_M)), LAYOUT(false, key(KEY_TAB)), HIDE(false, key(KEY_F1)),
		ZOOM_PICKED(false, shift(KEY_Z)), NUDGE_BACK(true, alt(KEY_LEFT, false)), NUDGE_FORWARD(true, alt(KEY_RIGHT, false)), NUDGE_FAR_BACK(true, alt(KEY_LEFT, true)), NUDGE_FAR_FORWARD(true, alt(KEY_RIGHT, true)), GUIDES(false, key(KEY_G)), LEAN_LEFT(true, key(KEY_Q)), LEAN_RIGHT(true, key(KEY_E));

		/** Whether it goes on while the key is held. */
		public final boolean repeats;
		private final List<Combo> usual;

		Action(boolean repeats, Combo... usual) {
			this.repeats = repeats;
			this.usual = List.of(usual);
		}

		/** The end of its name among the texts. */
		public String id() {
			return name().toLowerCase(Locale.ROOT);
		}
	}

	private final Map<Action, Combo> own = new EnumMap<>(Action.class);

	/** The keys of this action. */
	public List<Combo> of(Action action) {
		Combo mine = own.get(action);
		return mine != null ? List.of(mine) : action.usual;
	}

	/** What works while somebody flies, besides the keys that fly. No constant of this class: the actions need this class for their keys, and whoever asks for them first would find them missing here. */
	private static List<Action> inFlight() {
		return List.of(Action.CAMERA, Action.GUIDES);
	}

	/**
	 * What a key does while somebody flies, or null for nothing. {@code plain} is the key as if no other were held: whoever sneaks holds Shift, and whoever sprints holds Control, and with that this key would mean something else.
	 * It is null if a key is held that has nothing to do with flying.
	 */
	public @Nullable Action inFlight(Combo pressed, @Nullable Combo plain) {
		for (Action one : inFlight()) if (of(one).contains(pressed)) return one;
		if (plain != null) for (Action one : inFlight()) if (of(one).contains(plain)) return one;
		return null;
	}

	/** This key and no other. */
	public void set(Action action, Combo key) {
		if (action.usual.getFirst().equals(key)) own.remove(action);
		else own.put(action, key);
	}

	public void reset(Action action) {
		own.remove(action);
	}

	public void resetAll() {
		own.clear();
	}

	public boolean isUsual(Action action) {
		return !own.containsKey(action);
	}

	/** Others that hear the same key. */
	public List<Action> clashes(Action action) {
		List<Action> all = new ArrayList<>();
		for (Action other : Action.values()) if (other != action && of(other).stream().anyMatch(of(action)::contains)) all.add(other);
		return all;
	}

	/** What a key does, or null. If two actions have the same, the one that the user has given it wins. Alt and Shift mean nothing where nobody has asked for them. */
	public @Nullable Action find(Combo pressed) {
		Action found = null;
		for (Action one : Action.values()) if (of(one).contains(pressed) && (found == null || isUsual(found) && !isUsual(one))) found = one;
		if (found != null || !pressed.shift && !pressed.alt) return found;
		return find(new Combo(pressed.key, pressed.command, pressed.alt && pressed.shift, false));
	}

	/** Only what is not as usual. */
	public JsonObject write() {
		JsonObject all = new JsonObject();
		own.forEach((action, key) -> {
			JsonArray keys = new JsonArray();
			keys.add(key.write());
			all.add(action.id(), keys);
		});
		return all;
	}

	/** Leaves out what it does not understand. False if there was any of that. */
	public boolean read(JsonObject all) {
		own.clear();
		int read = 0;
		for (Action one : Action.values()) {
			JsonElement keys = all.get(one.id());
			if (keys == null || !keys.isJsonArray() || keys.getAsJsonArray().isEmpty() || !keys.getAsJsonArray().get(0).isJsonPrimitive()) continue;
			Combo key = Combo.read(keys.getAsJsonArray().get(0).getAsString());
			if (key == null) continue;
			set(one, key);
			read++;
		}
		return read == all.size();
	}
}
