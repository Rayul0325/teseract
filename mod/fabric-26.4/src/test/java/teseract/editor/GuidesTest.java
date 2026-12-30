package teseract.editor;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import teseract.editor.Layout.Box;

class GuidesTest {
	/** What is left of a picture is as large as it can be, in the middle, and has the shape that the name says. */
	@Test
	void aFrameKeepsTheMiddle() {
		Box picture = new Box(100, 50, 1600, 900);
		assertEquals(picture, Guides.kept(picture, "none"));
		assertEquals(picture, Guides.kept(picture, "16:9"), "nothing is left out of the same shape");
		assertEquals(new Box(647, 50, 506, 900), Guides.kept(picture, "9:16"));
		assertEquals(new Box(450, 50, 900, 900), Guides.kept(picture, "1:1"));
		for (String one : Guides.FRAMES) {
			if (one.equals("none")) continue;
			Box kept = Guides.kept(picture, one);
			assertEquals(Guides.aspect(one), (double) kept.w() / kept.h(), 0.01, one);
			assertTrue(kept.w() == picture.w() || kept.h() == picture.h(), one);
		}
	}
}
