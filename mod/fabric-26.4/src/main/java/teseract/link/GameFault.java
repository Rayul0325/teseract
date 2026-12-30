package teseract.link;

import org.jspecify.annotations.Nullable;

/** Why this game could not do something. The core has the words for it. {@code detail} holds no personal data. */
public record GameFault(String error, @Nullable String detail) {
	public static final GameFault NOT_IN_WORLD = new GameFault("not_in_world", null);
	public static final GameFault CLIENT_BUSY = new GameFault("client_busy", null);
	public static final GameFault NOT_RECORDING = new GameFault("not_recording", null);
	/** The core knows how much this game had, and says what to set. */
	public static final GameFault NOT_ENOUGH_MEMORY = new GameFault("not_enough_memory", null);

	public static GameFault recordingActive(String recordingName) {
		return new GameFault("recording_active", recordingName);
	}

	public static GameFault exportFailed(String detail) {
		return new GameFault("export_failed", detail);
	}

	public static GameFault unsupported(String detail) {
		return new GameFault("unsupported", detail);
	}

	/** The recording of another mod cannot be used. */
	public static GameFault damaged() {
		return new GameFault("invalid_argument", "damaged");
	}

	/** Whether Java had no memory left. */
	public static boolean isMemory(@Nullable Throwable why) {
		for (Throwable one = why; one != null; one = one.getCause()) if (one instanceof OutOfMemoryError) return true;
		return false;
	}

	public static GameFault internal(String detail) {
		return new GameFault("internal", detail);
	}
}
