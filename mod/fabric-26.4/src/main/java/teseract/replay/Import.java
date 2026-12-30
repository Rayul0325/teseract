package teseract.replay;

import com.mojang.logging.LogUtils;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import teseract.core.Core;
import teseract.link.Actor;
import teseract.link.CoreFailure;
import teseract.link.Facts;
import teseract.link.GameFault;
import teseract.link.InStream;
import teseract.link.Incoming;
import teseract.link.RecordingEvent;
import teseract.link.RecordingOutbox;
import teseract.link.ToGame;
import teseract.record.Foreign;
import teseract.record.Retold;
import teseract.record.Settling;
import teseract.record.WorldCopy;
import teseract.worker.Worker;

/**
 * Makes a recording of ours out of one of another mod, in a hidden game. A thread of its own turns what the core has taken apart into the usual bodies ({@link Foreign}). They go to
 * the core, and at the same time into a replay, which plays them as it plays any recording. The summary is made from the world that comes out. So whatever the summary says is what
 * somebody will see later.
 */
final class Import implements Replays.Task, Tape.Source {
	private static final Logger LOG = LogUtils.getLogger();
	/** Bytes that may wait for the core's disk, and for the game that plays them. */
	private static final long FOR_CORE = 96L << 20, FOR_GAME = 48L << 20;
	/** The game draws a frame now and then, so that it is seen to live. */
	private static final long TURN = 200_000_000;
	private static final int ROWS = 20;
	/** From one restart point to the next, as while recording. The bodies begin at multiples of {@link #ROWS}. */
	private static final int POINTS_EVERY = 600;
	/** A larger one is left out: it must not be the reason why the core cannot keep up. */
	private static final int LARGEST_POINT = 64 << 20;
	/** The converter is not farther ahead of the game, or the core has forgotten where a point belongs. */
	private static final long AHEAD = 6000;

	private final Incoming<ToGame.ImportBegin> order;
	private final Worker.Work work;
	private final UUID id;
	private final InStream from, made = InStream.local();
	private final RecordingOutbox outbox;
	private final Foreign foreign;
	private final long since = System.nanoTime();
	private @Nullable Replay replay;
	private @Nullable Retold retold;
	/** The next tick to play, and the first one whose row is not sent. */
	private volatile long next;
	private long unsent;
	/** The last restart point, and the one that is being made, or -1. */
	private long lastPoint, point = -1;
	private boolean noPoints;
	private boolean over;
	/** All is converted. */
	private volatile boolean whole;
	private volatile @Nullable Throwable broken;

	Import(Incoming<ToGame.ImportBegin> order, Worker.Work work) {
		this.order = order;
		this.work = work;
		id = order.message().recordingId();
		from = Core.client().readImport(id);
		outbox = Core.client().record(id, new RecordingOutbox.Listener() {
			@Override
			public void full() {
				broken = new IllegalStateException("the core does not keep up");
			}

			@Override
			public void ended(Facts.RecordingState state) {
				if (!over) broken = new IllegalStateException("the core takes nothing more");
			}
		});
		OwnScreen screen = new OwnScreen();
		foreign = new Foreign(new Foreign.Out() {
			@Override
			public void start(long tick, byte[] body) throws InterruptedException {
				send(new RecordingEvent.StartState(tick), body);
				made.put(new Facts.StreamItem.StartState(tick), body);
			}

			@Override
			public void ticks(long from, long to, byte[] packets, byte[] own) throws InterruptedException {
				send(new RecordingEvent.Packets(from, to), packets);
				send(new RecordingEvent.OwnActions(from, to), own);
				made.put(new Facts.StreamItem.Packets(from, to), packets);
				made.put(new Facts.StreamItem.OwnActions(from, to), own);
			}
		}, screen::take);
	}

	/** What a replay wants to know about a recording that is not there yet. */
	Facts.ReplayInfo facts() {
		return new Facts.ReplayInfo(new Facts.RecordingInfo(id, 1, order.message().name(), Instant.now(), Integer.MAX_VALUE, "", "", "",
				Facts.WorldKind.SINGLEPLAYER, null, Facts.RecordingState.RECORDING, List.of(), null), List.of(0L), List.of());
	}

	/** Begins. */
	void plays(Replay replay) {
		this.replay = replay;
		outbox.add(new RecordingEvent.Started(order.message().name(), Facts.WorldKind.SINGLEPLAYER, null, Instant.now(), Actor.HUMAN), 0);
		Thread.ofPlatform().daemon().name("teseract-import").start(this::convert);
	}

	@Override
	public InStream open(long tick) {
		return made;
	}

	private void send(RecordingEvent event, byte[] body) throws InterruptedException {
		// A wide world alone may be more than the game should have waiting. If it has played all that is there, it needs what comes now to go on.
		while (outbox.bytes() > FOR_CORE || made.held() > FOR_GAME && next < foreign.ticks() || foreign.ticks() - next > AHEAD) {
			if (over) throw new InterruptedException();
			Thread.sleep(2);
		}
		if (!outbox.add(event, body, foreign.ticks())) throw new InterruptedException();
	}

	private void convert() {
		try {
			while (!over) {
				InStream.Item item = from.take(1_000);
				if (item != null) foreign.take(item.bytes());
				else if (from.isOver()) break;
			}
			foreign.end();
			whole = true;
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		} catch (RuntimeException e) {
			broken = new Senseless(e);
		} catch (Throwable e) {
			broken = e;
		} finally {
			from.close();
			made.finish();
		}
	}

	@Override
	public boolean work() {
		if (over) return true;
		try {
			if (order.isCancelled()) throw new Replays.CalledOff();
			long until = System.nanoTime() + TURN;
			while (System.nanoTime() < until) {
				Throwable broken = this.broken;
				if (broken != null) throw broken;
				if (point >= 0 || wantsPoint()) {
					if (!point()) return false;
				} else if (next < foreign.ticks()) {
					if (!replay.plays(next, this::ticked)) return false;
					next = replay.stage().tick();
				} else if (whole) {
					finish();
					return true;
				} else {
					Thread.sleep(2);
				}
			}
			return false;
		} catch (Throwable e) {
			if (!(e instanceof Replays.CalledOff)) LOG.error("A recording cannot be brought in", Unsaid.of(e));
			order.fail(e instanceof Senseless ? GameFault.damaged() : Replays.fault(e));
			end();
			Replays.close();
			return true;
		}
	}

	/** So that one can jump into the middle of it at once, as in a recording of our own. */
	private boolean wantsPoint() {
		long since = next - Math.max(lastPoint, replay.stage().startedAt());
		if (noPoints || next % ROWS != 0 || next == 0 || since < POINTS_EVERY || outbox.bytes() > FOR_CORE) return false;
		// Those of a very wide land are large, so there are fewer, as while recording.
		if (since < (long) POINTS_EVERY * WorldCopy.oneInstead(java.util.Objects.requireNonNull(Minecraft.getInstance().level))) return false;
		// Whatever is on its way there is followed until it has arrived.
		if (whole) replay.ends(foreign.ticks());
		else if (foreign.ticks() <= next + Settling.TICKS) return false;
		return next < foreign.ticks();
	}

	/** Goes on with one. False if there was not enough time. */
	private boolean point() throws Exception {
		if (point < 0) point = next;
		try {
			byte[] body = replay.restartPoint(point);
			if (body == null) return false;
			if (body.length > LARGEST_POINT) LOG.debug("No room for a restart point of {} bytes", body.length);
			else outbox.add(new RecordingEvent.RestartPoint(point), body, point);
			lastPoint = point;
		} catch (Replay.NoPoint e) {
			LOG.warn("No restart points in what is brought in", Unsaid.of(e));
			noPoints = true;
		}
		point = -1;
		next = replay.stage().tick();
		return true;
	}

	private void ticked(long tick) {
		Minecraft game = Minecraft.getInstance();
		if (retold == null) retold = new Retold(replay.stage().start().selfUuid());
		retold.tick(tick, game.level, replay.stage().recorder());
		if (tick - unsent + 1 >= ROWS) rows(tick);
	}

	private void rows(long last) {
		if (retold == null || last < unsent) return;
		outbox.add(new RecordingEvent.Summary(unsent, last), retold.take(), last);
		unsent = last + 1;
	}

	private void finish() {
		rows(next - 1);
		if (next == 0) throw new IllegalStateException("nothing happens in it");
		outbox.add(new RecordingEvent.Stopped(next, Actor.HUMAN, true), next);
		LOG.info("Brought in {} ticks in {} ms", next, (System.nanoTime() - since) / 1_000_000);
		order.reply(new Answer(foreign.without()));
		end();
		Replays.close();
	}

	/** The file is the reason, and not this game. */
	private static final class Senseless extends Exception {
		Senseless(Throwable why) {
			super(why);
		}
	}

	private record Answer(List<Facts.NotBrought> without) {}

	@Override
	public void end() {
		if (over) return;
		over = true;
		if (retold != null) retold.close();
		made.close();
		from.close();
		// Whoever ended it otherwise has answered already.
		order.fail(Replays.fault(new Replays.CalledOff()));
		work.close();
	}
}
