package teseract.link;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * What the core does not have safely yet of one recording. Plain bookkeeping without threads or clocks, the same as
 * {@code Outbox} in {@code recording.rs}.
 */
final class Outbox {
	/** What a step costs besides its body. */
	static final int STEP = 256;
	static final int PIECE = 1 << 20;

	record Step(RecordingEvent event, ByteBuffer body) {}

	final UUID recordingId;
	private final long limit;
	private final int piece;
	private final ArrayDeque<Step> unsent = new ArrayDeque<>();
	/** Sent and not acknowledged. */
	private final ArrayDeque<Step> sent = new ArrayDeque<>();
	/** The number of the first step that is kept. */
	private long first;
	private long bytes;
	/** The last step is in: nothing may follow. */
	private boolean closed;

	Outbox(UUID recordingId, long limit, int piece) {
		this.recordingId = recordingId;
		this.limit = limit;
		this.piece = piece;
	}

	/**
	 * Adds a step with its whole body, cut into pieces that stay together. False if the memory is used up: then the
	 * recording has ended here, with a last step that says so. Steps after the last one are ignored.
	 */
	boolean push(RecordingEvent event, ByteBuffer body, long now) {
		if (closed) return true;
		int size = body.remaining();
		long cost = size + Math.max(1, Math.ceilDiv(size, piece)) * (long) STEP;
		// The last step always fits, or the recording could never end.
		if (!event.isLast() && bytes + cost > limit) {
			add(new RecordingEvent.Stopped(now, Actor.HUMAN, false), ByteBuffer.wrap(Wire.NOTHING));
			closed = true;
			return false;
		}
		if (event.canBeCut() && size > piece) {
			for (int at = 0; at < size; at += piece) {
				int some = Math.min(piece, size - at);
				add(event.withMore(at + some < size), body.slice(body.position() + at, some));
			}
		} else {
			add(event.withMore(false), body.slice());
		}
		closed = event.isLast();
		return true;
	}

	private void add(RecordingEvent event, ByteBuffer body) {
		bytes += body.remaining() + STEP;
		unsent.add(new Step(event, body));
	}

	/** The next step to send. It stays in the outbox. */
	Link.@Nullable Out nextUnsent() {
		Step step = unsent.poll();
		if (step == null) return null;
		long seq = first + sent.size();
		sent.add(step);
		return new Link.Out(new ToCore.Recording(recordingId, seq, step.event()), step.body());
	}

	/** {@code recording_ack}, also as the answer to {@code recording_continue}, where {@code resend} counts as true. */
	void acked(long next, boolean resend) {
		while (first < next) {
			Step step = sent.isEmpty() ? unsent.poll() : sent.poll();
			if (step == null) break;
			bytes -= step.body().remaining() + STEP;
			first++;
		}
		if (resend) while (!sent.isEmpty()) unsent.addFirst(sent.removeLast());
	}

	/** {@code recording_ended}: the core has everything it will ever take. */
	void ended() {
		acked(Long.MAX_VALUE, false);
		closed = true;
	}

	/** Everything is safe, the last step included. */
	boolean isDone() {
		return closed && sent.isEmpty() && unsent.isEmpty();
	}

	boolean isClosed() {
		return closed;
	}

	long bytes() {
		return bytes;
	}
}
