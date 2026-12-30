package teseract.replay;

import java.nio.file.FileSystemException;
import org.jspecify.annotations.Nullable;
import teseract.link.CoreFailure;

/**
 * An error for the log or the core, without what may come from a recording. The game puts names, chat and whole pieces of data into the words of its errors. Our own words stay, and where it happened.
 */
public final class Unsaid extends Exception {
	/** Errors may name each other as their cause. */
	private static final int DEEPEST = 8;

	private Unsaid(Throwable of, int depth) {
		super(words(of), of.getCause() == null || depth == DEEPEST ? null : new Unsaid(of.getCause(), depth + 1));
		setStackTrace(of.getStackTrace());
	}

	public static Exception of(Throwable error) {
		return new Unsaid(error, 0);
	}

	/** One line. */
	public static String words(Throwable error) {
		String message = message(error);
		return error.getClass().getName() + (message == null ? "" : ": " + message);
	}

	private static @Nullable String message(Throwable error) {
		StackTraceElement[] where = error.getStackTrace();
		boolean ours = error instanceof CoreFailure || error instanceof FileSystemException || error instanceof VirtualMachineError || where.length > 0 && where[0].getClassName().startsWith("teseract.");
		// The words of an error that only carries another one are made from that.
		return ours && !(error.getCause() != null && error.getMessage() != null && error.getMessage().equals(error.getCause().toString())) ? error.getMessage() : null;
	}

	@Override
	public String toString() {
		return getMessage();
	}
}
