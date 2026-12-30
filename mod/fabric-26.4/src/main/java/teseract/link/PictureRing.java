package teseract.link;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.BitSet;

/**
 * The shared file that carries the pictures of a video. Open it with {@link CoreClient#openRing}. For every frame: take
 * a slot, put the picture in, and send {@code export_frame}. Always close it when the export ends in any way, or Windows
 * cannot delete the file: that is why it is mapped into an arena and not into a MappedByteBuffer.
 */
public final class PictureRing implements AutoCloseable {
	private static final ValueLayout.OfLong LONG = ValueLayout.JAVA_LONG_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
	private static final ValueLayout.OfInt INT = ValueLayout.JAVA_INT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);

	public final Facts.RingInfo info;
	private final Arena arena = Arena.ofShared();
	private final MemorySegment map;
	private final BitSet free = new BitSet();
	private final Runnable whenClosed;
	private int next;
	private int writing;
	private boolean lost, closed;

	PictureRing(Facts.RingInfo info, Runnable whenClosed) throws IOException {
		this.info = info;
		this.whenClosed = whenClosed;
		long picture = pictureBytes();
		if (info.slots() < 1 || info.width() < 1 || info.height() < 1 || info.pixelsAt() < 24 || info.pixelsAt() + picture > info.slotStep()
				|| info.firstSlot() < 16 || info.firstSlot() + info.slots() * info.slotStep() > info.fileSize())
			throw new IOException("the sizes of the picture file do not fit together");
		boolean fine = false;
		try (FileChannel channel = FileChannel.open(Path.of(info.path()), StandardOpenOption.READ, StandardOpenOption.WRITE)) {
			// Mapping more than there is would make the file longer instead of failing.
			if (channel.size() < info.fileSize()) throw new IOException("the picture file is too short");
			map = channel.map(FileChannel.MapMode.READ_WRITE, 0, info.fileSize(), arena);
			String magic = new String(map.asSlice(0, 8).toArray(ValueLayout.JAVA_BYTE), StandardCharsets.US_ASCII);
			if (!magic.equals("TSRFRAME") || map.get(LONG, 8) != info.generation()) throw new IOException("this is another picture file");
			fine = true;
		} finally {
			if (!fine) arena.close();
		}
		free.set(0, info.slots());
	}

	/** Bytes of one picture: red, green, blue and one to ignore for every pixel. */
	public long pictureBytes() {
		return (long) info.width() * info.height() * 4;
	}

	/**
	 * Waits for a slot that the core has copied out. The encoder sets the pace, so waiting is normal. -1 after {@code millis},
	 * and at once if the link broke or the ring was closed. The slot stays taken until the core frees it.
	 */
	public synchronized int take(long millis) throws InterruptedException {
		long until = System.nanoTime() + millis * 1_000_000;
		while (!closed && !lost && free.isEmpty()) {
			long left = (until - System.nanoTime()) / 1_000_000;
			if (left <= 0) return -1;
			wait(left);
		}
		if (closed || lost) return -1;
		// In turn, so that a slot rests as long as possible.
		int slot = free.nextSetBit(next);
		if (slot < 0) slot = free.nextSetBit(0);
		free.clear(slot);
		next = (slot + 1) % info.slots();
		return slot;
	}

	/** Copies a picture into a slot from {@link #take}. Any thread. False if the ring was closed meanwhile. */
	public boolean write(int slot, long frame, MemorySegment pixels) {
		synchronized (this) {
			if (closed) return false;
			writing++;
		}
		try {
			long start = info.firstSlot() + slot * info.slotStep();
			MemorySegment.copy(pixels, 0, map, start + info.pixelsAt(), pictureBytes());
			map.set(LONG, start, info.generation());
			map.set(LONG, start + 8, frame);
			map.set(INT, start + 16, info.width());
			map.set(INT, start + 20, info.height());
			return true;
		} finally {
			synchronized (this) {
				writing--;
				notifyAll();
			}
		}
	}

	/** The same from a buffer, from its position on. */
	public boolean write(int slot, long frame, ByteBuffer pixels) {
		return write(slot, frame, MemorySegment.ofBuffer(pixels));
	}

	/** Waits until the core has copied every picture out, as it must before the ring is closed after the last frame. */
	public synchronized boolean awaitAllFree(long millis) throws InterruptedException {
		long until = System.nanoTime() + millis * 1_000_000;
		while (!closed && !lost && free.cardinality() < info.slots()) {
			long left = (until - System.nanoTime()) / 1_000_000;
			if (left <= 0) return false;
			wait(left);
		}
		return !closed && !lost;
	}

	/** The link broke: this video ends here, and the core will ask for the rest with a new file. */
	public synchronized boolean isLost() {
		return lost;
	}

	synchronized void freed(int slot) {
		if (slot >= 0 && slot < info.slots()) free.set(slot);
		notifyAll();
	}

	synchronized void lost() {
		lost = true;
		notifyAll();
	}

	/** Lets go of the file at once. Waits for a {@link #write} that is running on another thread. */
	@Override
	public void close() {
		synchronized (this) {
			if (closed) return;
			closed = true;
			notifyAll();
			boolean interrupted = false;
			while (writing > 0) {
				try {
					wait();
				} catch (InterruptedException e) {
					interrupted = true;
				}
			}
			if (interrupted) Thread.currentThread().interrupt();
			arena.close();
		}
		whenClosed.run();
	}
}
