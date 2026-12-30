package teseract.test;

import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import teseract.core.Flat;

/** The mark in the corner as it was drawn at first. The one of today has to look the same and cost less. */
final class OldMark {
	private OldMark() {}

	static void draw(GuiGraphicsExtractor graphics, Component words, int color) {
		Font font = Minecraft.getInstance().font;
		graphics.nextStratum();
		List<FormattedCharSequence> text = font.split(Flat.words(words), Math.max(80, Math.min(240, graphics.guiWidth() / 2)));
		int width = 0, left = 20;
		for (FormattedCharSequence line : text) width = Math.max(width, font.width(line));
		int height = text.size() * 10 + 8;
		round(graphics, 5, 5, left + width + 6, 5 + height, 3, 0xD81B1B1B);
		round(graphics, 10, 11, 15, 16, 2.5, color);
		int line = 10;
		for (FormattedCharSequence part : text) {
			graphics.text(font, part, left, line, Flat.INK, false);
			line += 10;
		}
	}

	private static void round(GuiGraphicsExtractor graphics, int x0, int y0, int x1, int y1, double radius, int color) {
		int each = Math.max(1, Minecraft.getInstance().getWindow().getGuiScale()), left = x0 * each, top = y0 * each, right = x1 * each, bottom = y1 * each;
		int r = (int) Math.min(Math.round(radius * each), Math.min(right - left, bottom - top) / 2);
		graphics.pose().pushMatrix();
		graphics.pose().scale(1F / each);
		graphics.fill(left, top + r, right, bottom - r, color);
		for (int row = 0; row < r; row++) {
			double up = r - row - 0.5, in = r - Math.sqrt((double) r * r - up * up);
			int whole = (int) Math.ceil(in), edge = Math.round((color >>> 24) * (float) (whole - in)) << 24 | color & 0xFFFFFF;
			for (int y : new int[] {top + row, bottom - row - 1}) {
				graphics.fill(left + whole, y, right - whole, y + 1, color);
				if (whole == 0 || edge >>> 24 == 0) continue;
				graphics.fill(left + whole - 1, y, left + whole, y + 1, edge);
				graphics.fill(right - whole, y, right - whole + 1, y + 1, edge);
			}
		}
		graphics.pose().popMatrix();
	}
}
