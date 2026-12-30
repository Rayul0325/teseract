package teseract.editor;

import imgui.ImDrawList;
import teseract.editor.model.Ease;
import teseract.editor.model.Way;
import teseract.editor.ui.Theme;
import teseract.editor.ui.Ui;

/** The signs for keyframes, with the meaning they have in After Effects: a circle eases by itself, a diamond is straight, an hourglass is bent by hand, a square waits. */
final class Shapes {
	private Shapes() {}

	/** {@code r} is half its size, in pixels. An {@code edge} of 0 leaves the edge out. */
	static void key(ImDrawList d, Way way, float x, float y, float r, int fill, int edge) {
		float e = r * 0.22F;
		switch (way) {
			case SMOOTH -> {
				if (edge != 0) d.addCircleFilled(x, y, r + e, edge);
				d.addCircleFilled(x, y, r, fill);
			}
			case LINEAR -> {
				float q = r * 1.2F, o = q + e * 1.4F;
				if (edge != 0) d.addQuadFilled(x, y - o, x + o, y, x, y + o, x - o, y, edge);
				d.addQuadFilled(x, y - q, x + q, y, x, y + q, x - q, y, fill);
			}
			case HERMITE -> {
				float q = r * 0.95F;
				if (edge != 0) hourglass(d, x, y, q + e * 1.5F, 0.3F, edge);
				hourglass(d, x, y, q, 0.15F, fill);
			}
			case HOLD -> {
				// Whole pixels, or its frame would be thicker on one side.
				float q = Math.round(r * 0.85F), o = q + Math.max(1, Math.round(e));
				x = Math.round(x);
				y = Math.round(y);
				if (edge != 0) d.addRectFilled(x - o, y - o, x + o, y + o, edge);
				d.addRectFilled(x - q, y - q, x + q, y + q, fill);
			}
		}
	}

	/** How a value goes from low to high in one of the ready-made shapes, in a box of this size. */
	static void ease(ImDrawList d, Ease.Shape shape, float x, float y, float w, float h, int color, float thick) {
		float low = y + h, right = x + w;
		switch (shape) {
			case GENTLE_START -> d.addBezierCubic(x, low, x + w * 0.6F, low, x + w * 0.85F, y + h * 0.35F, right, y, color, thick);
			case GENTLE_STOP -> d.addBezierCubic(x, low, x + w * 0.15F, y + h * 0.65F, x + w * 0.4F, y, right, y, color, thick);
			case GENTLE -> d.addBezierCubic(x, low, x + w * 0.55F, low, x + w * 0.45F, y, right, y, color, thick);
			case EVEN -> d.addLine(x, low, right, y, color, thick);
			case SUDDEN -> {
				float middle = Math.round(x + w * 0.6F);
				d.addLine(x, low, middle, low, color, thick);
				d.addLine(middle, low, middle, y, color, thick);
				d.addLine(middle, y, right, y, color, thick);
			}
			case AUTO -> {
				// The same circle as that of a keyframe that eases by itself.
				d.addBezierCubic(x, low, x + w * 0.4F, low, x + w * 0.35F, y + h / 2, x + w / 2, y + h / 2, color, thick);
				d.addBezierCubic(x + w / 2, y + h / 2, x + w * 0.65F, y + h / 2, x + w * 0.6F, y, right, y, color, thick);
				d.addCircleFilled(x + w / 2, y + h / 2, thick * 1.8F, color);
			}
		}
	}

	private static void hourglass(ImDrawList d, float x, float y, float q, float waist, int color) {
		d.addTriangleFilled(x - q, y - q, x + q, y - q, x, y + q * waist, color);
		d.addTriangleFilled(x, y - q * waist, x + q, y + q, x - q, y + q, color);
	}

	/** The way between two keyframes: a line, or dashes where the value waits. */
	static void way(Ui ui, float from, float to, float y, Way way, int color, float left, float right) {
		from = Math.max(from, left);
		to = Math.min(to, right);
		float thick = ui.p(2), top = Math.round(y - thick / 2);
		if (to <= from) return;
		if (way != Way.HOLD) {
			ui.rect(from, top, to - from, thick, color, 0);
			return;
		}
		int dash = Math.max(2, ui.p(4));
		for (float x = from; x < to; x += 2 * dash) ui.rect(x, top, Math.min(dash, to - x), thick, Theme.alpha(color, 160), 0);
	}
}
