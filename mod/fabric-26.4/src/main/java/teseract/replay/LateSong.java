package teseract.replay;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import javax.sound.sampled.AudioFormat;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.AudioStream;
import net.minecraft.client.sounds.SoundBufferLibrary;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * A song of a jukebox that has been playing for a while when somebody begins to listen. It begins in the middle. The game can only do that with sounds that it reads
 * little by little, as all of its own songs are; another one begins at its beginning.
 */
final class LateSong extends SimpleSoundInstance {
	/** How long it has played already. */
	final long ticks;

	LateSong(SoundEvent sound, Vec3 place, long ticks) {
		// As the game makes it for a jukebox.
		super(sound, SoundSource.RECORDS, 4, 1, SoundInstance.createUnseededRandom(), place.x, place.y, place.z);
		this.ticks = ticks;
	}

	@Override
	public CompletableFuture<AudioStream> getAudioStream(SoundBufferLibrary library, Identifier file, boolean again) {
		return library.getStream(file, again).thenApplyAsync(whole -> {
			try {
				return new Rest(whole, ticks);
			} catch (IOException e) {
				throw new CompletionException(e);
			}
		});
	}

	/** What is left of a stream after so many ticks. */
	static final class Rest implements AudioStream {
		private static final int PIECE = 1 << 16;
		private final AudioStream whole;
		private @Nullable ByteBuffer first;

		Rest(AudioStream whole, long ticks) throws IOException {
			this.whole = whole;
			AudioFormat format = whole.getFormat();
			long left = (long) (ticks / 20.0 * format.getSampleRate()) * format.getFrameSize();
			while (left > 0) {
				ByteBuffer piece = whole.read((int) Math.min(left, PIECE));
				if (piece == null || !piece.hasRemaining()) return;
				int skipped = (int) Math.min(left, piece.remaining());
				piece.position(piece.position() + skipped);
				left -= skipped;
				if (piece.hasRemaining()) first = piece;
			}
		}

		@Override
		public AudioFormat getFormat() {
			return whole.getFormat();
		}

		@Override
		public ByteBuffer read(int size) throws IOException {
			ByteBuffer piece = first;
			first = null;
			return piece != null ? piece : whole.read(size);
		}

		@Override
		public void close() throws IOException {
			whole.close();
		}
	}
}
