package teseract.link;

import java.nio.ByteBuffer;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * A recording on its way to the core. {@link #add} may be called by any thread, also the game's: it puts the step into
 * a list and returns. Steps are kept until the core has them on the disk, also while no core is there, and go out again after
 * a break. Made by {@link CoreClient#record}.
 */
public final class RecordingOutbox {
	/** Told on the game's thread. */
	public interface Listener {
		/** The core was away or slow for so long that the memory is used up. The recording has ended; tell the player. */
		void full();

		/** The core closed the recording and takes nothing more. Stop, and tell the player unless you had stopped it already. */
		void ended(Facts.RecordingState state);
	}

	final Listener listener;
	private final CoreClient client;
	private final Outbox box;
	private @Nullable Link link;
	/** The core has not said yet where to go on. */
	private boolean asking;

	RecordingOutbox(CoreClient client, UUID recordingId, long limit, Listener listener) {
		this.client = client;
		this.listener = listener;
		box = new Outbox(recordingId, limit, Outbox.PIECE);
	}

	public UUID recordingId() {
		return box.recordingId;
	}

	/** A step without a body. {@code now} is the present tick, for the last step if the memory is full. */
	public boolean add(RecordingEvent event, long now) {
		return add(event, Wire.NOTHING, now);
	}

	/**
	 * Adds a step with its whole body, however large (up to 256 MB). The array now belongs to the outbox: do not change it.
	 * False if there was no room; the recording is over then and {@link Listener#full} is called too.
	 */
	public boolean add(RecordingEvent event, byte[] body, long now) {
		boolean fits;
		Link link;
		synchronized (this) {
			fits = box.push(event, ByteBuffer.wrap(body), now);
			link = this.link;
		}
		if (link != null) link.look();
		if (!fits) client.deliver(listener::full);
		return fits;
	}

	/** Bytes kept at the moment. */
	public synchronized long bytes() {
		return box.bytes();
	}

	/** The last step was added, or the recording ended in another way. Nothing can follow. */
	public synchronized boolean isClosed() {
		return box.isClosed();
	}

	/** Everything is safely in the core, the last step included. */
	public synchronized boolean isDone() {
		return box.isDone();
	}

	/** A link is there. {@code fresh}: the core cannot know this recording yet, so there is nothing to ask. */
	synchronized void linked(Link link, boolean fresh) {
		this.link = link;
		asking = !fresh;
		if (asking) link.send(new ToCore.RecordingContinue(box.recordingId), ByteBuffer.wrap(Wire.NOTHING));
		else link.look();
	}

	synchronized void unlinked() {
		link = null;
	}

	synchronized Link.@Nullable Out next(Link asks) {
		return link == asks && !asking ? box.nextUnsent() : null;
	}

	synchronized void acked(Link from, long next, boolean resend) {
		if (link != from) return;
		box.acked(next, resend || asking);
		asking = false;
		from.look();
	}

	synchronized void ended() {
		box.ended();
	}
}
