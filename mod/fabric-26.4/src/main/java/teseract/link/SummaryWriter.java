package teseract.link;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Writes the body of a {@code summary} step. One tick: {@link #tick}, then {@link #entity} for everything that is there. A changed
 * block: {@link #block}, but not between a tick and its entities. {@link #take} gives the bytes and starts anew. Not for
 * more than one thread.
 */
public final class SummaryWriter {
	public enum Weather { CLEAR, RAIN, THUNDER }

	public enum Kind { PLAYER, MOB, OTHER }

	private ByteBuffer out = ByteBuffer.allocate(16 << 10).order(ByteOrder.LITTLE_ENDIAN);
	private int countAt = -1;

	/** {@code timeOfDay} is the tick within the day. */
	public SummaryWriter tick(long tick, UUID recorder, double eyeX, double eyeY, double eyeZ, double yaw, double pitch, String dimension,
			int timeOfDay, Weather weather) {
		room(1 + 8 + 16 + 5 * 8 + 4 + 1 + 4).put((byte) 1).putLong(tick);
		uuid(recorder);
		out.putDouble(eyeX).putDouble(eyeY).putDouble(eyeZ).putDouble(yaw).putDouble(pitch);
		text(dimension);
		room(9).putInt(timeOfDay).put((byte) weather.ordinal());
		countAt = out.position();
		out.putInt(0);
		return this;
	}

	/** Someone who is there in the tick begun last. */
	public SummaryWriter entity(UUID uuid, Kind kind, String type, String name, double x, double y, double z, double yaw, double pitch,
			double headYaw, double height, double eyeHeight) {
		if (countAt < 0) throw new IllegalStateException("an entity without a tick");
		room(17);
		uuid(uuid);
		out.put((byte) kind.ordinal());
		text(type);
		text(name);
		room(8 * 8).putDouble(x).putDouble(y).putDouble(z).putDouble(yaw).putDouble(pitch).putDouble(headYaw).putDouble(height).putDouble(eyeHeight);
		out.putInt(countAt, out.getInt(countAt) + 1);
		return this;
	}

	/** A block changed to {@code block}, such as {@code minecraft:air}. */
	public SummaryWriter block(long tick, int x, int y, int z, String block) {
		countAt = -1;
		room(1 + 8 + 12).put((byte) 2).putLong(tick).putInt(x).putInt(y).putInt(z);
		text(block);
		return this;
	}

	public boolean isEmpty() {
		return out.position() == 0;
	}

	public byte[] take() {
		byte[] bytes = new byte[out.position()];
		out.get(0, bytes);
		out.clear();
		countAt = -1;
		return bytes;
	}

	private ByteBuffer room(int size) {
		if (out.remaining() < size) out = ByteBuffer.allocate(Math.max(out.capacity() * 2, out.position() + size)).order(ByteOrder.LITTLE_ENDIAN).put(out.flip());
		return out;
	}

	/** The bytes in the order they are written in. */
	private void uuid(UUID id) {
		out.putLong(Long.reverseBytes(id.getMostSignificantBits())).putLong(Long.reverseBytes(id.getLeastSignificantBits()));
	}

	/** Real UTF-8 with a 2-byte length. A name too long for that is cut at a whole letter. */
	private void text(String text) {
		byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
		int size = utf8.length;
		if (size > 0xFFFF) for (size = 0xFFFF; (utf8[size] & 0xC0) == 0x80;) size--;
		room(2 + size).putShort((short) size).put(utf8, 0, size);
	}
}
