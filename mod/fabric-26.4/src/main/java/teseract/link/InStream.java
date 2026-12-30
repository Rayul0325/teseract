package teseract.link;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * A recording or a resource pack on its way from the core. Take the items one after the other, from any one thread. The core
 * sends only about as much ahead as {@link #WINDOW}, so a reader that is slow or pauses costs no memory. Close it
 * to stop, for example before a jump, and open a new one.
 */
public final class InStream implements AutoCloseable {
	/** Bytes that may be here or on their way without having been taken. */
	static final long WINDOW = 32 << 20;
	private static final long STEP = 4 << 20;

	/** {@code bytes} is the whole body of the item; only a pack comes in pieces, each with its {@code offset}. */
	public record Item(Facts.StreamItem what, byte[] bytes) {}

	final long number;
	private final @Nullable Link link;
	private final Runnable whenClosed;
	private final boolean pieces;
	private final ArrayDeque<Item> ready = new ArrayDeque<>();
	private final List<byte[]> parts = new ArrayList<>();
	private long packAt = -1;
	/** Bytes that are here: complete items and the one being put together. */
	private long held, partial;
	/** What the core may still send. Can go below zero by one piece. */
	private long credit = WINDOW;
	private boolean over;
	private @Nullable CoreFailure failure;

	InStream(long number, @Nullable Link link, boolean pieces, Runnable whenClosed) {
		this.number = number;
		this.link = link;
		this.pieces = pieces;
		this.whenClosed = whenClosed;
	}

	/** One that is filled in this game, with {@link #put} and {@link #finish}. */
	public static InStream local() {
		return new InStream(0, null, false, () -> {});
	}

	/** Adds a whole item to a {@link #local} one. */
	public void put(Facts.StreamItem what, byte[] bytes) {
		arrived(new ToGame.StreamData(number, what, false), bytes);
	}

	/** The last item was put into a {@link #local} one. */
	public void finish() {
		ended(null);
	}

	/** Bytes that wait here to be taken. */
	public synchronized long held() {
		return held;
	}

	/** The next item if it is here already, or null. Ask {@link #isOver} whether more will come. */
	public synchronized @Nullable Item poll() throws CoreFailure {
		Item item = ready.poll();
		if (item == null) {
			if (failure != null) throw failure;
			return null;
		}
		held -= item.bytes().length;
		topUp();
		return item;
	}

	/** Waits for the next item. Null after the last one, or when {@code millis} have passed. Never on the game's thread. */
	public synchronized @Nullable Item take(long millis) throws CoreFailure, InterruptedException {
		long until = System.nanoTime() + millis * 1_000_000;
		while (ready.isEmpty() && !over) {
			long left = (until - System.nanoTime()) / 1_000_000;
			if (left <= 0) return null;
			wait(left);
		}
		return poll();
	}

	/** Everything was sent and taken, or the stream broke, or it was closed. */
	public synchronized boolean isOver() {
		return over && ready.isEmpty();
	}

	@Override
	public void close() {
		synchronized (this) {
			boolean first = !over;
			over = true;
			failure = null;
			ready.clear();
			parts.clear();
			notifyAll();
			if (first && link != null) link.send(new ToCore.StreamClose(number), java.nio.ByteBuffer.wrap(Wire.NOTHING));
		}
		whenClosed.run();
	}

	synchronized void arrived(ToGame.StreamData data, byte[] body) {
		if (over) return;
		credit -= body.length;
		held += body.length;
		Facts.StreamItem what = data.item();
		if (pieces) {
			// All pieces of a pack may name the offset of the first one.
			long offset = what instanceof Facts.StreamItem.Pack(long at) ? at : 0;
			if (packAt >= 0 && offset < packAt) offset = packAt;
			packAt = offset + body.length;
			ready.add(new Item(new Facts.StreamItem.Pack(offset), body));
			if (!data.more()) packAt = -1;
		} else if (data.more()) {
			parts.add(body);
			partial += body.length;
		} else {
			ready.add(new Item(what, whole(body)));
		}
		topUp();
		notifyAll();
	}

	private byte[] whole(byte[] last) {
		if (parts.isEmpty()) return last;
		byte[] all = new byte[Math.toIntExact(partial + last.length)];
		int at = 0;
		parts.add(last);
		for (byte[] part : parts) {
			System.arraycopy(part, 0, all, at, part.length);
			at += part.length;
		}
		parts.clear();
		partial = 0;
		return all;
	}

	private void topUp() {
		if (over || link == null) return;
		long more = WINDOW - credit - held;
		// One item may be larger than the window. If nothing else is here, it must get through all the same.
		if (more < STEP && credit <= Outbox.PIECE && ready.isEmpty()) more = STEP;
		if (more < STEP) return;
		credit += more;
		link.send(new ToCore.StreamCredit(number, more), java.nio.ByteBuffer.wrap(Wire.NOTHING));
	}

	synchronized void ended(@Nullable CoreFailure why) {
		if (over) return;
		over = true;
		failure = why;
		parts.clear();
		notifyAll();
	}
}
