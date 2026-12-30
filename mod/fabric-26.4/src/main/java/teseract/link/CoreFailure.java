package teseract.link;

import org.jspecify.annotations.Nullable;

/** A request got no result. */
public final class CoreFailure extends Exception {
	/** The code when there is no link, or when it broke before the answer came. */
	public static final String NO_LINK = "no_link";

	private final String code;
	private final transient @Nullable CoreError error;

	CoreFailure(CoreError error) {
		super(error.error() + ": " + error.message());
		code = error.error();
		this.error = error;
	}

	CoreFailure(String code, String detail) {
		super(code + ": " + detail);
		this.code = code;
		error = null;
	}

	/** One of the codes of the spec, or {@link #NO_LINK}. */
	public String code() {
		return code;
	}

	/** The core's own words. Null if the core never answered; {@code teseract.core.CoreTexts} has words for that. */
	public @Nullable CoreError error() {
		return error;
	}
}
