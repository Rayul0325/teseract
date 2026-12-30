package teseract.link;

/** Failures as they come from the core, for tests of other packages. */
public final class Failures {
	private Failures() {}

	public static CoreFailure of(String code) {
		return code.equals(CoreFailure.NO_LINK) ? new CoreFailure(code, "the link broke") : new CoreFailure(new CoreError(code, "message", "hint"));
	}
}
