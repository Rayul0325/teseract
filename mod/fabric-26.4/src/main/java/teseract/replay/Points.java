package teseract.replay;

import com.mojang.logging.LogUtils;
import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import teseract.link.Incoming;
import teseract.link.ToCore;
import teseract.link.ToGame;
import teseract.worker.Worker;

/** One order of the core for restart points, in a hidden game. It plays the recording through without drawing it and sends a start state for each wanted tick. */
final class Points implements Replays.Task {
	private static final Logger LOG = LogUtils.getLogger();
	/** Pieces of this size let short messages through in between. */
	private static final int PIECE = 1 << 20;
	/** The core packs and saves more slowly than a game makes them. So much may wait for it. */
	private static final long WAITING = 8L << 20;

	private final Incoming<ToGame.MakeRestartPoints> order;
	private final List<Long> ticks;
	private final Replay replay;
	private final Worker.Work work;
	private final long since = System.nanoTime();
	private int next;
	private boolean over;
	/** The one that is being sent, and how much of it is. */
	private byte @Nullable [] body;
	private int sent;

	Points(Incoming<ToGame.MakeRestartPoints> order, Replay replay, Worker.Work work) {
		this.order = order;
		this.replay = replay;
		this.work = work;
		ticks = order.message().ticks();
	}

	/** Goes on for a while. True when nothing is left to do. */
	@Override
	public boolean work() {
		if (over) return true;
		if (order.isCancelled() || next == ticks.size()) {
			LOG.info("Made {} of {} restart points in {} ms", next, ticks.size(), (System.nanoTime() - since) / 1_000_000);
			end();
			return true;
		}
		try {
			long tick = ticks.get(next);
			if (body == null) {
				body = replay.restartPoint(tick);
				sent = 0;
				return false;
			}
			while (sent < body.length) {
				if (order.waiting() > WAITING) {
					Thread.sleep(2);
					return false;
				}
				int to = Math.min(body.length, sent + PIECE);
				order.send(new ToCore.RestartPoint(order.message().id(), tick, to < body.length), Arrays.copyOfRange(body, sent, to));
				sent = to;
			}
			body = null;
			next++;
			return false;
		} catch (Exception | OutOfMemoryError e) {
			// Nobody waits for them, so they must not end a game that others need.
			LOG.error("No restart point could be made", Unsaid.of(e));
			order.fail(Replays.fault(e));
			end();
			return true;
		}
	}

	/** Answers and lets go. */
	@Override
	public void end() {
		if (over) return;
		over = true;
		body = null;
		replay.forgetCopy();
		order.reply(null);
		work.close();
	}
}
