package teseract.replay;

import java.util.Optional;
import java.util.function.Function;
import net.minecraft.network.chat.FormattedText;

/**
 * How long a text of a recording may become. A translated text can name each of its parts as often as it likes, and a part can be such a text again: forty of them, one in the other, are a few hundred letters in the
 * file and a million times a million on the screen. The game stops after 65,536 pieces, but it does not count those without a letter, and not how long the others are.
 *
 * <p>Every way to read a text, from the chat to a sign, goes through here.
 */
public final class Unfolding {
	private Unfolding() {}

	/** For one text with all that is in it. A long answer of a command has some hundred parts. */
	private static final int MOST_PARTS = 4096, MOST_LETTERS = 65_536;
	private static final ThreadLocal<Unfolding> NOW = ThreadLocal.withInitial(Unfolding::new);

	private boolean inside;
	private int parts, letters;

	public static <T> Optional<T> plain(FormattedText.ContentConsumer<T> to, Function<FormattedText.ContentConsumer<T>, Optional<T>> game) {
		return within(to, game, now -> text -> now.fits(text) ? to.accept(text) : Optional.empty());
	}

	public static <T> Optional<T> styled(FormattedText.StyledContentConsumer<T> to, Function<FormattedText.StyledContentConsumer<T>, Optional<T>> game) {
		return within(to, game, now -> (style, text) -> now.fits(text) ? to.accept(style, text) : Optional.empty());
	}

	private static <T, C> Optional<T> within(C to, Function<C, Optional<T>> game, Function<Unfolding, C> counted) {
		if (!Replays.isOn()) return game.apply(to);
		Unfolding now = NOW.get();
		if (now.inside) return --now.parts >= 0 && now.letters >= 0 ? game.apply(to) : Optional.empty();
		now.inside = true;
		now.parts = MOST_PARTS;
		now.letters = MOST_LETTERS;
		try {
			return game.apply(counted.apply(now));
		} finally {
			now.inside = false;
			if (now.parts < 0 || now.letters < 0) Limits.cutNow("a text");
		}
	}

	private boolean fits(String text) {
		return letters >= 0 && (letters -= text.length()) >= 0;
	}
}
