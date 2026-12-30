package teseract.editor;

import static teseract.editor.Say.say;
import static teseract.editor.ui.Theme.*;

import imgui.ImGui;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import teseract.editor.model.Scene;
import teseract.editor.model.Shelf;
import teseract.editor.ui.Ui;
import teseract.editor.ui.Ui.Font;
import teseract.editor.ui.Ui.Look;
import teseract.link.Facts;
import teseract.replay.Viewer;

/** The left side: the scenes of the recording with who works on each, and the players in it. */
final class ScenePanel {
	private static final double CARD = 72, PLAYER = 32;

	private @Nullable UUID menu, shown;
	private long askedPlayers;
	private List<Viewer.Watched> players = List.of();

	void draw(Ui ui, Studio studio, Layout.Box box) {
		ui.panel("scenes", box.x(), box.y(), box.w(), box.h(), GRAY_50);
		players(studio);
		float head = ui.p(48), list = players.isEmpty() ? 0 : Math.min(ui.p(44) + players.size() * ui.p(PLAYER), Math.max(ui.p(44 + PLAYER * 2), box.h() * 0.4F));
		list = Math.min(list, ui.p(44) + players.size() * ui.p(PLAYER) + ui.p(8));
		// The scenes come first. Where there is not even room for one and a half of them, the players wait.
		if (box.h() - list < head + ui.p(CARD * 1.5)) list = 0;
		scenes(ui, studio, box.x(), box.y(), box.w(), box.h() - list, head);
		if (list > 0) people(ui, studio, box.x(), box.bottom() - list, box.w(), list);
		ui.endPanel();
	}

	// ---- scenes

	private void scenes(Ui ui, Studio studio, float x, float y, float w, float h, float head) {
		ui.text(Font.BOLD, x + ui.p(16), y + ui.p(24), INK, say("scenes"));
		String label = say("scene.new");
		float bw = ui.signedWidth(Font.SMALL, label);
		if (ui.button("new", x + w - ui.p(12) - bw, y + ui.p(10), bw, ui.p(28), Ui.Sign.ADD, label, Look.PLAIN, true)) studio.newScene();
		ui.tip(say("scene.new.tip"));
		List<Shelf.Card> all = studio.shelf().scenes();
		if (all == null) {
			ui.text(Font.SMALL, x + ui.p(16), y + head + ui.p(16), DETAIL, say("loading"));
			return;
		}
		float top = ui.beginScroll("list", x, y + head, w, h - head);
		for (Shelf.Card one : all) {
			if (one.id().equals(studio.open()) && !one.id().equals(shown)) {
				// A scene that was just made or opened comes into view.
				shown = one.id();
				ImGui.setCursorScreenPos(x, top);
				ImGui.dummy(1, ui.p(CARD));
				if (!ImGui.isItemVisible() || top + ui.p(CARD) > y + h || top < y + head) ImGui.setScrollHereY(0.5F);
			}
			card(ui, studio, one, x, top, w);
			top += ui.p(CARD);
		}
		Shelf.Card about = all.stream().filter(one -> one.id().equals(menu)).findFirst().orElse(null);
		if (about != null) {
			float mw = ui.p(200);
			if (ui.beginPopup("scenemenu", mw, ui.menuHeight(3))) {
				if (ui.item(0, mw, say("scene.rename"), "", true)) ui.type("scene" + about.id(), about.name());
				if (ui.item(1, mw, say("scene.copy"), "", true)) studio.copyScene(about);
				if (ui.item(2, mw, say("scene.delete"), "", true)) studio.deleteScene(about);
				ui.endPopup();
			}
		}
		ui.endScroll(top);
	}

	private void card(Ui ui, Studio studio, Shelf.Card card, float x, float y, float w) {
		boolean open = card.id().equals(studio.open());
		Scene all = open && studio.scene() != null ? studio.scene() : studio.shelf().details(card.id());
		Facts.Turn turn = open && all != null ? all.turn() : card.turn();
		float h = ui.p(CARD - 4), cx = x + ui.p(4), cw = w - ui.p(8);
		String field = "scene" + card.id();
		if (ui.hitBelow("card" + card.id(), cx, y, cw, h)) studio.open(card.id());
		boolean over = ui.hovered;
		if (all != null && all.seconds() == 0) ui.tip(Say.lengthTip(all));
		if (over && ImGui.isMouseDoubleClicked(0)) ui.type(field, card.name());
		if (over && ImGui.isMouseClicked(1)) {
			menu = card.id();
			ui.open("scenemenu", ui.mouseX(), ui.mouseY());
		}
		float lit = ui.way("lit" + card.id(), over);
		if (open || lit > 0) ui.rect(cx, y, cw, h, open ? GRAY_200 : mix(GRAY_50, GRAY_100, lit), RADIUS);
		if (open) ui.rect(cx, y + ui.p(10), ui.p(3), h - ui.p(20), BLUE_900, 1.5);
		float pw = ui.p(w < ui.p(260) ? 80 : Studio.THUMB), ph = Math.round(pw * 9 / 16), py = y + Math.round((h - ph) / 2);
		studio.drawPicture(ui, card.id(), x + ui.p(16), py, pw, ph, 4);
		float tx = x + ui.p(28) + pw, right = x + w - ui.p(16), up = y + h / 2 - ui.p(12), down = y + h / 2 + ui.p(11);
		String typed = ui.typed(field, tx - ui.p(8), up - ui.p(13), right - tx + ui.p(16), ui.p(26), Font.REGULAR);
		if (typed != null && !typed.isBlank() && !typed.strip().equals(card.name())) studio.renameScene(card.id(), typed.strip());
		if (!ui.isTyping(field)) {
			String length = Say.length(all);
			// That there is none yet is in the tip as well. The name matters more.
			if (all != null && all.seconds() == 0 && tx + ui.width(open ? Font.BOLD : Font.REGULAR, all.name()) + ui.width(Font.SMALL, length) + ui.p(6) > right) length = "";
			boolean dots = over || card.id().equals(menu) && ui.hasPopup();
			float lw = dots ? ui.p(22) : ui.width(Font.SMALL, length);
			String name = open && all != null ? all.name() : card.name();
			ui.text(open ? Font.BOLD : Font.REGULAR, tx, up, open ? INK : TEXT, ui.fit(open ? Font.BOLD : Font.REGULAR, name, right - tx - lw - ui.p(6)));
			if (dots) {
				if (ui.button("more" + card.id(), right - ui.p(20), up - ui.p(12), ui.p(24), ui.p(24), Ui.Sign.MORE, Look.QUIET, true)) {
					menu = card.id();
					ui.open("scenemenu", right - ui.p(20), up + ui.p(14));
				}
			} else {
				ui.textRight(Font.SMALL, right, up, DETAIL, length);
			}
		}
		int color = Say.ai(turn) != null ? ORANGE_1100 : Say.saysMine(turn, all) ? BLUE_1100 : DETAIL;
		String state = Say.state(turn, all), ai = Say.ai(turn);
		// Where there is little room its name is enough. The color says the rest.
		if (ai != null && ui.width(Font.SMALL, state) > right - tx) state = ai;
		ui.text(Font.SMALL, tx, down, color, ui.fit(Font.SMALL, state, right - tx));
	}

	// ---- players

	/** Who is there changes slowly, and looking costs a little. */
	private void players(Studio studio) {
		if (studio.replay() == null || System.nanoTime() - askedPlayers < 250_000_000L) return;
		askedPlayers = System.nanoTime();
		players = studio.replay().viewer().players();
	}

	private void people(Ui ui, Studio studio, float x, float y, float w, float h) {
		ui.across(x + ui.p(16), y, w - ui.p(32), GRAY_200);
		ui.text(Font.BOLD, x + ui.p(16), y + ui.p(24), INK, say("players"));
		float top = ui.beginScroll("people", x, y + ui.p(42), w, h - ui.p(42));
		UUID eyes = studio.view() == Studio.View.EYES && studio.replay() != null ? studio.replay().viewer().through() : null;
		for (Viewer.Watched one : players) {
			float mid = top + ui.p(PLAYER) / 2F, right = x + w - ui.p(16);
			boolean there = one.place() != null;
			ui.enter(one.id().toString());
			String see = say("player.eyes"), go = say("player.go");
			float sw = ui.buttonWidth(Font.SMALL, see) - ui.p(6), gw = ui.buttonWidth(Font.SMALL, go) - ui.p(6);
			boolean through = one.id().equals(eyes);
			if (ui.button("eyes", right - sw, mid - ui.p(12), sw, ui.p(24), see, through ? Look.PICKED : Look.QUIET, there)) {
				if (through) studio.seeScene();
				else studio.seeThrough(one.id());
			}
			ui.tip(say(there ? "player.eyes.tip" : "player.away"));
			if (ui.button("go", right - sw - gw - ui.p(4), mid - ui.p(12), gw, ui.p(24), go, Look.QUIET, there)) studio.visit(one.id());
			ui.tip(say(there ? "player.go.tip" : "player.away"));
			ui.leave();
			float room = right - sw - gw - ui.p(12) - x - ui.p(16);
			ui.text(Font.REGULAR, x + ui.p(16), mid, there ? TEXT : GRAY_500, ui.fit(Font.REGULAR, one.name(), room));
			top += ui.p(PLAYER);
		}
		ui.endScroll(top);
	}
}
