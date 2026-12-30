package teseract.editor;

import static teseract.editor.ui.Theme.*;

import java.util.function.Consumer;
import teseract.editor.ui.Ui;
import teseract.editor.ui.Ui.Font;
import teseract.editor.ui.Ui.Look;

/** Something the user has to answer before anything else. It can come at any moment, so a click or a key that was meant for something else never answers it with yes. */
final class Question {
	private static final long MOMENT = 700_000_000L;

	private final String title, text, yes, no;
	private final Consumer<Boolean> then;
	private final long since = System.nanoTime();
	private int drawn;

	Question(String title, String text, String yes, String no, Consumer<Boolean> then) {
		this.title = title;
		this.text = text;
		this.yes = yes;
		this.no = no;
		this.then = then;
	}

	void answer(boolean yes) {
		then.accept(yes);
	}

	void draw(Ui ui) {
		// A window that was clicked before would lie over it.
		if (drawn++ < 2) ui.nextToFront();
		ui.panelAbove("question", 0, 0, ui.width(), ui.height(), alpha(GRAY_25, 150));
		ui.hitBelow("nothing", 0, 0, ui.width(), ui.height());
		float w = Math.min(ui.p(460), ui.width() - ui.p(48)), pad = ui.p(24), inner = w - 2 * pad;
		float h = ui.p(56) + ui.lines(Font.REGULAR, text, inner).size() * (ui.line(Font.REGULAR) + ui.p(4)) + ui.p(20) + ui.p(32) + pad;
		float x = Math.round((ui.width() - w) / 2), y = Math.round((ui.height() - h) / 2);
		ui.shadow(x, y, w, h, 10);
		ui.rect(x, y, w, h, GRAY_75, 10);
		ui.frame(x, y, w, h, GRAY_200, 10);
		ui.text(Font.TITLE, x + pad, y + ui.p(32), INK, ui.fit(Font.TITLE, title, inner));
		float below = ui.paragraph(Font.REGULAR, x + pad, y + ui.p(56), inner, TEXT, text) + ui.p(20);
		float yw = ui.buttonWidth(Font.BOLD, yes), nw = ui.buttonWidth(Font.REGULAR, no);
		ui.enter("ask");
		boolean said = ui.button("yes", x + w - pad - yw, below, yw, ui.p(32), yes, Look.PRIMARY, System.nanoTime() - since > MOMENT), not = ui.button("no", x + w - pad - yw - ui.p(8) - nw, below, nw, ui.p(32), no);
		ui.leave();
		ui.endPanel();
		if (said || not) answer(said);
	}
}
