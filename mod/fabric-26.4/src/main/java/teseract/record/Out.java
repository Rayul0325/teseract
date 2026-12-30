package teseract.record;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;
import java.util.zip.Deflater;
import org.jspecify.annotations.Nullable;

/** Bytes that grow. Numbers are little-endian; a "small number" takes 7 bits a byte, lowest first. */
public final class Out {
	/** So much is packed at once. */
	private static final int PIECE = 1 << 20;

	private ByteBuffer to;
	private @Nullable Deflater packer;
	private @Nullable ByteArrayOutputStream packed;
	/** What may still come before it is packed, and how large it may be then. */
	private long left, most;

	/** More than anybody could play again. */
	static final class TooLarge extends IllegalStateException {
		TooLarge() {
			super("it is too large");
		}
	}

	public Out(int room) {
		to = ByteBuffer.allocate(room).order(ByteOrder.LITTLE_ENDIAN);
	}

	/** Packs everything after {@code first} with Deflate as it comes, so that the whole is never in the memory. {@link #size} tells nothing then. At most {@code largest} before and {@code most} after it. */
	static Out packed(long largest, long most, byte... first) {
		Out out = new Out(PIECE + (PIECE >> 2));
		out.left = largest;
		out.most = most;
		out.packer = new Deflater(Deflater.BEST_SPEED);
		out.packed = new ByteArrayOutputStream(PIECE);
		out.packed.writeBytes(first);
		return out;
	}

	boolean isPacked() {
		return packer != null;
	}

	private void pack(Deflater packer, ByteArrayOutputStream packed) {
		left -= to.position();
		if (left < 0) throw new TooLarge();
		packer.setInput(to.array(), 0, to.position());
		byte[] piece = new byte[1 << 16];
		while (!packer.needsInput()) packed.write(piece, 0, packer.deflate(piece));
		if (packed.size() > most) throw new TooLarge();
		to.clear();
	}

	private ByteBuffer room(int size) {
		if (packer != null && packed != null && to.position() >= PIECE) pack(packer, packed);
		if (to.remaining() < size) {
			long wanted = Math.max(to.capacity() * 2L, to.position() + (long) size);
			byte[] larger = Arrays.copyOf(to.array(), (int) Math.min(wanted, Integer.MAX_VALUE - 16));
			to = ByteBuffer.wrap(larger).order(ByteOrder.LITTLE_ENDIAN).position(to.position());
		}
		return to;
	}

	public Out small(int number) {
		ByteBuffer room = room(5);
		while ((number & ~0x7F) != 0) {
			room.put((byte) (number | 0x80));
			number >>>= 7;
		}
		room.put((byte) number);
		return this;
	}

	public Out one(int number) {
		room(1).put((byte) number);
		return this;
	}

	public Out whole(long number) {
		room(8).putLong(number);
		return this;
	}

	public Out exact(double number) {
		room(8).putDouble(number);
		return this;
	}

	public Out rough(float number) {
		room(4).putFloat(number);
		return this;
	}

	public Out uuid(UUID id) {
		return whole(id.getMostSignificantBits()).whole(id.getLeastSignificantBits());
	}

	/** With its length before it. */
	public Out bytes(byte[] bytes) {
		small(bytes.length);
		return raw(bytes);
	}

	public Out raw(byte[] bytes) {
		room(bytes.length).put(bytes);
		return this;
	}

	/** Everything from {@code from} on. */
	Out raw(byte[] bytes, int from) {
		while (from < bytes.length) {
			int size = Math.min(PIECE >> 3, bytes.length - from);
			room(size).put(bytes, from, size);
			from += size;
		}
		return this;
	}

	public Out text(String text) {
		return bytes(text.getBytes(StandardCharsets.UTF_8));
	}

	public int size() {
		return to.position();
	}

	public byte[] take() {
		if (packer != null && packed != null) {
			pack(packer, packed);
			packer.finish();
			byte[] piece = new byte[1 << 16];
			while (!packer.finished()) packed.write(piece, 0, packer.deflate(piece));
			packer.end();
			if (packed.size() > most) throw new TooLarge();
			return packed.toByteArray();
		}
		return to.position() == to.capacity() ? to.array() : Arrays.copyOf(to.array(), to.position());
	}
}
