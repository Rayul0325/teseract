package teseract.export;

import java.io.Closeable;
import java.io.IOException;
import org.jspecify.annotations.Nullable;
import org.slf4j.LoggerFactory;

/** What a sound file sounds like. A moment has one value for each channel; moments are counted from the beginning of the file. */
abstract class Samples implements Closeable {
	final int channels;
	/** Moments in a second. */
	final double rate;
	/** Moment {@code from} is at the beginning. {@code count} moments are there. */
	short[] data = {};
	long from;
	int count;

	private Samples(int channels, double rate) {
		if (channels < 1 || !(rate > 0)) throw new IllegalArgumentException(channels + " channels, " + rate + " Hz");
		this.channels = channels;
		this.rate = rate;
	}

	/** Makes sure that {@link #data} has these moments, as far as the file has them. Never goes back. */
	void reach(long from, long to) {}

	/** How many moments there are. */
	abstract long length();

	@Override
	public void close() {}

	/** All of it is in memory. Many may play it at once. */
	static final class Whole extends Samples {
		Whole(int channels, double rate, short[] data) {
			super(channels, rate);
			this.data = data;
			count = data.length / channels;
		}

		@Override
		long length() {
			return count;
		}
	}

	/** Gives a file piece by piece, whole moments only. */
	interface Reader extends Closeable {
		/** Null at the end. */
		short @Nullable [] next() throws IOException;
	}

	/** A long file that is read while it plays, such as a song. Only for one. */
	static final class Flow extends Samples {
		private final Reader reader;
		private final long length;
		private boolean ended;

		/** {@code length} is known beforehand, so that nobody has to read a file to know when it is over. */
		Flow(int channels, double rate, long length, Reader reader) {
			super(channels, rate);
			this.length = length;
			this.reader = reader;
		}

		@Override
		void reach(long from, long to) {
			while (!ended && this.from + count < to) {
				short[] piece;
				try {
					piece = reader.next();
				} catch (IOException | RuntimeException e) {
					LoggerFactory.getLogger("teseract").warn("A sound file ends too early", e);
					piece = null;
				}
				if (piece == null) {
					ended = true;
					return;
				}
				// What lies before is not needed any more.
				int gone = Math.clamp(from - this.from, 0, count), kept = count - gone, more = piece.length / channels;
				if (kept == 0 && this.from + count + more <= from) {
					this.from += count + more;
					count = 0;
					continue;
				}
				short[] now = data.length >= (kept + more) * channels ? data : new short[(kept + more) * channels * 3 / 2];
				System.arraycopy(data, gone * channels, now, 0, kept * channels);
				System.arraycopy(piece, 0, now, kept * channels, more * channels);
				data = now;
				this.from += gone;
				count = kept + more;
			}
		}

		@Override
		long length() {
			return length;
		}

		@Override
		public void close() {
			ended = true;
			try {
				reader.close();
			} catch (IOException e) {
				LoggerFactory.getLogger("teseract").debug("A sound file did not close", e);
			}
		}
	}
}
