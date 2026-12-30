package teseract.editor.model;

import java.util.Locale;

/** The way from a keyframe to the next one. */
public enum Way {
	SMOOTH, LINEAR, HERMITE, HOLD;

	/** The name that the core uses. */
	public String key() {
		return name().toLowerCase(Locale.ROOT);
	}

	static Way of(String key) {
		return valueOf(key.toUpperCase(Locale.ROOT));
	}
}
