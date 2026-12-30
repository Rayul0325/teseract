package teseract.export;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import javax.sound.sampled.AudioFormat;
import net.minecraft.client.sounds.JOrbisAudioStream;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceProvider;
import org.jspecify.annotations.Nullable;
import org.slf4j.LoggerFactory;

/** The sound files of the game and of its resource packs. Those that were played last stay in memory. */
final class SoundFiles {
	private static final long MOST = 48L << 20;
	/** Longer ones are read while they play. A song of five minutes would take 25 MB. */
	private static final double SHORT = 40;
	private static final int PIECE = 1 << 16;

	private final ResourceProvider resources;
	private final Map<Identifier, Samples.Whole> kept = new LinkedHashMap<>(16, 0.75F, true);
	private final Set<Identifier> broken = new HashSet<>();
	private long size;

	SoundFiles(ResourceProvider resources) {
		this.resources = resources;
	}

	/** Null if it cannot be read. A sound that {@code loops} goes back to its beginning, so all of it is read at once. */
	@Nullable Samples open(Identifier file, boolean loops) {
		Samples.Whole known = kept.get(file);
		if (known != null) return known;
		if (broken.contains(file)) return null;
		byte[] bytes;
		try (InputStream in = resources.open(file)) {
			bytes = in.readAllBytes();
			JOrbisAudioStream stream = new JOrbisAudioStream(new ByteArrayInputStream(bytes));
			AudioFormat format = stream.getFormat();
			long length = length(bytes);
			if (!loops && length > SHORT * format.getSampleRate()) return new Samples.Flow(format.getChannels(), format.getSampleRate(), length, reader(stream));
			try (stream) {
				Samples.Whole whole = new Samples.Whole(format.getChannels(), format.getSampleRate(), shorts(stream.readAll()));
				keep(file, whole);
				return whole;
			}
		} catch (IOException | RuntimeException e) {
			LoggerFactory.getLogger("teseract").warn("The sound {} cannot be read", file, e);
			broken.add(file);
			return null;
		}
	}

	private void keep(Identifier file, Samples.Whole whole) {
		kept.put(file, whole);
		size += whole.data.length * 2L;
		for (var each = kept.entrySet().iterator(); size > MOST && each.hasNext(); ) {
			Samples.Whole oldest = each.next().getValue();
			if (oldest == whole) break;
			size -= oldest.data.length * 2L;
			each.remove();
		}
	}

	private static Samples.Reader reader(JOrbisAudioStream stream) {
		return new Samples.Reader() {
			@Override
			public short @Nullable [] next() throws IOException {
				short[] piece = shorts(stream.read(PIECE));
				return piece.length == 0 ? null : piece;
			}

			@Override
			public void close() throws IOException {
				stream.close();
			}
		};
	}

	private static short[] shorts(ByteBuffer bytes) {
		short[] all = new short[bytes.remaining() / 2];
		bytes.asShortBuffer().get(all);
		return all;
	}

	/** Every page of an Ogg file says how many moments of sound there are up to its end. */
	static long length(byte[] file) throws IOException {
		for (int at = file.length - 14; at >= 0; at--) {
			if (file[at] != 'O' || file[at + 1] != 'g' || file[at + 2] != 'g' || file[at + 3] != 'S') continue;
			long length = 0;
			for (int i = 7; i >= 0; i--) length = length << 8 | file[at + 6 + i] & 255;
			if (length >= 0) return length;
		}
		throw new IOException("this is no Ogg file");
	}
}
