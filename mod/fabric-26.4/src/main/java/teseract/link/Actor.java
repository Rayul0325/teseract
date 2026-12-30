package teseract.link;

import org.jspecify.annotations.Nullable;

/** Who caused something: {@code human}, or {@code ai:<name>} for an AI, a script or the command line. */
public record Actor(String text) {
	public static final Actor HUMAN = new Actor("human");

	public boolean isHuman() {
		return text.equals("human");
	}

	/** The name to show, or null for a human. */
	public @Nullable String aiName() {
		return text.startsWith("ai:") ? text.substring(3) : null;
	}

	@Override
	public String toString() {
		return text;
	}
}
