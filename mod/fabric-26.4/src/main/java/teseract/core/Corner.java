package teseract.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.Util;
import org.jspecify.annotations.Nullable;
import teseract.worker.Worker;

/**
 * The small texts in the upper left corner: marks that stay (such as "recording"), notes that go away by themselves, and problems
 * that stay until they are solved. Only on the game's thread. When there is nothing to say, a frame costs one comparison.
 */
public final class Corner {
	private Corner() {}

	private static final long NOTE_MILLIS = 5_000;
	private static final int MOST_NOTES = 4;
	private static final int TEXT = Flat.INK, QUIET = 0xFFC8C8C8, BACK = 0xD81B1B1B, PROBLEM = 0xFFF5C700;
	private static final int EDGE = 5, PAD = 5, LINE = 10, DOT = 5, GAP = 3;

	private static final class Entry {
		final Component text;
		final @Nullable Component hint;
		final int color;
		final long until;
		/** How it was laid out last, and for what. */
		private @Nullable Laid laid;

		Entry(Component text, @Nullable Component hint, int color, long until) {
			this.text = text;
			this.hint = hint;
			this.color = color;
			this.until = until;
		}

		/** The same as long as neither the size of the interface nor the language is another one. A language is read again with the fonts. */
		Laid laid(Font font, int most) {
			int scale = Minecraft.getInstance().getWindow().getGuiScale();
			Language language = Language.getInstance();
			if (laid != null && laid.most == most && laid.scale == scale && laid.language == language) return laid;
			List<FormattedCharSequence> lines = font.split(Flat.words(text), most), hints = hint == null ? List.of() : font.split(Flat.words(hint), most);
			int width = 0;
			for (FormattedCharSequence line : lines) width = Math.max(width, font.width(line));
			for (FormattedCharSequence line : hints) width = Math.max(width, font.width(line));
			return laid = new Laid(lines, hints, width, most, scale, language);
		}
	}

	private record Laid(List<FormattedCharSequence> text, List<FormattedCharSequence> hint, int width, int most, int scale, Language language) {}

	private static final Map<String, Entry> marks = new LinkedHashMap<>();
	private static final Map<String, Entry> problems = new LinkedHashMap<>();
	private static final List<Entry> notes = new ArrayList<>();
	private static int hidden;
	private static boolean empty = true;

	/** Shows a line with a small dot of this color ({@code 0xRRGGBB}) until {@link #unmark}. The same id replaces it. */
	public static void mark(String id, Component text, int color) {
		marks.put(id, new Entry(text, null, 0xFF000000 | color, 0));
		empty = false;
	}

	public static void unmark(String id) {
		marks.remove(id);
		look();
	}

	/** Shows a line for a few seconds, such as "AI started recording". */
	public static void note(Component text) {
		if (notes.size() == MOST_NOTES) notes.removeFirst();
		notes.add(new Entry(text, null, 0, Util.getMillis() + NOTE_MILLIS));
		empty = false;
	}

	/** Shows what is wrong and what to do until {@link #solved}. The same id replaces it. */
	public static void problem(String id, Component message, Component hint) {
		problems.put(id, new Entry(message, hint, PROBLEM, 0));
		empty = false;
	}

	/** What this problem says, or null if there is none of that name. */
	public static @Nullable Line problem(String id) {
		Entry found = problems.get(id);
		return found == null ? null : new Line(found.text, found.hint);
	}

	public static void solved(String id) {
		problems.remove(id);
		look();
	}

	private static boolean alone;
	private static @Nullable Entry word;

	/** From now on nothing is said but {@link #word}, for somebody who wants to see only the world. What else there is to say waits. */
	public static void alone(boolean on) {
		alone = on;
		word = null;
	}

	/** Says this for a moment, in place of the one before. Null takes it back. */
	public static void word(@Nullable Component text) {
		word = text == null ? null : new Entry(text, null, 0, Util.getMillis() + NOTE_MILLIS);
	}

	/** Whether the last frame may have such a word on it. */
	public static boolean hasWord() {
		return word != null;
	}

	/** What {@link #hide} gives back. */
	public interface Hidden extends AutoCloseable {
		@Override
		void close();
	}

	/** Leaves the corner out of every frame until the result is closed. For pictures that are kept, such as those of a video. */
	public static Hidden hide() {
		hidden++;
		return new Hidden() {
			private boolean over;

			@Override
			public void close() {
				if (!over) hidden--;
				over = true;
			}
		};
	}

	/** What a line says. {@code hint} is what to do, only for a problem. */
	public record Line(Component text, @Nullable Component hint) {}

	/** What is wrong, or else the newest note, for a screen that covers the corner. Null if there is nothing to say. */
	public static @Nullable Line newest() {
		notes.removeIf(note -> note.until <= Util.getMillis());
		look();
		Entry found = problems.isEmpty() ? notes.isEmpty() ? null : notes.getLast() : problems.values().iterator().next();
		return found == null ? null : new Line(found.text, found.hint);
	}

	/** Every text that is there now, for tests. */
	public static List<String> texts() {
		List<String> all = new ArrayList<>();
		for (Entry one : everything()) {
			all.add(one.text.getString());
			if (one.hint != null) all.add(one.hint.getString());
		}
		return all;
	}

	private static void look() {
		empty = marks.isEmpty() && problems.isEmpty() && notes.isEmpty();
	}

	private static List<Entry> everything() {
		List<Entry> all = new ArrayList<>(marks.values());
		all.addAll(problems.values());
		all.addAll(notes);
		return all;
	}

	/** Called for every frame, after everything else on the screen. */
	public static void draw(GuiGraphicsExtractor graphics) {
		if (alone && word != null && word.until <= Util.getMillis()) word = null;
		if (alone ? word == null : empty) return;
		if (hidden > 0 || Worker.isActive()) return;
		if (!alone && !notes.isEmpty()) {
			long now = Util.getMillis();
			notes.removeIf(note -> note.until <= now);
			look();
			if (empty) return;
		}
		Minecraft game = Minecraft.getInstance();
		// F1 clears the whole screen, and that is meant.
		if (!alone && game.level != null && game.gui.screen() == null && game.gui.hud.isHidden()) return;
		Font font = game.font;
		int most = Math.max(80, Math.min(240, graphics.guiWidth() / 2));
		// F3 fills the upper corners.
		int y = game.getDebugOverlay().showDebugScreen() ? graphics.guiHeight() / 2 : EDGE;
		for (Entry one : alone ? List.of(word) : everything()) {
			int left = EDGE + PAD + (one.color != 0 ? DOT + PAD : 0);
			Laid laid = one.laid(font, most);
			List<FormattedCharSequence> text = laid.text, hint = laid.hint;
			int width = laid.width;
			int height = (text.size() + hint.size()) * LINE + 2 * PAD - 2;
			Flat.round(graphics, EDGE, y, left + width + PAD + 1, y + height, 3, BACK);
			if (one.color != 0) Flat.round(graphics, EDGE + PAD, y + PAD + 1, EDGE + PAD + DOT, y + PAD + 1 + DOT, DOT / 2.0, one.color);
			int line = y + PAD;
			for (FormattedCharSequence part : text) {
				graphics.text(font, part, left, line, TEXT, false);
				line += LINE;
			}
			for (FormattedCharSequence part : hint) {
				graphics.text(font, part, left, line, QUIET, false);
				line += LINE;
			}
			y += height + GAP;
		}
	}
}
