package teseract.editor.ui;

import static org.junit.jupiter.api.Assertions.*;
import static teseract.editor.ui.Theme.*;

import org.junit.jupiter.api.Test;

class ThemeTest {
	private static double light(int color) {
		double sum = 0;
		double[] parts = {0.2126, 0.7152, 0.0722};
		for (int i = 0; i < 3; i++) {
			double one = (color >> 8 * i & 0xFF) / 255.0;
			sum += parts[i] * (one <= 0.03928 ? one / 12.92 : Math.pow((one + 0.055) / 1.055, 2.4));
		}
		return sum;
	}

	/** As WCAG counts it. */
	private static double contrast(int a, int b) {
		double x = light(a) + 0.05, y = light(b) + 0.05;
		return Math.max(x, y) / Math.min(x, y);
	}

	/** Whatever one has to read stands out from every background it can lie on. */
	@Test
	void everythingCanBeRead() {
		for (int back : new int[] {GRAY_25, GRAY_50, GRAY_75, GRAY_100, GRAY_200}) {
			for (int text : new int[] {INK, TEXT, DETAIL}) assertTrue(contrast(text, back) >= 4.5, Integer.toHexString(text) + " on " + Integer.toHexString(back) + ": " + contrast(text, back));
		}
		for (int back : new int[] {GRAY_50, GRAY_75, GRAY_100}) for (int text : new int[] {BLUE_1000, ORANGE_1000, YELLOW_1100}) assertTrue(contrast(text, back) >= 4.5, Integer.toHexString(text) + ": " + contrast(text, back));
		// Who edits stands on the scene that is open, which is lighter.
		for (int text : new int[] {BLUE_1100, ORANGE_1100}) assertTrue(contrast(text, GRAY_200) >= 4.5, Integer.toHexString(text) + " on the open scene: " + contrast(text, GRAY_200));
		assertTrue(contrast(INK, GRAY_300) >= 4.5 && contrast(ORANGE_1100, ORANGE_200) >= 4.5 && contrast(TEXT, ORANGE_200) >= 4.5 && contrast(GRAY_25, GRAY_800) >= 4.5);
		// Letters of a main button are bold and white.
		for (int back : new int[] {BLUE_700, BLUE_800, RED_700, RED_800}) assertTrue(contrast(WHITE, back) >= 4.5, Integer.toHexString(back) + ": " + contrast(WHITE, back));
	}

	@Test
	void colorsMix() {
		assertEquals(rgb(0x000000), mix(rgb(0x000000), rgb(0xFFFFFF), 0));
		assertEquals(rgb(0xFFFFFF), mix(rgb(0x000000), rgb(0xFFFFFF), 1));
		assertEquals(rgb(0x804020), mix(rgb(0x000000), rgb(0xFF8040), 0.5F));
	}

	@Test
	void whoeverWantsLessMovementGetsIt() {
		assertFalse(Motion.lessOnWindows("HKEY_CURRENT_USER\\Control Panel\\Desktop\n    UserPreferencesMask    REG_BINARY    9E3E078012000000"));
		assertTrue(Motion.lessOnWindows("HKEY_CURRENT_USER\\Control Panel\\Desktop\n    UserPreferencesMask    REG_BINARY    9032078010000000"));
		assertFalse(Motion.lessOnWindows("") || Motion.lessOnWindows("ERROR: no such value"));
	}
}
