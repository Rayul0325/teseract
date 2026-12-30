package teseract.editor.windows;

import java.util.concurrent.CompletionException;
import teseract.core.CoreTexts;
import teseract.editor.model.Videos;

/** Something went wrong: what it is, and what to do about it. */
record Trouble(String message, String hint) {
	static Trouble of(Throwable why) {
		Throwable one = why instanceof CompletionException && why.getCause() != null ? why.getCause() : why;
		CoreTexts.Words words = one instanceof Videos.Refused refused ? CoreTexts.of(refused.error()) : CoreTexts.of(one);
		return new Trouble(words.message().getString(), words.hint().getString());
	}
}
