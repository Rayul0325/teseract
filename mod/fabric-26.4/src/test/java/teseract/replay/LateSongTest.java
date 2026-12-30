package teseract.replay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.nio.ByteBuffer;
import javax.sound.sampled.AudioFormat;
import net.minecraft.client.sounds.AudioStream;
import org.junit.jupiter.api.Test;

/** A song that has been playing for a while goes on at the right place, whatever pieces its file comes in. */
class LateSongTest {
	/** Two channels of 16 bits, 1000 times a second, ten seconds long. Each pair of bytes is its own number. */
	private static AudioStream song(int piece) {
		return new AudioStream() {
			private int at;

			@Override
			public AudioFormat getFormat() {
				return new AudioFormat(1000, 16, 2, true, false);
			}

			@Override
			public ByteBuffer read(int size) {
				ByteBuffer out = ByteBuffer.allocate(Math.min(piece, 40_000 - at));
				while (out.hasRemaining()) out.putShort((short) (at / 2 + out.position() / 2));
				at += out.capacity();
				return out.flip();
			}

			@Override
			public void close() {}
		};
	}

	@Test
	void goesOnWhereItIs() throws IOException {
		for (int piece : new int[] {2, 4096, 40_000}) {
			assertEquals(0, new LateSong.Rest(song(piece), 0).read(100).getShort());
			// Three seconds are 3000 times two channels.
			assertEquals(6000, new LateSong.Rest(song(piece), 60).read(100).getShort());
		}
	}

	@Test
	void isSilentAfterItsEnd() throws IOException {
		assertFalse(new LateSong.Rest(song(4096), 500).read(100).hasRemaining());
	}
}
