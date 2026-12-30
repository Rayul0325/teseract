package teseract.record;

import java.util.List;

/** Finds room for buttons in the column of the pause menu, below what is there. The game's own buttons and those of other mods stay where they are. */
final class MenuPlace {
	/** The game gives a button this height and this distance, the column this width, and two buttons beside each other half of it. */
	static final int HEIGHT = 20, GAP = 4, WIDTH = 204, HALF = 98;
	/** Distance to the edge of the screen, and to the last button of the column where there is room. */
	private static final int EDGE = 6, APART = 10;

	record Box(int x, int y, int w, int h) {
		boolean meets(Box other) {
			return x < other.x + other.w && other.x < x + w && y < other.y + other.h && other.y < y + h;
		}
	}

	private MenuPlace() {}

	/** Where so many rows can begin, or -1 if there is no room for them. {@code others} are all buttons that are seen. */
	static int rows(List<Box> others, int width, int height, int rows) {
		int need = rows * (HEIGHT + GAP) - GAP, left = (width - WIDTH) / 2, last = height - EDGE - need;
		int below = others.stream().filter(one -> one.x < left + WIDTH && one.x + one.w > left).mapToInt(one -> one.y + one.h).max().orElse(height / 4);
		// Where it is narrow, they come closer to the others.
		int y = Math.min(below + APART, last);
		return y >= below + GAP ? y : -1;
	}

	/** Beside the column at this height, for a button that nobody should hit by accident, or null if something is there. */
	static @org.jspecify.annotations.Nullable Box beside(List<Box> others, int width, int y, int w) {
		Box right = new Box((width + WIDTH) / 2 + APART, y, w, HEIGHT), left = new Box((width - WIDTH) / 2 - APART - w, y, w, HEIGHT);
		for (Box one : List.of(right, left)) if (one.x >= EDGE && one.x + w <= width - EDGE && others.stream().noneMatch(one::meets)) return one;
		return null;
	}
}
