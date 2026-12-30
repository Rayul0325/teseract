package teseract.editor;

import static teseract.editor.Say.say;
import static teseract.editor.ui.Theme.*;

import java.util.List;
import java.util.Map;
import net.minecraft.client.input.KeyEvent;
import org.jspecify.annotations.Nullable;
import teseract.editor.ui.Ui;
import teseract.editor.ui.Ui.Font;

/** The window that lies over a screen, if there is one. */
final class OpenWindow {
	private @Nullable String id;
	private @Nullable Studio studio;

	@Nullable String id() {
		return id;
	}

	/** A window that was just opened begins at the top, wherever it was left the last time. */
	private boolean fresh;

	private @Nullable EditorWindow window() {
		return id == null ? null : EditorWindows.all().get(id);
	}

	boolean isOpen() {
		return window() != null;
	}

	void open(String id, @Nullable Studio studio) {
		close();
		this.id = id;
		this.studio = studio;
		fresh = true;
		needs = -1;
		place = Float.NaN;
		EditorWindow window = window();
		if (window != null) window.opened(studio);
	}

	void close() {
		EditorWindow window = window();
		id = null;
		if (window != null) window.closed(studio);
	}

	/** The names of those that make sense here, in their order. */
	static List<String> names(boolean hasScene) {
		return EditorWindows.all().entrySet().stream().filter(one -> hasScene || !one.getValue().isAboutScene()).map(Map.Entry::getKey).toList();
	}

	void draw(Ui ui) {
		EditorWindow window = window();
		if (window == null) return;
		if (screen != ui.height()) {
			place = Float.NaN;
			needs = -1;
		}
		screen = ui.height();
		// How high it has to be is only known once it was drawn. That time nobody sees it.
		boolean known = needs >= 0;
		if (!known) shown = System.nanoTime();
		float seen = known ? ui.since(shown) : 0;
		ui.panelAbove("window", 0, 0, ui.width(), ui.height(), alpha(GRAY_25, Math.round(165 * seen)));
		ui.hitBelow("nothing", 0, 0, ui.width(), ui.height());
		float head = ui.p(60), edge = ui.p(24), most = Math.min(ui.p(window.height()), ui.height() - 2 * edge);
		float w = Math.min(ui.p(window.width()), ui.width() - 2 * edge), h = known ? Math.min(most, head + needs + edge) : most, x = Math.round((ui.width() - w) / 2);
		// It stays where it is when it gets higher, as long as there is room. At first the core may still be about to say what is in it.
		if (known && (Float.isNaN(place) || System.nanoTime() - shown < SETTLES)) place = Math.round((ui.height() - h) / 2);
		float y = known ? Math.max(edge, Math.min(place, ui.height() - edge - h)) : edge;
		ui.fade(seen);
		ui.shadow(x, y, w, h, 10);
		ui.rect(x, y, w, h, GRAY_75, 10);
		ui.frame(x, y, w, h, GRAY_200, 10);
		ui.text(Font.TITLE, x + edge, y + ui.p(32), INK, say("window." + id));
		float cw = ui.p(32);
		boolean close = ui.button("close", x + w - cw - ui.p(14), y + ui.p(16), cw, cw, Ui.Sign.CLOSE, Ui.Look.QUIET, true);
		ui.tip(say("close.window"));
		ui.toTop(fresh);
		// It never gets lower while it is open: a list that gets shorter must not take the buttons away from below the mouse.
		needs = Math.max(needs, window.draw(ui, studio, x + edge, y + head, w - 2 * edge, h - head - edge));
		ui.toTop(false);
		ui.fade(1);
		fresh = false;
		ui.endPanel();
		if (close) close();
	}

	/** How high its contents are, below 0 as long as nobody knows, and where its upper edge is. */
	private float needs = -1, place = Float.NaN, screen;
	private long shown;
	private static final long SETTLES = 300_000_000L;

	/** True if the window that is open has a use for this key. While {@link #isOpen}, nobody else edits with it. */
	boolean key(KeyEvent event) {
		EditorWindow window = window();
		return window != null && window.key(event);
	}

	/** True if there was a window. */
	boolean escape() {
		EditorWindow window = window();
		if (window == null) return false;
		if (!window.escape()) close();
		return true;
	}
}
