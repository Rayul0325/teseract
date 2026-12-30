package teseract.core;

import java.util.concurrent.CompletionException;
import net.minecraft.network.chat.Component;
import teseract.link.CoreError;
import teseract.link.CoreFailure;

/** Plain words for what can go wrong between the game and the core. */
public final class CoreTexts {
	private CoreTexts() {}

	/** What happened, and what to do about it. */
	public record Words(Component message, Component hint) {}

	private static final java.util.regex.Pattern TOOLS = java.util.regex.Pattern.compile(" ?\\([a-z]+(?:_[a-z]+)+\\)");

	/** The core brings its own words. */
	public static Words of(CoreError error) {
		return new Words(Component.literal(plain(error.message())), Component.literal(plain(error.hint())));
	}

	/** The core names tools and settings in brackets, such as (export_resume). That helps an AI. On the screen there are buttons. */
	public static String plain(String words) {
		return TOOLS.matcher(words).replaceAll("");
	}

	/** For the failure of a request to the core. Takes what a future hands out, wrapped or not. */
	public static Words of(Throwable failure) {
		if (failure instanceof CompletionException && failure.getCause() != null) failure = failure.getCause();
		if (failure instanceof CoreFailure core && core.error() != null) return of(core.error());
		return trouble(failure instanceof CoreFailure ? CoreFailure.NO_LINK : "unknown");
	}

	/** For a reason of {@link CoreProgram} or {@link teseract.link.CoreClient}. */
	static Words trouble(String reason) {
		return new Words(Component.translatable("teseract.core." + reason), Component.translatable("teseract.core." + reason + ".hint"));
	}
}
