package teseract.replay;

import java.util.HashMap;
import java.util.Map;

/** Waits for each thing on its own, from when it was first needed, and only once. */
final class Patience<T> {
	private final long nanos;
	private final Map<T, Long> since = new HashMap<>();

	Patience(long nanos) {
		this.nanos = nanos;
	}

	/** Whether it is worth waiting for this one now. */
	boolean waitsFor(T one, boolean isThere, long now) {
		return !isThere && now - since.computeIfAbsent(one, _ -> now) < nanos;
	}
}
