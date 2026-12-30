package teseract.editor.windows;

import static teseract.editor.Say.say;
import static teseract.editor.ui.Theme.*;

import java.util.List;
import org.jspecify.annotations.Nullable;
import teseract.core.Core;
import teseract.editor.CoreTools;
import teseract.editor.EditorWindow;
import teseract.editor.Say;
import teseract.editor.Studio;
import teseract.editor.model.Bin;
import teseract.editor.ui.Ui;
import teseract.editor.ui.Ui.Font;
import teseract.link.Facts;
import teseract.link.ToGame;

/** What was deleted, and the way back. Only here something goes for good, and only after a question. */
final class TrashWindow implements EditorWindow {
	private final Bin bin = new Bin(new CoreTools());
	private boolean open, asks, busy;
	private String said = "";
	private @Nullable Trouble trouble;

	TrashWindow() {
		Core.client().on(ToGame.LibraryChanged.class, news -> {
			if (open && news.what() == Facts.Library.TRASH) bin.refresh();
		});
	}

	@Override
	public int width() {
		return 600;
	}

	@Override
	public int height() {
		return 600;
	}

	@Override
	public void opened(@Nullable Studio studio) {
		open = true;
		asks = false;
		said = "";
		trouble = null;
		bin.refresh();
	}

	@Override
	public void linked() {
		if (open) bin.refresh();
	}

	@Override
	public void closed(@Nullable Studio studio) {
		open = false;
	}

	@Override
	public boolean escape() {
		boolean was = asks;
		asks = false;
		return was;
	}

	@Override
	public float draw(Ui ui, @Nullable Studio studio, float x, float y, float w, float h) {
		List<Bin.Item> all = bin.all();
		Form head = new Form(ui, x, y, w, 0);
		head.words(said.isEmpty() ? say("trash.what") : said);
		head.trouble(trouble);
		float foot = ui.p(asks ? 96 : 52), begin = ui.beginScroll("trash", x, head.y, w, y + h - foot - head.y), top = begin;
		if (all == null || all.isEmpty()) {
			ui.text(Font.REGULAR, x, top + ui.p(16), DETAIL, all == null ? Form.waiting() : say("trash.none"));
			top += ui.p(36);
		} else {
			for (Bin.Item one : all) {
				ui.enter(one.id().toString());
				float mid = top + ui.p(26);
				String back = say("deleted.restore"), kind = say("trash." + one.kind()) + "  ·  " + Say.ago(one.deletedAt());
				float bw = ui.buttonWidth(Font.SMALL, back), right = x + w - ui.p(12);
				ui.text(Font.REGULAR, x, mid - ui.p(10), INK, ui.fit(Font.REGULAR, one.name(), right - x - bw - ui.p(16)));
				ui.text(Font.SMALL, x, mid + ui.p(11), DETAIL, kind);
				if (ui.button("restore", right - bw, mid - ui.p(14), bw, ui.p(28), back, Ui.Look.PLAIN, !busy)) restore(one);
				top += ui.p(54);
				ui.across(x, top - ui.p(1), w - ui.p(12), GRAY_200);
				ui.leave();
			}
		}
		ui.endScroll(top);
		float needs = head.y - y + top - begin + foot;
		float fy = y + h - ui.p(32);
		if (!asks) {
			String empty = say("trash.empty");
			if (ui.button("empty", x - ui.p(12), fy, ui.buttonWidth(Font.REGULAR, empty), ui.p(32), empty, Ui.Look.QUIET, all != null && !all.isEmpty() && !busy)) asks = true;
			return needs;
		}
		ui.paragraph(Font.SMALL, x, fy - ui.p(48), w, YELLOW_1100, say("trash.sure", all == null ? 0 : all.size()));
		String yes = say("trash.sure.yes"), no = say("trash.sure.no");
		float nw = ui.buttonWidth(Font.REGULAR, no), yw = ui.buttonWidth(Font.BOLD, yes);
		// What does no harm comes first.
		if (ui.button("no", x, fy, nw, ui.p(32), no)) asks = false;
		if (ui.button("yes", x + nw + ui.p(8), fy, yw, ui.p(32), yes, Ui.Look.DANGER, true)) {
			asks = false;
			empty();
		}
		return needs;
	}

	private void restore(Bin.Item one) {
		busy = true;
		trouble = null;
		bin.restore(one.id()).whenComplete((_, failure) -> {
			busy = false;
			if (failure == null) said = say("trash.restored", one.name());
			else trouble = Trouble.of(failure);
		});
	}

	private void empty() {
		busy = true;
		trouble = null;
		bin.empty().whenComplete((done, failure) -> {
			busy = false;
			if (failure != null) trouble = Trouble.of(failure);
			else said = done.left() > 0 ? say("trash.emptied.left", Say.size(done.bytes()), done.left()) : say("trash.emptied", Say.size(done.bytes()));
		});
	}
}
