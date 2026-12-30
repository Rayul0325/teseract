package teseract.replay;

import com.mojang.logging.LogUtils;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongConsumer;
import net.minecraft.client.Minecraft;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import teseract.core.Core;
import teseract.link.CoreFailure;
import teseract.record.PointCopy;
import teseract.record.WorldCopy;

/**
 * Restart points by the way: where the recording has none, the user's game keeps the state of the world while it plays or runs through it, and gives it to the core. Whoever comes near that place again
 * is there at once. Recordings from before, and places where a point was left out, get theirs like this. A hidden game makes points in another way, see {@link Points}.
 *
 * <p>Only on the game's thread. There is one at a time, and the next one only when the core has saved it.
 */
final class Passing {
	private static final Logger LOG = LogUtils.getLogger();
	/** No point within so many ticks of another one or of a start. */
	static int apart = 450;
	/** While somebody looks, the copying of the land takes so long in each tick. */
	private static final long SOME = 1_000_000;
	private static final int TRIES = 3;

	private final Minecraft game;
	private final Stage stage;
	private final UUID recording;
	/** Told of each new one. */
	private final LongConsumer made;
	private final AtomicLong bytes = new AtomicLong();
	/** Ends by itself when there is nothing to do. */
	private final ThreadPoolExecutor behind = new ThreadPoolExecutor(1, 1, 5, TimeUnit.SECONDS, new LinkedBlockingQueue<>(),
			work -> Thread.ofPlatform().daemon().name("teseract-point").priority(Thread.NORM_PRIORITY - 1).unstarted(work));
	private @Nullable PointCopy point;
	/** The one that is on its way to the core. */
	private @Nullable PointCopy sent;
	private int failures;

	Passing(Minecraft game, Stage stage, UUID recording, LongConsumer made) {
		this.game = game;
		this.stage = stage;
		this.recording = recording;
		this.made = made;
		behind.allowCoreThreadTimeOut(true);
	}

	/** Before the next tick runs, if the recording can be entered there. {@code starts} are the places that it has. */
	void before(List<Long> starts) {
		if (sent != null && sent.isDropped()) {
			sent = null;
			failures++;
		}
		if (point != null || sent != null || failures >= TRIES || !PointCopy.isPossible()) return;
		long tick = stage.tick();
		for (long one : starts) if (Math.abs(one - tick) < apart) return;
		int instead = WorldCopy.oneInstead(java.util.Objects.requireNonNull(game.level));
		if (instead > 1) for (long one : starts) if (Math.abs(one - tick) < (long) apart * instead) return;
		try {
			point = new PointCopy(tick, java.util.Objects.requireNonNull(game.level), stage.copy(true), stage::isNobody, new PointCopy.Behind() {
				@Override
				public boolean hasRoom() {
					return bytes.get() < 16 << 20;
				}

				@Override
				public boolean add(long size, Runnable work) {
					bytes.addAndGet(size);
					behind.execute(() -> {
						try {
							work.run();
						} finally {
							bytes.addAndGet(-size);
						}
					});
					return true;
				}
			}, one -> one.begin(), body -> give(tick, body));
		} catch (Throwable e) {
			failed(e);
		}
	}

	/** After each tick. {@code seen}: somebody looks at it, so this must not take long. */
	void after(boolean seen) {
		if (point == null || !point.ticked(game.level, seen ? SOME : Long.MAX_VALUE / 2)) return;
		sent = point;
		point = null;
	}

	/** The world is another one now, or there is none any more. */
	void drop() {
		if (point != null) point.drop();
		point = null;
	}

	/** On the other thread. */
	private void give(long tick, byte[] body) {
		Core.client().keepRestartPoint(recording, tick, body).whenComplete((_, failure) -> game.execute(() -> {
			sent = null;
			if (failure == null) {
				failures = 0;
				made.accept(tick);
			} else if (!isLinkGone(failure)) failed(failure);
		}));
	}

	private static boolean isLinkGone(Throwable failure) {
		Throwable why = failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure;
		return why instanceof CoreFailure core && core.code().equals(CoreFailure.NO_LINK);
	}

	private void failed(Throwable why) {
		failures++;
		LOG.debug("No restart point here", Unsaid.of(why));
	}
}
