package teseract.record;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import teseract.record.MenuPlace.Box;

class MenuPlaceTest {
	/** As the game lays out its pause menu: a column of rows, a quarter of what is left above it. */
	private static List<Box> menu(int width, int height, int rows) {
		int top = (height - 50 - rows * 24) / 4 + 50, left = (width - 204) / 2;
		List<Box> all = new ArrayList<>();
		for (int i = 0; i < rows; i++) {
			if (i == 0 || i == rows - 1) all.add(new Box(left, top + i * 24, 204, 20));
			else {
				all.add(new Box(left, top + i * 24, 98, 20));
				all.add(new Box(left + 106, top + i * 24, 98, 20));
			}
		}
		// The recordings, in the corner.
		all.add(new Box(width - 104, 6, 98, 20));
		return all;
	}

	@Test
	void belowTheColumnAndNeverOnAnything() {
		for (int[] size : new int[][] {{427, 240}, {320, 240}, {480, 270}, {640, 360}, {960, 540}}) for (int rows = 4; rows <= 7; rows++) for (int ours = 1; ours <= 2; ours++) {
			List<Box> menu = menu(size[0], size[1], rows);
			int bottom = menu.stream().filter(one -> one.x() < size[0] / 2 + 100).mapToInt(one -> one.y() + one.h()).max().orElseThrow();
			int y = MenuPlace.rows(menu, size[0], size[1], ours);
			String what = size[0] + "x" + size[1] + " with " + rows + " rows of others and " + ours + " of ours: " + y;
			if (y < 0) {
				assertTrue(bottom + 4 + ours * 24 - 4 > size[1] - 6, what);
				continue;
			}
			Box own = new Box((size[0] - 204) / 2, y, 204, ours * 24 - 4);
			assertTrue(menu.stream().noneMatch(own::meets) && y >= bottom + 4 && y <= bottom + 10 && y + own.h() <= size[1] - 6, what);
		}
		// The usual menu has room for both of our rows, also at the largest scale of a small window.
		assertTrue(MenuPlace.rows(menu(427, 240, 5), 427, 240, 2) > 0);
	}

	@Test
	void cancelStandsApart() {
		List<Box> menu = new ArrayList<>(menu(427, 240, 5));
		Box right = MenuPlace.beside(menu, 427, 212, 60);
		assertNotNull(right);
		assertTrue(right.x() >= (427 + 204) / 2 + 10);
		menu.add(new Box(330, 200, 60, 20));
		Box left = MenuPlace.beside(menu, 427, 212, 60);
		assertNotNull(left);
		assertTrue(left.x() + 60 <= (427 - 204) / 2 - 10);
		assertNull(MenuPlace.beside(menu, 320, 212, 60), "no room at either side");
	}
}
