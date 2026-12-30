package teseract.editor;

import static teseract.editor.Say.say;
import static teseract.editor.ui.Theme.*;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import teseract.editor.Things.Sort;
import teseract.editor.Things.Thing;
import teseract.editor.model.Desk;
import teseract.editor.model.Scene;
import teseract.editor.model.Seen;
import teseract.editor.ui.Ui;
import teseract.editor.ui.Ui.Font;
import teseract.editor.ui.Ui.Sign;

/** All kinds of blocks, creatures or particles, to hide one after the other: found by a part of the name, or by the picture. It stays open, because one kind is rarely enough. */
final class KindPicker {
	private KindPicker() {}

	private static final String ID = "kindshide";
	private static final double WIDE = 340, HEAD = 92, ROW = 36, HIGH = 460;

	private static Sort sort = Sort.BLOCK;
	private static List<Thing> all = List.of(), found = List.of();
	private static String asked = "";
	private static boolean toTop, begins;

	static void open(Ui ui, Studio studio, Sort of, float x, float y) {
		sort = of;
		all = found = Things.all(studio, of);
		asked = "";
		toTop = begins = true;
		ui.open(ID, x, y);
	}

	private static void ask(String text) {
		asked = text;
		toTop = true;
		String part = text.strip().toLowerCase(Locale.ROOT);
		// Also by the name in the files of the game, for whoever knows only that.
		found = part.isEmpty() ? all : all.stream().filter(one -> one.name().toLowerCase(Locale.ROOT).contains(part) || one.entries().stream().anyMatch(entry -> entry.contains(part.replace(' ', '_')))).toList();
	}

	/** Once in every frame, after everything else. */
	static void draw(Ui ui, Studio studio) {
		float w = ui.p(WIDE), h = Math.min(ui.p(HIGH), ui.height() - ui.p(16)), head = ui.p(HEAD), row = ui.p(ROW);
		if (!ui.beginPopup(ID, w, h)) return;
		ui.enter("kinds");
		float x = ui.popupX() + ui.p(6), y = ui.popupY();
		ui.text(Font.BOLD, x + ui.p(10), y + ui.p(20), INK, say("hide.title." + sort.id()));
		// Whoever opens it can write at once.
		if (begins) ui.type("search", "");
		begins = false;
		String now = ui.search("search", x + ui.p(6), y + ui.p(40), w - ui.p(24), ui.p(CONTROL), asked, say("hide.search"));
		if (!now.equals(asked)) ask(now);
		Scene scene = studio.scene();
		Desk desk = studio.desk();
		if (scene != null && desk != null) list(ui, scene, desk, x, y + head, w - ui.p(12), h - head - ui.p(8), row);
		ui.leave();
		ui.endPopup();
	}

	private static void list(Ui ui, Scene scene, Desk desk, float x, float y, float w, float h, float row) {
		if (found.isEmpty()) {
			ui.paragraph(Font.SMALL, x + ui.p(10), y + ui.p(8), w - ui.p(20), DETAIL, say("hide.none"));
			return;
		}
		int here = (int) found.stream().filter(Thing::here).count();
		boolean parts = here > 0 && here < found.size();
		float line = ui.p(26);
		ui.toTop(toTop);
		float top = ui.beginScroll("things", x, y, w, h), at = top;
		ui.toTop(false);
		toTop = false;
		for (int i = 0; i < found.size(); i++) {
			if (here > 0 && (i == 0 || i == here)) {
				if (at + line > y && at < y + h) ui.text(Font.SMALL, x + ui.p(10), at + line / 2, DETAIL, say(i == 0 ? "hide.here." + sort.id() : "hide.rest"));
				at += line;
			}
			// There are a thousand of them, and a dozen on the screen.
			if (at + row > y && at < y + h) row(ui, scene.visible(), desk, found.get(i), x, at, w - ui.p(10), row);
			at += row;
		}
		ui.endScroll(top + found.size() * row + (parts ? 2 : here > 0 ? 1 : 0) * line);
	}

	private static void row(Ui ui, Map<String, Boolean> visible, Desk desk, Thing one, float x, float y, float w, float h) {
		boolean shown = one.entries().stream().anyMatch(entry -> Seen.isShown(visible, entry, null));
		if (ui.hit(one.entries().getFirst(), x, y, w, h)) desk.visible(Seen.change(visible, one.entries(), null, !shown));
		if (ui.hovered) ui.rect(x, y, w, h, GRAY_200, RADIUS);
		ui.tip(say(shown ? "hide.do" : "hide.undo"));
		float left = x + ui.p(10), size = ui.p(28);
		if (one.picture() != null) {
			ui.block(one.picture(), left, y + (h - size) / 2, size);
			left += size + ui.p(10);
		}
		String hidden = shown ? "" : say("hide.hidden");
		float right = x + w - ui.p(34);
		ui.text(Font.REGULAR, left, y + h / 2, shown ? TEXT : DETAIL, ui.fit(Font.REGULAR, one.name(), right - left - (shown ? 0 : ui.width(Font.SMALL, hidden) + ui.p(8))));
		ui.textRight(Font.SMALL, right, y + h / 2, DETAIL, hidden);
		ui.smallSign(shown ? Sign.EYE : Sign.EYE_OFF, x + w - ui.p(16), y + h / 2, shown ? DETAIL : BLUE_1000);
	}
}
