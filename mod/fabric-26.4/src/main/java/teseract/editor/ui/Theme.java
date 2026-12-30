package teseract.editor.ui;

import imgui.ImGuiStyle;
import imgui.flag.ImGuiCol;

/**
 * Colors and sizes: Adobe Spectrum 2, dark theme, the published default values.
 * https://github.com/adobe/spectrum-design-data (Apache-2.0)
 *
 * <p>Blue is what is picked, and the user. Orange is an AI, and nothing else. Yellow warns.
 */
public final class Theme {
	private Theme() {}

	public static final int GRAY_25 = rgb(0x111111), GRAY_50 = rgb(0x1B1B1B), GRAY_75 = rgb(0x222222), GRAY_100 = rgb(0x2C2C2C), GRAY_200 = rgb(0x323232), GRAY_300 = rgb(0x393939), GRAY_400 = rgb(0x444444),
			GRAY_500 = rgb(0x6D6D6D), GRAY_600 = rgb(0x8A8A8A), GRAY_700 = rgb(0xAFAFAF), GRAY_800 = rgb(0xDBDBDB), GRAY_900 = rgb(0xF2F2F2), WHITE = rgb(0xFFFFFF);
	/** Texts, by what they are: what one looks for first, what one reads, and what stands beside it. All three can be read on every background here, see the test. What cannot be used now is {@link #GRAY_500}. */
	public static final int INK = GRAY_900, TEXT = GRAY_800, DETAIL = GRAY_700;
	public static final int RED_700 = rgb(0xCD2E1D), RED_800 = rgb(0xDF3422), RED_1000 = rgb(0xFF6756);
	public static final int BLUE_700 = rgb(0x345BF8), BLUE_800 = rgb(0x4069FD), BLUE_900 = rgb(0x5681FF), BLUE_1000 = rgb(0x6995FE), BLUE_1100 = rgb(0x7CA9FC);
	public static final int ORANGE_200 = rgb(0x3D1500), ORANGE_300 = rgb(0x501B00), ORANGE_800 = rgb(0xC75200), ORANGE_1000 = rgb(0xF37500), ORANGE_1100 = rgb(0xFF8900);
	public static final int YELLOW_1000 = rgb(0xCB8D00), YELLOW_1100 = rgb(0xDA9F00);
	/** Colors for tracks, as {@code 0xRRGGBB}. */
	public static final int[] TRACKS = {0x188EDC, 0x0A9A80, 0x099D59, 0x7A9300, 0xBA7C00, 0xA38454, 0xFF3377, 0xEC43AF, 0xAD69E9, 0x898989};
	/** {@code corner-radius-300}, {@code -500} and {@code component-height-100}. Pictures and windows are rounder than what one presses. */
	public static final double RADIUS = 6, ROUND = 8, CONTROL = 32;

	/** ImGui keeps colors as alpha, blue, green, red. */
	public static int rgb(int rgb) {
		return 0xFF000000 | (rgb & 0xFF) << 16 | rgb & 0xFF00 | rgb >> 16 & 0xFF;
	}

	public static int alpha(int color, int alpha) {
		return color & 0xFFFFFF | alpha << 24;
	}

	/** From one color to another, as far as {@code part} says. */
	public static int mix(int from, int to, float part) {
		if (part <= 0) return from;
		if (part >= 1) return to;
		int mixed = 0;
		for (int i = 0; i < 32; i += 8) mixed |= Math.round((from >>> i & 0xFF) + ((to >>> i & 0xFF) - (from >>> i & 0xFF)) * part) << i;
		return mixed;
	}

	/** Everything that ImGui draws by itself. {@code scale} is pixels for one unit. */
	static void apply(ImGuiStyle style, float scale) {
		style.setWindowPadding(0, 0);
		style.setFramePadding(0, 0);
		style.setItemSpacing(0, 0);
		style.setWindowRounding(0);
		style.setChildRounding(0);
		style.setPopupRounding(Math.round(ROUND * scale));
		style.setWindowBorderSize(0);
		style.setChildBorderSize(0);
		style.setPopupBorderSize(Math.max(1, Math.round(scale)));
		style.setScrollbarSize(Math.round(8 * scale));
		style.setScrollbarRounding(Math.round(4 * scale));
		style.setWindowMinSize(1, 1);
		style.setColor(ImGuiCol.WindowBg, GRAY_50);
		style.setColor(ImGuiCol.ChildBg, 0);
		style.setColor(ImGuiCol.PopupBg, GRAY_75);
		style.setColor(ImGuiCol.Border, GRAY_300);
		style.setColor(ImGuiCol.ScrollbarBg, 0);
		style.setColor(ImGuiCol.ScrollbarGrab, GRAY_400);
		style.setColor(ImGuiCol.ScrollbarGrabHovered, GRAY_500);
		style.setColor(ImGuiCol.ScrollbarGrabActive, GRAY_500);
	}
}
