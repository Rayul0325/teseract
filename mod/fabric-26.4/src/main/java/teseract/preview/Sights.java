package teseract.preview;

import java.util.ArrayDeque;
import java.util.Queue;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import org.jspecify.annotations.Nullable;
import teseract.core.Core;
import teseract.link.Facts;
import teseract.link.GameFault;
import teseract.link.Incoming;
import teseract.link.ToGame;
import teseract.replay.Replay;
import teseract.replay.Replays;
import teseract.worker.Worker;

/** Answers a {@code sight_request}: goes to the tick and says what is in the way there. Only in a hidden game. The world has to be there, but nobody waits for its picture. */
public final class Sights {
	private Sights() {}

	/** As for pictures: the core ends a game that says nothing for two minutes. */
	private static final long LONGEST_NANOS = 100_000_000_000L;

	private static final Queue<Order> waiting = new ArrayDeque<>();
	private static @Nullable Order now;

	/** Called once, in every game. */
	public static void begin() {
		if (!Worker.isActive()) return;
		Core.client().onRequest(ToGame.SightRequest.class, asked -> {
			waiting.add(new Order(asked));
			next();
		});
		ClientTickEvents.END_CLIENT_TICK.register(_ -> {
			if (now != null) now.look();
		});
	}

	/** The game breaks down with this in the middle of it. */
	public static void breaks(Throwable why) {
		if (now != null) now.fail(Replays.fault(why));
	}

	private static void next() {
		if (now != null) return;
		now = waiting.poll();
		if (now != null) now.start();
	}

	private static final class Order implements Replay.Driver {
		private final Incoming<ToGame.SightRequest> asked;
		private final ToGame.SightRequest want;
		private final Worker.Work work = Worker.work();
		private long since;
		private @Nullable Replay replay;
		private boolean over;

		Order(Incoming<ToGame.SightRequest> asked) {
			this.asked = asked;
			want = asked.message();
		}

		void start() {
			since = System.nanoTime();
			Replays.open(want.recordingId(), null).whenComplete((opened, failure) -> {
				if (over) return;
				if (failure != null) {
					fail(Replays.fault(failure));
					return;
				}
				replay = opened;
				opened.drive(this);
			});
		}

		/** Also while no frame is asked for: whether it still makes sense to go on. */
		void look() {
			if (asked.isCancelled()) fail(GameFault.internal("nobody wants to know any more"));
			else if (replay != null && Replays.current() != replay) fail(Replays.closed(replay));
			else if (System.nanoTime() - since > LONGEST_NANOS) fail(GameFault.internal("tick " + want.tick() + " was not reached after " + LONGEST_NANOS / 1_000_000_000 + " seconds"));
		}

		@Override
		public void frame(Replay replay, double seconds) {
			replay.show(want.tick());
			if (over || !replay.isShown()) return;
			try {
				Facts.SightDone done = new Facts.SightDone(replay.look(want.lines()));
				asked.reply(done);
				end();
			} catch (RuntimeException e) {
				fail(Replays.fault(e));
			}
		}

		private void fail(GameFault fault) {
			if (over) return;
			asked.fail(fault);
			end();
		}

		/** The recording stays open where it is: the next question is often about the same one. */
		private void end() {
			over = true;
			Replay left = replay;
			if (left != null && Replays.current() == left && left.isDrivenBy(this)) {
				left.playback().pause();
				left.playback().go(left.time());
				left.drive(null);
			}
			work.close();
			now = null;
			next();
		}
	}
}
