package teseract.editor;

import static teseract.editor.Say.say;
import static teseract.editor.ui.Theme.*;

import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import teseract.core.Core;
import teseract.core.Corner;
import teseract.editor.model.Desk;
import teseract.editor.model.Scene;
import teseract.editor.model.Shelf;
import teseract.editor.ui.Ui;
import teseract.editor.ui.Ui.Font;
import teseract.editor.ui.Ui.Look;

/** One line, always in the same place, that says who works on the scene and offers the way to change it, once an AI has been there. What went wrong is said here, too, and nothing lies over the picture for it. */
final class TurnBar {
	/** So long may a break last before it is worth a word. */
	private static final long PATIENCE = 1_200_000_000L;

	private long linkedAt = System.nanoTime();

	void draw(Ui ui, Studio studio, EditorScreen screen, Layout.Box box, boolean compact) {
		Scene scene = studio.scene();
		Desk desk = studio.desk();
		String ai = scene == null ? null : Say.ai(scene.turn());
		// Nobody who works alone needs to hear that. Handing over is in the menu then.
		boolean mine = scene != null && Say.isMine(scene.turn()) && studio.isShared();
		// Orange is an AI. The place says it, and only the words are bright.
		int back = ai != null ? mix(GRAY_75, ORANGE_200, 0.6F) : mine || compact ? GRAY_75 : GRAY_50, ink = ai != null ? ORANGE_1100 : mine ? INK : DETAIL, quiet = ai != null ? TEXT : DETAIL;
		ui.panel("turn", box.x(), box.y(), box.w(), box.h(), back);
		ui.rect(box.x(), box.y(), box.w(), Math.max(1, ui.p(ai != null ? 2 : 1)), ai != null ? ORANGE_800 : GRAY_25, 0);
		float middle = box.y() + box.h() / 2F, x = box.x() + ui.p(16), right = box.right() - ui.p(16), h = Math.min(ui.p(CONTROL), box.h() - ui.p(8));
		if (compact) {
			x = tabs(ui, studio, box) + ui.p(16);
		}
		if (ai != null || mine) {
			String label = say(ai != null ? "turn.take_back" : "turn.give");
			float w = ui.buttonWidth(Font.BOLD, label);
			if (ui.button("turn", right - w, middle - h / 2, w, h, label, ai != null ? Look.LIGHT : Look.QUIET, true) && desk != null) {
				if (ai != null) desk.take();
				else desk.release();
			}
			ui.tip(say(ai != null ? "turn.take_back.tip" : "turn.give.tip"));
			right -= w + ui.p(8);
		}
		if (compact) right = screen.compactButtons(ui, x + ui.p(48), right, middle, h);
		right -= ui.p(8);
		if (studio.rows().isAlone()) right = some(ui, studio, x + ui.p(compact ? 90 : 160), right, middle, Math.min(ui.p(26), box.h() - ui.p(4)));
		String who = scene == null || !studio.isShared() ? "" : ai != null ? say("turn.ai", ai) : say(mine ? "turn.me" : "turn.nobody");
		who = ui.fit(Font.BOLD, who, Math.max(ui.p(40), right - x));
		if (ai != null || mine) {
			ui.list().addCircleFilled(x + ui.p(4), middle, ui.p(4), ai != null ? ORANGE_1000 : BLUE_900);
			x += ui.p(16);
		}
		ui.text(ai != null || mine ? Font.BOLD : compact ? Font.REGULAR : Font.SMALL, x, middle, ink, who);
		if (!who.isEmpty()) x += ui.width(Font.BOLD, who) + ui.p(16);
		if (right - x > ui.p(60)) detail(ui, studio, x, right, middle, ai != null, quiet);
		ui.endPanel();
	}

	/** Right below the picture, because it is about the picture: only some rows are shown, and the video will look different. One click ends it. Gives where it begins. */
	private float some(Ui ui, Studio studio, float least, float right, float middle, float h) {
		String all = say("row.only.all"), text = say("row.only.on") + " " + say("row.only.on.hint");
		float w = ui.buttonWidth(Font.BOLD, all), tw = ui.width(Font.SMALL, text) + ui.p(10);
		if (ui.button("allrows", right - w, middle - h / 2, w, h, all, Look.LIGHT, true)) studio.showAllRows();
		ui.tip(text);
		right -= w;
		// Without room for the words the button alone says enough, and its tip the rest.
		if (right - tw < least) return right - ui.p(12);
		ui.text(Font.SMALL, right - tw, middle, YELLOW_1100, text);
		return right - tw - ui.p(12);
	}

	/** What is worth knowing now: a break, something that went wrong, something that was just done, or how the turn works. */
	private void detail(Ui ui, Studio studio, float x, float right, float middle, boolean onOrange, int quiet) {
		boolean linked = Core.client().isConnected();
		if (linked) linkedAt = System.nanoTime();
		Studio.Note note = studio.note();
		String gone = studio.deleted().text();
		Corner.Line corner = Corner.newest();
		String text, hint = "";
		boolean problem = false;
		if (!linked && System.nanoTime() - linkedAt > PATIENCE) {
			boolean stuck = corner != null && corner.hint() != null;
			text = stuck ? corner.text().getString() : say("link.lost");
			hint = stuck ? corner.hint().getString() : say("link.lost.hint");
			problem = true;
		} else if (note != null) {
			text = note.text();
			hint = note.hint();
			problem = note.problem();
		} else if (gone != null) {
			text = gone;
			String undo = say("deleted.restore");
			float w = ui.buttonWidth(Font.SMALL, undo);
			text = ui.fit(Font.SMALL, text, right - x - w - ui.p(8));
			ui.text(Font.SMALL, x, middle, quiet, text);
			if (ui.button("restore", x + ui.width(Font.SMALL, text) + ui.p(8), middle - ui.p(13), w, ui.p(26), undo)) studio.deleted().restore(studio::failed);
			return;
		} else if (corner != null) {
			text = corner.text().getString();
			if (corner.hint() != null) hint = corner.hint().getString();
			problem = corner.hint() != null;
		} else {
			// What one sees by flying is nowhere yet, and in other programs it would be.
			boolean flies = !onOrange && studio.view() == Studio.View.FREE;
			text = flies ? say("view.free.unsaved", Say.key(teseract.editor.model.Keys.Action.CAMERA)) : say("turn.ai.hint");
			// Half a sentence helps nobody.
			if (!flies && !onOrange || ui.width(Font.SMALL, text) > right - x) return;
		}
		String all = hint.isEmpty() ? text : text + "  " + hint, shown = ui.fit(Font.SMALL, all, right - x);
		int color = problem ? YELLOW_1100 : quiet;
		if (ui.hit("detail", x, middle - ui.p(12), Math.min(right - x, ui.width(Font.SMALL, shown)), ui.p(24)) && note != null) studio.forgetNote();
		if (!shown.equals(all)) ui.tip(all);
		String first = ui.fit(Font.SMALL, text, right - x);
		ui.text(Font.SMALL, x, middle, color, first);
		if (first.equals(text) && shown.length() > text.length()) ui.text(Font.SMALL, x + ui.width(Font.SMALL, text), middle, quiet, shown.substring(text.length()));
	}

	/** The compact layout has the scenes as a row of tabs, or as a list that opens where there is no room for that. Gives where it ends. */
	private float tabs(Ui ui, Studio studio, Layout.Box box) {
		List<Shelf.Card> all = studio.shelf().scenes();
		if (all == null || all.isEmpty()) return box.x();
		float need = 0, y = box.y() + Math.max(1, ui.p(1)), h = box.h() - Math.max(1, ui.p(1)), x = box.x(), middle = box.y() + box.h() / 2F;
		for (Shelf.Card one : all) need += tab(ui, studio, one) + 1;
		if (need > box.w() * (ui.width() < ui.p(1500) ? 0.2F : 0.36F)) {
			Shelf.Card open = all.stream().filter(one -> one.id().equals(studio.open())).findFirst().orElse(all.getFirst());
			String name = ui.fit(Font.BOLD, open.name(), Math.min(ui.p(180), box.w() * 0.12F));
			float w = ui.width(Font.BOLD, name) + ui.p(48);
			if (ui.hit("scenes", x, y, w, h)) ui.open("scenelist", x, y - ui.p(4));
			ui.rect(x, y, w, h, ui.hovered ? GRAY_100 : GRAY_50, 0);
			ui.text(Font.BOLD, x + ui.p(16), middle, INK, name);
			ui.smallSign(Ui.Sign.DOWN, x + w - ui.p(18), middle, DETAIL);
			float mw = ui.p(300);
			if (ui.beginPopup("scenelist", mw, ui.menuHeight(all.size()))) {
				for (int i = 0; i < all.size(); i++) if (ui.item(i, mw, all.get(i).name(), by(studio, all.get(i)), true)) studio.open(all.get(i).id());
				ui.endPopup();
			}
			return x + w;
		}
		UUID go = null;
		for (Shelf.Card one : all) {
			boolean open = one.id().equals(studio.open());
			float w = tab(ui, studio, one);
			if (ui.hit("tab" + one.id(), x, y, w, h)) go = one.id();
			ui.rect(x, y, w + 1, h, GRAY_200, 0);
			ui.rect(x, y, w, h, open ? GRAY_50 : ui.hovered ? GRAY_75 : GRAY_25, 0);
			ui.text(open ? Font.BOLD : Font.REGULAR, x + ui.p(16), middle, open ? INK : GRAY_700, one.name());
			String by = by(studio, one);
			ui.textRight(Font.SMALL, x + w - ui.p(16), middle, Say.isMine(one.turn()) ? BLUE_1000 : ORANGE_1000, by);
			x += w + 1;
		}
		if (go != null) studio.open(go);
		return x;
	}

	private static String by(Studio studio, Shelf.Card card) {
		String ai = Say.ai(card.turn());
		return ai != null ? ai : Say.isMine(card.turn()) && !(card.id().equals(studio.open()) && !studio.isShared()) ? say("me") : "";
	}

	private static float tab(Ui ui, Studio studio, Shelf.Card card) {
		boolean open = card.id().equals(studio.open());
		String by = by(studio, card);
		return Math.round(ui.p(32) + ui.width(open ? Font.BOLD : Font.REGULAR, card.name()) + (by.isEmpty() ? 0 : ui.width(Font.SMALL, by) + ui.p(8)));
	}

	/** For tests: whose turn it is, in the words of the bar, also while the bar keeps quiet about it. */
	static @Nullable String says(Studio studio) {
		Scene scene = studio.scene();
		if (scene == null) return null;
		String ai = Say.ai(scene.turn());
		return ai != null ? say("turn.ai", ai) : say(Say.isMine(scene.turn()) ? "turn.me" : "turn.nobody");
	}
}
