package teseract.record;

/** Lets something go wrong while a world is copied. Lives here to reach it. */
public final class FailuresCheck {
	private FailuresCheck() {}

	/** With an error of somebody else that has these words in it. */
	public static void tell(String words) {
		try {
			java.util.UUID.fromString(words);
		} catch (IllegalArgumentException e) {
			Failures.tell("a test", e);
		}
	}
}
