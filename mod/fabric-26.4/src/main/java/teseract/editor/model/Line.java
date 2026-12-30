package teseract.editor.model;

/**
 * One line of text while somebody types it. Korean and Japanese letters are put together from several keys: until a letter is done, it is {@link #composing} and stands at the caret
 * without being part of the text.
 */
public final class Line {
	/** Longer names help nobody. */
	private static final int MOST = 200;

	private String text;
	private String composing = "";
	private int caret, anchor;

	/** All of it is picked, so that typing replaces it. */
	public Line(String text) {
		this.text = text;
		caret = text.length();
	}

	public String text() {
		return text;
	}

	public String composing() {
		return composing;
	}

	public int caret() {
		return caret;
	}

	public int from() {
		return Math.min(caret, anchor);
	}

	public int to() {
		return Math.max(caret, anchor);
	}

	/** As it looks: with the letter that is not done yet. */
	public String shown() {
		return text.substring(0, from()) + composing + text.substring(composing.isEmpty() ? from() : to());
	}

	/** What the input method is putting together now. Empty when it is done or was given up. */
	public void compose(String letters) {
		if (!letters.isEmpty() && from() != to()) cut();
		composing = letters;
	}

	public void type(String letters) {
		String clean = letters.codePoints().filter(one -> !Character.isISOControl(one)).collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
		composing = "";
		if (clean.isEmpty() || text.length() - (to() - from()) + clean.length() > MOST) return;
		int at = from();
		text = text.substring(0, at) + clean + text.substring(to());
		caret = anchor = at + clean.length();
	}

	/** Takes away what is picked and gives it. */
	public String cut() {
		String gone = picked();
		int at = from();
		text = text.substring(0, at) + text.substring(to());
		caret = anchor = at;
		return gone;
	}

	public String picked() {
		return text.substring(from(), to());
	}

	public void back(boolean word) {
		if (from() == to()) anchor = word ? wordBefore(caret) : before(caret);
		cut();
	}

	public void delete() {
		if (from() == to()) anchor = after(caret);
		cut();
	}

	public void all() {
		anchor = 0;
		caret = text.length();
	}

	/** To this place in the text. {@code pick}: everything on the way is picked. */
	public void go(int place, boolean pick) {
		caret = Math.clamp(place, 0, text.length());
		if (caret > 0 && caret < text.length() && Character.isLowSurrogate(text.charAt(caret))) caret--;
		if (!pick) anchor = caret;
	}

	public void left(boolean word, boolean pick) {
		go(!pick && from() != to() ? from() : word ? wordBefore(caret) : before(caret), pick);
	}

	public void right(boolean word, boolean pick) {
		go(!pick && from() != to() ? to() : word ? wordAfter(caret) : after(caret), pick);
	}

	private int before(int place) {
		return place == 0 ? 0 : text.offsetByCodePoints(place, -1);
	}

	private int after(int place) {
		return place == text.length() ? place : text.offsetByCodePoints(place, 1);
	}

	private int wordBefore(int place) {
		while (place > 0 && Character.isWhitespace(text.charAt(place - 1))) place--;
		while (place > 0 && !Character.isWhitespace(text.charAt(place - 1))) place--;
		return place;
	}

	private int wordAfter(int place) {
		while (place < text.length() && !Character.isWhitespace(text.charAt(place))) place++;
		while (place < text.length() && Character.isWhitespace(text.charAt(place))) place++;
		return place;
	}
}
