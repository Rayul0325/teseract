package teseract.editor;

import static teseract.editor.Say.say;
import static teseract.editor.ui.Theme.*;

import java.util.List;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import teseract.editor.Studio.Target;
import teseract.editor.ui.Ui;
import teseract.editor.ui.Ui.Font;

/** Whom a track should follow: from a list of those who are near, or by a click on somebody in the picture. */
final class TargetPicker {
	private TargetPicker() {}

	private static final String ID = "targets";
	private static final int ROWS = 11;

	private static @Nullable List<Target> found;
	private static @Nullable Consumer<Target> then;

	static void open(Ui ui, Studio studio, float x, float y, Consumer<Target> then) {
		found = null;
		TargetPicker.then = then;
		studio.targets(all -> found = all);
		ui.open(ID, x, y);
	}

	/** Once in every frame, after everything else. */
	static void draw(Ui ui, Studio studio) {
		float w = ui.p(320), each = ui.p(28), head = ui.p(76);
		if (!ui.beginPopup(ID, w, head + ROWS * each + ui.p(8))) return;
		float x = ui.popupX() + ui.p(6), y = ui.popupY();
		Consumer<Target> to = then;
		ui.text(Font.BOLD, x + ui.p(10), y + ui.p(20), INK, say("target.title"));
		if (ui.button("inpicture", x + ui.p(6), y + ui.p(36), w - ui.p(24), ui.p(30), say("target.in_picture"), Ui.Look.PLAIN, studio.replay() != null)) {
			studio.pick(to);
			ui.closePopup();
		}
		ui.tip(say("target.in_picture.tip"));
		List<Target> all = found;
		if (all == null || all.isEmpty()) {
			ui.paragraph(Font.SMALL, x + ui.p(10), y + head + ui.p(4), w - ui.p(32), DETAIL, say(all == null ? "target.looking" : "target.none"));
		} else {
			Target picked = null;
			float top = ui.beginScroll("all", x, y + head, w - ui.p(12), ROWS * each);
			for (Target one : all) {
				boolean used = ui.hit(one.id().toString(), x, top, w - ui.p(12), each);
				if (ui.hovered) ui.rect(x, top, w - ui.p(12), each, GRAY_200, RADIUS);
				String far = say("target.far", Math.round(one.distance()));
				ui.text(Font.REGULAR, x + ui.p(10), top + each / 2, TEXT, ui.fit(Font.REGULAR, one.name(), w - ui.p(50) - ui.width(Font.SMALL, far)));
				ui.textRight(Font.SMALL, x + w - ui.p(28), top + each / 2, DETAIL, far);
				if (used) picked = one;
				top += each;
			}
			ui.endScroll(top);
			if (picked != null) {
				ui.closePopup();
				if (to != null) to.accept(picked);
			}
		}
		ui.endPopup();
	}
}
