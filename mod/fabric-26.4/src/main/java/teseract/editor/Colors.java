package teseract.editor;

import static teseract.editor.Say.say;
import static teseract.editor.ui.Theme.*;

import org.jspecify.annotations.Nullable;
import teseract.editor.model.Tint;
import teseract.editor.ui.Ui;
import teseract.editor.ui.Ui.Font;
import teseract.editor.ui.Ui.Phase;

/** A button that shows a color, and the window for another one: colors that are ready, one square and one strip to pick from, and the number as other programs write it. */
final class Colors {
	/** {@code rgb} is what somebody picks. Until it is done it is only shown. */
	record Picked(int rgb, Phase phase) {}

	/** What the window shows. A gray has no hue and black has no strength, but whoever comes back from there wants the ones from before. */
	private @Nullable Tint tint;
	/** What is held in the square or the strip, or nothing. */
	private String held = "";

	/** {@code several}: this is only the first of several colors. */
	@Nullable Picked draw(Ui ui, String id, float x, float y, float w, int rgb, boolean several) {
		int h = ui.p(CONTROL);
		if (ui.button(id, x, y, w, h, "")) {
			tint = null;
			held = "";
			ui.open(id + "pick", x, y + h + ui.p(2));
		}
		float size = ui.p(18);
		swatch(ui, x + ui.p(7), y + (h - size) / 2, size, rgb);
		ui.text(Font.REGULAR, x + ui.p(33), y + h / 2F, TEXT, ui.fit(Font.REGULAR, several ? say("several") : Tint.show(rgb), w - ui.p(40)));
		return pick(ui, id, rgb);
	}

	private static void swatch(Ui ui, float x, float y, float size, int rgb) {
		ui.rect(x, y, size, size, rgb(rgb), 4);
		ui.frame(x, y, size, size, GRAY_500, 4);
	}

	private @Nullable Picked pick(Ui ui, String id, int rgb) {
		float pad = ui.p(12), wide = ui.p(232), square = ui.p(130), strip = ui.p(16), each = ui.p(22);
		float w = wide + 2 * pad, h = 2 * pad + each + ui.p(12) + square + ui.p(12) + strip + ui.p(12) + ui.p(CONTROL);
		if (!ui.beginPopup(id + "pick", w, h)) return null;
		if (tint == null || tint.rgb() != rgb) tint = keep(Tint.of(rgb), tint);
		Tint now = tint;
		Picked picked = null;
		float x = ui.popupX() + pad, y = ui.popupY() + pad, gap = (wide - Tint.READY.length * each) / (Tint.READY.length - 1);
		for (int i = 0; i < Tint.READY.length; i++) {
			float sx = Math.round(x + i * (each + gap));
			int one = Tint.READY[i];
			if (ui.hit("ready" + i, sx, y, each, each)) picked = new Picked(one, Phase.DONE);
			boolean over = ui.hovered;
			ui.tip(i == 0 ? say("color.green") : i == 1 ? say("color.blue") : Tint.show(one));
			swatch(ui, sx, y, each, one);
			if (one == rgb || over) ui.ring(sx, y, each, each, one == rgb ? BLUE_900 : GRAY_800, 4);
		}
		y += each + ui.p(12);

		int hue = rgb(new Tint(now.hue(), 1, 1).rgb()), clear = alpha(WHITE, 0), dark = rgb(0);
		ui.hit("square", x, y, wide, square);
		if (ui.hovered || ui.held) ui.pointer(Ui.Pointer.CROSS);
		ui.list().addRectFilledMultiColor(x, y, x + wide, y + square, WHITE, hue, hue, WHITE);
		ui.list().addRectFilledMultiColor(x, y, x + wide, y + square, alpha(dark, 0), alpha(dark, 0), dark, dark);
		float cx = x + (float) now.strong() * wide, cy = y + (float) (1 - now.bright()) * square;
		ui.list().addCircle(cx, cy, ui.p(6), dark, 0, ui.p(3));
		ui.list().addCircle(cx, cy, ui.p(6), WHITE, 0, ui.p(1.5));
		Picked at = hold(ui, "square", new Tint(now.hue(), Math.clamp((ui.mouseX() - x) / wide, 0, 1), 1 - Math.clamp((ui.mouseY() - y) / square, 0, 1)));
		if (at != null) picked = at;
		y += square + ui.p(12);

		ui.hit("strip", x, y, wide, strip);
		if (ui.hovered || ui.held) ui.pointer(Ui.Pointer.SIDEWAYS);
		for (int i = 0; i < 6; i++) {
			int from = rgb(new Tint(i * 60, 1, 1).rgb()), to = rgb(new Tint((i + 1) * 60 % 360, 1, 1).rgb());
			ui.list().addRectFilledMultiColor(x + i * wide / 6, y, x + (i + 1) * wide / 6, y + strip, from, to, to, from);
		}
		float hx = x + (float) (now.hue() / 360) * wide;
		ui.rect(hx - ui.p(3), y - ui.p(2), ui.p(6), strip + ui.p(4), dark, 2);
		ui.rect(hx - ui.p(2), y - ui.p(1), ui.p(4), strip + ui.p(2), WHITE, 2);
		at = hold(ui, "strip", new Tint(Math.clamp((ui.mouseX() - x) / wide, 0, 0.9999) * 360, now.strong(), now.bright()));
		if (at != null) picked = at;
		y += strip + ui.p(12);

		String typed = ui.name("number", x, y, wide, ui.p(CONTROL), Tint.show(rgb));
		ui.tip(say("color.number.tip"));
		if (typed != null && Tint.read(typed) >= 0) picked = new Picked(Tint.read(typed), Phase.DONE);
		ui.endPopup();
		return picked;
	}

	/** Right after the hit: what the mouse holds there, what it has let go of, or null. */
	private @Nullable Picked hold(Ui ui, String what, Tint there) {
		if (ui.grabbed()) {
			held = what;
			tint = there;
			return new Picked(there.rgb(), Phase.DRAGS);
		}
		if (!held.equals(what)) return null;
		held = "";
		if (tint == null || ui.isDropped()) {
			tint = null;
			return new Picked(0, Phase.DROPPED);
		}
		return new Picked(tint.rgb(), Phase.DONE);
	}

	private static Tint keep(Tint now, @Nullable Tint before) {
		if (before == null) return now;
		return new Tint(now.strong() == 0 || now.bright() == 0 ? before.hue() : now.hue(), now.bright() == 0 ? before.strong() : now.strong(), now.bright());
	}
}
