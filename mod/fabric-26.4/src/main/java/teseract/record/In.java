package teseract.record;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.zip.InflaterInputStream;
import org.jspecify.annotations.Nullable;

/** Reads what {@link Out} wrote. Anything that makes no sense is an {@link IllegalArgumentException}. */
public final class In {
	private static final int PIECE = 1 << 16;

	private ByteBuffer from;
	/** Where the rest comes from, if not all of it is in {@link #from}, and how many bytes that may be at most. */
	private final @Nullable InputStream more;
	private long left;

	public In(byte[] bytes) {
		from = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
		more = null;
	}

	private In(ByteBuffer from) {
		this.from = from;
		more = null;
	}

	/** Unpacks what {@link Out#packed} made, piece by piece, so that the whole is never in the memory. A few bytes can claim to be any size, so there is a limit. */
	static In packed(byte[] bytes, int first, long largest) {
		return new In(new InflaterInputStream(new ByteArrayInputStream(bytes, first, bytes.length - first)), largest);
	}

	private In(InputStream more, long largest) {
		from = ByteBuffer.allocate(0).order(ByteOrder.LITTLE_ENDIAN);
		this.more = more;
		left = largest;
	}

	private ByteBuffer have(int size) {
		if (more != null && size > from.remaining() && size <= from.remaining() + left) fill(more, size);
		if (size < 0 || from.remaining() < size) throw new IllegalArgumentException("the bytes end too early");
		return from;
	}

	private void fill(InputStream more, int size) {
		int before = from.remaining();
		byte[] next = new byte[Math.max(size, PIECE)];
		from.get(next, 0, before);
		try {
			int count = more.readNBytes(next, before, (int) Math.min(next.length - before, left));
			left -= count;
			from = ByteBuffer.wrap(next, 0, before + count).order(ByteOrder.LITTLE_ENDIAN);
		} catch (IOException e) {
			throw new IllegalArgumentException("it cannot be unpacked", e);
		}
	}

	public boolean hasMore() {
		if (!from.hasRemaining() && more != null && left > 0) fill(more, 1);
		return from.hasRemaining();
	}

	public int small() {
		int number = 0;
		for (int shift = 0; shift < 35; shift += 7) {
			byte next = have(1).get();
			number |= (next & 0x7F) << shift;
			if (next >= 0) return number;
		}
		throw new IllegalArgumentException("a number is too long");
	}

	/** How many things follow, each at least {@code least} bytes long. */
	public int count(int least) {
		int count = small();
		if (count < 0 || (long) count * least > from.remaining() + left) throw new IllegalArgumentException("a list is too long");
		return count;
	}

	public int one() {
		return have(1).get() & 0xFF;
	}

	public long whole() {
		return have(8).getLong();
	}

	public double exact() {
		return have(8).getDouble();
	}

	public float rough() {
		return have(4).getFloat();
	}

	public UUID uuid() {
		return new UUID(whole(), whole());
	}

	public byte[] bytes() {
		return bytes(Integer.MAX_VALUE);
	}

	/** At most so many. */
	byte[] bytes(int most) {
		int size = small();
		if (size > most) throw new IllegalArgumentException("it is too large");
		byte[] bytes = new byte[size < 0 || size > from.remaining() + left ? 0 : size];
		have(size).get(bytes);
		return bytes;
	}

	/** The next bytes with their length before them, to be read on their own. Nothing is copied. Only if all of it is in the memory. */
	In part() {
		int size = small();
		ByteBuffer all = have(size);
		In part = new In(all.slice(all.position(), size).order(ByteOrder.LITTLE_ENDIAN));
		all.position(all.position() + size);
		return part;
	}

	public byte[] rest() {
		byte[] bytes = new byte[from.remaining()];
		from.get(bytes);
		return bytes;
	}

	public String text() {
		return new String(bytes(), StandardCharsets.UTF_8);
	}
}
