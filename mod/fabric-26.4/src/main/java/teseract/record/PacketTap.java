package teseract.record;

import java.util.Iterator;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.jspecify.annotations.Nullable;

/**
 * Keeps the bytes of a packet from the moment the network's thread has read it until the game's thread handles it. Both see the packets in the
 * same order. Some are handled at once by the network's thread and never come here again; they are passed over.
 */
public final class PacketTap {
	private record Tapped(Object packet, byte[] bytes) {}

	private final Queue<Tapped> waiting = new ConcurrentLinkedQueue<>();
	private volatile boolean open;

	/** The one for this game's connection. */
	public static final PacketTap GAME = new PacketTap();

	public boolean isOpen() {
		return open;
	}

	void open() {
		open = true;
	}

	void close() {
		open = false;
		waiting.clear();
	}

	/** On the network's thread. */
	public void read(Object packet, byte[] bytes) {
		if (open) waiting.add(new Tapped(packet, bytes));
	}

	/** On the game's thread. Null if the packet was read before the tap was opened. */
	byte @Nullable [] take(Object packet) {
		int before = 0;
		boolean found = false;
		for (Iterator<Tapped> all = waiting.iterator(); all.hasNext() && !found; before++) found = all.next().packet == packet;
		if (!found) return null;
		while (--before > 0) waiting.poll();
		Tapped tapped = waiting.poll();
		return tapped == null ? null : tapped.bytes;
	}
}
