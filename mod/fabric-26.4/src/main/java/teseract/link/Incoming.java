package teseract.link;

import com.google.gson.JsonElement;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;

/**
 * A request of the core. Answer it once, now or later, from any thread, with {@link #reply} or {@link #fail}. If the
 * link breaks first, the answer goes nowhere, which is right: the next core did not ask.
 */
public final class Incoming<M extends ToGame.Request> {
	private final Link link;
	private final M message;
	private final byte[] body;
	private final AtomicBoolean answered = new AtomicBoolean();
	private final Runnable whenAnswered;
	private volatile boolean cancelled;
	private @Nullable Runnable whenCancelled;

	Incoming(Link link, M message, byte[] body, Runnable whenAnswered) {
		this.link = link;
		this.message = message;
		this.body = body;
		this.whenAnswered = whenAnswered;
	}

	public M message() {
		return message;
	}

	public byte[] body() {
		return body;
	}

	/** Sends something that belongs to this request, such as a {@code preview_picture}. False if the link is gone. */
	public boolean send(ToCore part, byte[] body) {
		return link.send(part, ByteBuffer.wrap(body));
	}

	/**
	 * Bytes that this game has sent and the core has not taken yet, of everything. Whoever sends a lot looks here first: if more than 64 MB wait, the link
	 * takes the core for dead and ends.
	 */
	public long waiting() {
		return link.queued();
	}

	/** {@code result} is a record or a JSON element; null becomes an empty object. */
	public void reply(@Nullable Object result) {
		JsonElement json = result == null ? null : result instanceof JsonElement ready ? ready : Json.GSON.toJsonTree(result);
		answer(new ToCore.Reply(message.id(), json, null));
	}

	public void fail(GameFault fault) {
		answer(new ToCore.Reply(message.id(), null, fault));
	}

	private void answer(ToCore.Reply reply) {
		if (!answered.compareAndSet(false, true)) return;
		whenAnswered.run();
		link.send(reply, ByteBuffer.wrap(Wire.NOTHING));
	}

	/** The core no longer needs the result, or is gone. Stop early if you can, and answer anyway. */
	public boolean isCancelled() {
		return cancelled;
	}

	/** Runs on the link's thread when the core no longer needs the result, at once if that has happened already. */
	public void onCancel(Runnable action) {
		synchronized (this) {
			whenCancelled = action;
			if (!cancelled) return;
		}
		action.run();
	}

	void cancel() {
		Runnable action;
		synchronized (this) {
			if (cancelled) return;
			cancelled = true;
			action = whenCancelled;
		}
		if (action != null) action.run();
	}
}
