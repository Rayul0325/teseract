package teseract.editor;

import static teseract.editor.ui.Theme.*;

import imgui.ImGui;
import org.jspecify.annotations.Nullable;
import teseract.editor.ui.Ui;
import teseract.editor.ui.Ui.Font;
import teseract.editor.ui.Ui.Sign;

/** The headings of the inspector. A click folds what is below one, and that is remembered. */
final class Groups {
	private Groups() {}

	/** How high a heading is, in units. */
	static final double HIGH = 36;

	private static @Nullable String wanted;

	/** Opens this group and brings it into view as soon as it is drawn. */
	static void want(String id) {
		Editor.folds().fold(id, false);
		wanted = id;
	}

	/** True if the group is open. {@code more} stands at the right end, for what one should know also while it is folded. */
	static boolean head(Ui ui, String id, String title, String more, float x, float y, float w) {
		boolean folded = Editor.folds().isFolded(id);
		float h = ui.p(HIGH - 4), middle = y + h / 2;
		if (ui.hit("fold" + id, x - ui.p(6), y, w + ui.p(12), h)) Editor.folds().fold(id, folded = !folded);
		if (id.equals(wanted)) {
			wanted = null;
			ImGui.setScrollHereY(0);
		}
		if (ui.hovered) ui.rect(x - ui.p(6), y, w + ui.p(12), h, GRAY_100, RADIUS);
		ui.smallSign(folded ? Sign.RIGHT : Sign.DOWN, x + ui.p(6), middle, DETAIL);
		float mw = more.isEmpty() ? 0 : ui.width(Font.SMALL, more) + ui.p(8);
		ui.text(Font.BOLD, x + ui.p(20), middle, INK, ui.fit(Font.BOLD, title, w - ui.p(20) - mw));
		ui.textRight(Font.SMALL, x + w, middle, DETAIL, more);
		return !folded;
	}
}
