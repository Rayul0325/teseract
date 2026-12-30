package teseract.link;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** One connection after the first words. {@link CoreClient} makes a new one after every break. */
final class Link {
	private static final Logger LOG = LoggerFactory.getLogger("teseract");
	/** A core that leaves this much unread is taken for dead. */
	static final int QUEUE_LIMIT = 64 << 20;

	record Out(ToCore message, ByteBuffer body) {
		int bytes() {
			return body.remaining() + 256;
		}
	}

	interface Waiting {
		void answered(ToGame.Reply reply);

		void broken();
	}

	private final Wire wire;
	private final Supplier<@Nullable Out> recordings;
	private final Object lock = new Object();
	private final ArrayDeque<Out> queue = new ArrayDeque<>();
	private long queued;
	private boolean writing;
	/** A recording may have something to send. */
	private boolean look = true;
	/** Nothing more is sent. */
	private boolean closed;
	private long nextId = 1;
	private final Map<Long, Waiting> waiting = new HashMap<>();

	/** {@code recordings} gives the next step of a recording, if there is one; short messages always go first. */
	Link(Wire wire, Supplier<@Nullable Out> recordings) {
		this.wire = wire;
		this.recordings = recordings;
		Thread.ofPlatform().daemon().name("teseract-link-write").start(this::writeAll);
	}

	/** Queues a message and returns at once. False if the link is closed. */
	boolean send(ToCore message, ByteBuffer body) {
		if (body.remaining() > Wire.MAX_BODY) throw new IllegalArgumentException("a body of " + body.remaining() + " bytes");
		Out out = new Out(message, body);
		synchronized (lock) {
			if (closed) return false;
			if (queued > 0 && queued + out.bytes() > QUEUE_LIMIT) {
				// It stopped reading long ago.
				close();
				return false;
			}
			queue.add(out);
			queued += out.bytes();
			lock.notifyAll();
			return true;
		}
	}

	interface Make {
		ToCore with(long id);
	}

	/** Sends a request. Returns its id, or 0 if the link is closed. */
	long request(Make make, Waiting answer) {
		synchronized (lock) {
			if (closed) return 0;
			long id = nextId++;
			waiting.put(id, answer);
			return send(make.with(id), ByteBuffer.wrap(Wire.NOTHING)) ? id : 0;
		}
	}

	/** Nobody needs the answer any more. */
	void cancel(long id) {
		synchronized (lock) {
			if (waiting.containsKey(id)) send(new ToCore.Cancel(id), ByteBuffer.wrap(Wire.NOTHING));
		}
	}

	void answered(ToGame.Reply reply) {
		Waiting who;
		synchronized (lock) {
			who = waiting.remove(reply.id());
		}
		if (who != null) who.answered(reply);
	}

	/** An answer that cannot be read is no answer. */
	void unreadable(long id) {
		Waiting who;
		synchronized (lock) {
			who = waiting.remove(id);
		}
		if (who != null) who.broken();
	}

	/** There may be a step of a recording to send. */
	void look() {
		synchronized (lock) {
			look = true;
			lock.notifyAll();
		}
	}

	Wire.Message read() throws IOException {
		return wire.read();
	}

	private void writeAll() {
		while (true) {
			Out out;
			synchronized (lock) {
				while (!closed && queue.isEmpty() && !look) {
					try {
						lock.wait();
					} catch (InterruptedException e) {
						return;
					}
				}
				if (closed) return;
				out = queue.poll();
				if (out == null) look = false;
				writing = out != null;
			}
			if (out == null) {
				out = recordings.get();
				if (out == null) continue;
				synchronized (lock) {
					look = true;
				}
			}
			int bytes = out.bytes();
			try {
				JsonObject head = Json.write(out.message());
				wire.write(head, out.body().duplicate());
			} catch (RuntimeException e) {
				// A message that cannot be written as JSON, such as one with a number that is not a number.
				LOG.error("Could not send {}", out.message().getClass().getSimpleName(), e);
			} catch (IOException e) {
				// The core may have said something before it went. Reading goes on until its messages end.
				stopSending();
				return;
			}
			synchronized (lock) {
				if (writing) queued -= bytes;
				writing = false;
				lock.notifyAll();
			}
		}
	}

	private void stopSending() {
		synchronized (lock) {
			closed = true;
			queue.clear();
			lock.notifyAll();
		}
	}

	/** Bytes that the core has not taken yet. */
	long queued() {
		synchronized (lock) {
			return queued;
		}
	}

	/** Waits until everything queued was written. Not for the game's thread, except when the game quits. */
	void flush(long millis) {
		long until = System.nanoTime() + millis * 1_000_000;
		synchronized (lock) {
			while (!closed && (writing || !queue.isEmpty())) {
				long left = (until - System.nanoTime()) / 1_000_000;
				if (left <= 0) return;
				try {
					lock.wait(left);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					return;
				}
			}
		}
	}

	/** Ends the link at once, also a read that is waiting. */
	void close() {
		stopSending();
		wire.close();
	}

	/** Tells everybody who waits for an answer that none will come. */
	void broken() {
		Map<Long, Waiting> all;
		synchronized (lock) {
			all = Map.copyOf(waiting);
			waiting.clear();
		}
		all.values().forEach(Waiting::broken);
	}
}
