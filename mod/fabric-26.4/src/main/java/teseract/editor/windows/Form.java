package teseract.editor.windows;

import static teseract.editor.Say.say;
import static teseract.editor.ui.Theme.*;

import org.jspecify.annotations.Nullable;
import teseract.editor.ui.Ui;
import teseract.editor.ui.Ui.Font;

/** Rows with a name on the left and something to change on the right, one below the other. */
final class Form {
	final Ui ui;
	final float x, w;
	/** Where the next row begins. */
	float y;
	private final float names;

	/** {@code names} is the room for the names, in units. */
	Form(Ui ui, float x, float y, float w, double names) {
		this.ui = ui;
		this.x = x;
		this.y = y;
		this.w = w;
		this.names = ui.p(names);
	}

	float right() {
		return x + w;
	}

	/** Where the right side begins. */
	float field() {
		return x + names;
	}

	float middle() {
		return y + ui.p(CONTROL) / 2F;
	}

	void name(String text) {
		ui.text(Font.REGULAR, x, middle(), DETAIL, ui.fit(Font.REGULAR, text, names - ui.p(8)));
	}

	/** What stands where nothing is known yet: that it comes, or that there is no core that could tell. */
	static String waiting() {
		return say(teseract.core.Core.client().isConnected() ? "loading" : "waiting.core");
	}

	void next() {
		y += ui.p(40);
	}

	void title(String text) {
		ui.text(Font.BOLD, x, y + ui.p(10), INK, text);
		y += ui.p(30);
	}

	void line() {
		ui.across(x, y + ui.p(8), w, GRAY_200);
		y += ui.p(28);
	}

	void words(String text) {
		if (!text.isEmpty()) y = ui.paragraph(Font.SMALL, x, y, w, DETAIL, text) + ui.p(8);
	}

	/** What a switch means, right below its name. */
	void below(String text) {
		if (!text.isEmpty()) y = ui.paragraph(Font.SMALL, x + ui.p(38), y - ui.p(6), w - ui.p(38), DETAIL, text) + ui.p(12);
	}

	/** What went wrong, and what to do about it. */
	void trouble(@Nullable Trouble what) {
		if (what == null) return;
		y = ui.paragraph(Font.SMALL, x, y, w, YELLOW_1100, what.message());
		if (!what.hint().isEmpty()) y = ui.paragraph(Font.SMALL, x, y, w, DETAIL, what.hint());
		y += ui.p(8);
	}

	/** On or off, with its name behind it. True when it was changed. */
	boolean toggle(String id, float tx, String text, boolean on) {
		boolean used = ui.toggle(id, tx, middle(), on);
		ui.text(Font.REGULAR, tx + ui.p(38), middle(), TEXT, text);
		return used;
	}

	/** The end of a path says more than its beginning. */
	static String path(Ui ui, Font font, String path, float most) {
		if (ui.width(font, path) <= most) return path;
		int low = 0, high = path.length();
		while (low < high) {
			int mid = (low + high) / 2;
			if (ui.width(font, "…" + path.substring(mid)) <= most) high = mid;
			else low = mid + 1;
		}
		return "…" + path.substring(low);
	}

	static String size(long bytes) {
		return teseract.editor.Say.size(bytes);
	}

	static String percent(double part) {
		return say("percent", (int) Math.floor(part * 100 + 1e-9));
	}
}
