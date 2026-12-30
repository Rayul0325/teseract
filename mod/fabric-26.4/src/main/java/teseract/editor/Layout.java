package teseract.editor;

/**
 * Where everything is, in pixels. Two ways, as the user picked them: wide with lists and values beside the picture, or compact with one strip below a larger picture. The
 * picture is never under anything.
 */
public record Layout(boolean compact, Box top, Box left, Box right, Box picture, Box turn, Box timeline) {
	public record Box(int x, int y, int w, int h) {
		public boolean has(double px, double py) {
			return px >= x && px < x + w && py >= y && py < y + h;
		}

		public int right() {
			return x + w;
		}

		public int bottom() {
			return y + h;
		}

		public boolean isEmpty() {
			return w <= 0 || h <= 0;
		}
	}

	/** Heights in the timeline, in units: the ruler, a track, the button for one more, and the line below. */
	static final double RULER = 44, ROW = 36, ADD = 38, FOOT = 34, RULER_COMPACT = 30, TURN = 44, TURN_NOBODY = 28, ROW_COMPACT = 26;
	private static final Box NONE = new Box(0, 0, 0, 0);
	/** Below this width, in units, the sides are narrower. */
	private static final double NARROW = 1500;

	/** {@code scale} is pixels for one unit. {@code bottom} is how high the timeline should be, in units, or 0 for the usual height. {@code rows} is how many tracks there are. */
	public static Layout of(int w, int h, float scale, boolean compact, double bottom, int rows) {
		return of(w, h, scale, compact, bottom, rows, TURN);
	}

	/** {@code band} is the height of the line that says who edits, where there is room for one of its own. */
	public static Layout of(int w, int h, float scale, boolean compact, double bottom, int rows, double band) {
		if (compact) {
			int turn = p(36, scale), usual = p(RULER_COMPACT + ROW_COMPACT * Math.clamp(rows, 3, 6), scale), strip = bottom > 0 ? p(bottom, scale) : usual;
			strip = Math.clamp(strip, p(RULER_COMPACT + ROW_COMPACT * 2, scale), Math.max(p(RULER_COMPACT + ROW_COMPACT * 2, scale), (int) (h * 0.55)));
			int below = turn + strip;
			return new Layout(true, NONE, NONE, NONE, new Box(0, 0, w, h - below), new Box(0, h - below, w, turn), new Box(0, h - strip, w, strip));
		}
		boolean narrow = w / scale < NARROW;
		int top = p(48, scale), left = p(narrow ? 232 : 288, scale), right = p(narrow ? 264 : 304, scale), turn = p(band, scale);
		// As high as the tracks need, so that there is no hole below a few of them; many of them get a third of the window, and the wheel.
		int least = p(RULER + ROW * 2 + FOOT, scale), usual = Math.min(p(RULER + ROW * Math.max(rows, 2) + ADD + FOOT, scale), Math.max(p(RULER + ROW * 3 + ADD + FOOT, scale), h / 3));
		int strip = Math.clamp(bottom > 0 ? p(bottom, scale) : usual, least, Math.max(least, (int) (h * 0.6) - turn)), middle = h - top - turn - strip;
		return new Layout(false, new Box(0, 0, w, top), new Box(0, top, left, middle), new Box(w - right, top, right, middle), new Box(left, top, w - left - right, middle), new Box(0, h - strip - turn, w, turn),
				new Box(0, h - strip, w, strip));
	}

	private static int p(double units, float scale) {
		return (int) Math.round(units * scale);
	}

	/** The largest box of this shape in the middle of another, {@code margin} away from its edges. */
	public static Box fit(Box in, double aspect, int margin) {
		double w = Math.max(1, in.w - 2 * margin), h = Math.max(1, in.h - 2 * margin);
		if (w / h > aspect) w = h * aspect;
		else h = w / aspect;
		int pw = (int) Math.max(1, Math.round(w)), ph = (int) Math.max(1, Math.round(h));
		return new Box(in.x + (in.w - pw) / 2, in.y + (in.h - ph) / 2, pw, ph);
	}
}
