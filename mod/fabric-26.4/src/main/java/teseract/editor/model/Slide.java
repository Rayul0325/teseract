package teseract.editor.model;

/**
 * The part of a field's numbers that a slider shows: what makes sense on a picture. Everything that the field allows can still be typed, or dragged on the number itself, and a value from outside is
 * never changed or hidden: the slider then points to where it is.
 *
 * @param low whether the small numbers have more room than the large ones, as they need where twice as much is one step for the eye
 * @param step to which multiple the slider goes
 * @param rest the value that changes nothing, where the slider holds for a moment, or NaN if there is none
 */
public record Slide(double from, double to, boolean low, double step, double rest) {
	/** Every part of the slider is worth the same. */
	static Slide even(double from, double to, double step, double rest) {
		return new Slide(from, to, false, step, rest);
	}

	static Slide low(double from, double to, double step, double rest) {
		return new Slide(from, to, true, step, rest);
	}

	/** Where this value is, 0 at the left end and 1 at the right. One from outside is at the end that is nearer. */
	public double place(double value) {
		double part = Math.clamp((value - from) / (to - from), 0, 1);
		return low ? Math.sqrt(part) : part;
	}

	/** The value at this place. {@code fine}: without steps. */
	public double at(double place, boolean fine) {
		double part = Math.clamp(place, 0, 1), value = from + (to - from) * (low ? part * part : part);
		return fine ? value : Math.clamp(Math.rint(value / step) * step, from, to);
	}

	/** -1 if this is less than what the slider shows, 1 if it is more, 0 if it is on it. */
	public int side(double value) {
		return value < from ? -1 : value > to ? 1 : 0;
	}
}
