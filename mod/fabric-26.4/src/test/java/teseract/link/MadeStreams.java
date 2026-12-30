package teseract.link;

import java.util.function.Consumer;

/** Streams without a core. */
public final class MadeStreams {
	private MadeStreams() {}

	public interface Feed {
		void item(Facts.StreamItem what, byte[] body);

		/** Null for a good end. */
		void end(CoreFailure why);
	}

	/** {@code gone} runs when somebody closes it. */
	public static InStream open(Consumer<Feed> feed, Runnable gone) {
		InStream stream = new InStream(1, null, false, gone);
		feed.accept(new Feed() {
			@Override
			public void item(Facts.StreamItem what, byte[] body) {
				stream.arrived(new ToGame.StreamData(1, what, false), body);
			}

			@Override
			public void end(CoreFailure why) {
				stream.ended(why);
			}
		});
		return stream;
	}

	public static CoreFailure failure(String code) {
		return new CoreFailure(code, "made for a test");
	}
}
