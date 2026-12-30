package teseract.editor;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import teseract.editor.Layout.Box;

class LayoutTest {
	@Test
	void nothingLiesOverAnythingElse() {
		for (int[] size : new int[][] {{1280, 720}, {1366, 768}, {1920, 1080}, {2560, 1440}, {3840, 2160}, {1180, 660}, {3440, 1440}}) {
			for (float scale : new float[] {1, 1.25F, 2}) {
				if (size[0] / scale < 1180 || size[1] / scale < 660) continue;
				for (boolean compact : new boolean[] {false, true}) for (double bottom : new double[] {0, 1, 300, 5000}) for (int rows : new int[] {0, 3, 9}) {
					Layout all = Layout.of(size[0], size[1], scale, compact, bottom, rows);
					String what = size[0] + "x" + size[1] + " at " + scale + " " + all;
					List<Box> boxes = List.of(all.top(), all.left(), all.right(), all.picture(), all.turn(), all.timeline());
					long area = 0;
					for (Box a : boxes) {
						assertTrue(a.isEmpty() || a.x() >= 0 && a.y() >= 0 && a.right() <= size[0] && a.bottom() <= size[1], what);
						if (!a.isEmpty()) area += (long) a.w() * a.h();
						for (Box b : boxes) if (a != b && !a.isEmpty() && !b.isEmpty()) assertFalse(a.x() < b.right() && b.x() < a.right() && a.y() < b.bottom() && b.y() < a.bottom(), what);
					}
					assertEquals((long) size[0] * size[1], area, "no holes: " + what);
					assertTrue(all.picture().h() / scale >= 190 && all.picture().w() / scale >= 600, "the picture can be seen: " + what);
				}
			}
		}
	}

	@Test
	void theChosenLookAt1920() {
		Layout wide = Layout.of(1920, 1080, 1, false, 0, 3), compact = Layout.of(1920, 1080, 1, true, 0, 3);
		assertEquals(new Box(0, 0, 1920, 48), wide.top());
		assertEquals(288, wide.left().w());
		assertEquals(304, wide.right().w());
		assertTrue(Layout.fit(wide.picture(), 16 / 9.0, 8).w() >= 1290, "as large as in the prototype");
		assertEquals(936, compact.picture().h(), "as in the prototype");
	}

	@Test
	void thePictureKeepsItsShape() {
		Box in = new Box(10, 20, 800, 600);
		for (double aspect : new double[] {16 / 9.0, 9 / 16.0, 1, 2.39}) {
			Box box = Layout.fit(in, aspect, 8);
			assertEquals(aspect, (double) box.w() / box.h(), 0.01);
			assertTrue(box.x() >= 18 && box.right() <= 802 && box.y() >= 28 && box.bottom() <= 612);
		}
	}
}
