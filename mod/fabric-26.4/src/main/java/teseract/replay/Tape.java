package teseract.replay;

import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import teseract.link.CoreFailure;
import teseract.link.Facts;
import teseract.link.InStream;
import teseract.record.Bodies;
import teseract.record.StartState;

/**
 * The data of a recording, tick by tick, read ahead by a thread of its own. It holds a limited amount, however long the recording is: what lies ahead,
 * and what was played since the last start state, so that going back a little asks nobody. A start state is kept as it came: that of a wide view has some
 * hundred MB when it is unpacked, and whoever builds the world from it takes it apart.
 */
final class Tape implements AutoCloseable {
	private static final Logger LOG = LoggerFactory.getLogger("teseract");
	/** Bytes before they are taken apart. One piece may go over it. */
	static final long AHEAD = 24L << 20, KEPT = 64L << 20;
	/** The recorder puts a second or so into one piece. A damaged number could be anything. */
	private static final long LONGEST = 100_000;

	/** Opens the stream that begins with the best start at or before a tick. */
	interface Source {
		InStream open(long tick);
	}

	/** What belongs before one tick. {@code start} is there if the world begins anew here. {@code first}: a body of the recording begins here, so it can be entered at this tick. */
	record Slice(@Nullable StartState start, List<byte[]> packets, List<Bodies.Own> own, boolean first) {
		static final Slice NOTHING = new Slice(null, List.of(), List.of(), false);
	}

	/** Either a start state, then {@code from} is its tick and {@code to} the one before, or a few ticks. */
	private static final class Piece {
		final long from, to, size;
		final byte @Nullable [] body;
		/** The body, read before somebody asks. Can be taken once. */
		private @Nullable StartState start;
		final List<List<byte[]>> packets;
		final List<List<Bodies.Own>> own;

		Piece(long from, long to, List<List<byte[]>> packets, List<List<Bodies.Own>> own, long size) {
			this.from = from;
			this.to = to;
			this.packets = packets;
			this.own = own;
			this.size = size;
			body = null;
		}

		Piece(long tick, byte[] body) {
			from = tick;
			to = tick - 1;
			this.body = body;
			size = body.length;
			start = StartState.read(body);
			packets = List.of();
			own = List.of();
		}

		boolean isStart() {
			return body != null;
		}

		StartState start() {
			StartState ready = start;
			start = null;
			return ready != null ? ready : StartState.read(java.util.Objects.requireNonNull(body));
		}
	}

	private final Source source;
	/** All below belongs to the lock of this object. */
	private final List<Piece> pieces = new ArrayList<>();
	private int at;
	private long ahead, kept;
	private boolean whole, closed;
	private @Nullable Exception failure;
	private @Nullable InStream stream;
	/** Counts the readers, so that an old one stops. */
	private int reader;

	Tape(Source source) {
		this.source = source;
	}

	/** Begins to read from the best start at or before this tick. What was here is forgotten. */
	synchronized void from(long tick) {
		stop();
		if (closed) return;
		InStream fresh = source.open(tick);
		int number = ++reader;
		stream = fresh;
		Thread.ofPlatform().daemon().name("teseract-replay").start(() -> read(fresh, number));
	}

	private void stop() {
		reader++;
		if (stream != null) stream.close();
		stream = null;
		pieces.clear();
		at = 0;
		ahead = kept = 0;
		whole = false;
		failure = null;
		notifyAll();
	}

	@Override
	public synchronized void close() {
		closed = true;
		stop();
	}

	/** Why nothing more comes, or null. */
	synchronized @Nullable Exception failure() {
		return ahead == 0 && at >= pieces.size() ? failure : null;
	}

	/** What belongs before this tick, or null if it has not arrived yet. Ticks only go up, until {@link #from} or {@link #rewind}. */
	synchronized @Nullable Slice take(long tick) {
		while (at < pieces.size()) {
			Piece piece = pieces.get(at);
			if (piece.isStart()) {
				if (piece.from > tick) return Slice.NOTHING;
				pass(piece);
				if (piece.from == tick) return new Slice(piece.start(), List.of(), List.of(), false);
			} else {
				// Something is missing here, because a disk was damaged. The world stands still meanwhile.
				if (piece.from > tick) return Slice.NOTHING;
				if (piece.to < tick) {
					pass(piece);
					continue;
				}
				int index = (int) (tick - piece.from);
				Slice slice = new Slice(null, piece.packets.get(index), piece.own.get(index), index == 0);
				if (piece.to == tick) pass(piece);
				return slice;
			}
		}
		return whole ? Slice.NOTHING : null;
	}

	/** Hears packets that nobody has taken yet. */
	interface Reader {
		/** False if it wants no more. */
		boolean hears(long tick, byte[] packet);
	}

	/**
	 * Looks at the packets from this tick on, up to {@code until}, without taking them. Only at what is here: if {@code millis} is not 0, it first waits so long at most for the rest. It ends where the world begins anew, for what
	 * comes after that is no news of this one.
	 */
	synchronized void peek(long tick, long until, long millis, Reader reader) {
		long end = System.nanoTime() + millis * 1_000_000;
		for (long left; !reaches(until) && (left = (end - System.nanoTime()) / 1_000_000) > 0; ) {
			try {
				wait(left);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				break;
			}
		}
		for (Piece piece : pieces.subList(at, pieces.size())) {
			if (piece.from >= until) return;
			if (piece.isStart()) {
				if (piece.from < tick) continue;
				return;
			}
			for (long one = Math.max(tick, piece.from); one <= piece.to && one < until; one++) for (byte[] packet : piece.packets.get((int) (one - piece.from))) if (!reader.hears(one, packet)) return;
		}
	}

	/** Nothing more comes that is before this tick, or not before some of what is here is taken. */
	private boolean reaches(long until) {
		return whole || closed || failure != null || ahead > AHEAD || at < pieces.size() && pieces.getLast().to >= until - 1;
	}

	/** The start state that {@link #from} or {@link #rewind} leads to. */
	record Begin(long tick, StartState state) {}

	/** Takes it, or null if it has not arrived yet. */
	synchronized @Nullable Begin begin() {
		while (at < pieces.size()) {
			Piece piece = pieces.get(at);
			pass(piece);
			if (piece.isStart()) return new Begin(piece.from, piece.start());
		}
		if (whole) throw new IllegalStateException("the recording has no beginning here");
		return null;
	}

	private void pass(Piece piece) {
		at++;
		ahead -= piece.size;
		kept += piece.size;
		if (piece.isStart()) forget(at - 1);
		// What is left without its start state is of no use.
		else if (kept > KEPT) forget(at);
		notifyAll();
	}

	/** Drops the first ones. */
	private void forget(int count) {
		for (Piece one : pieces.subList(0, count)) kept -= one.size;
		pieces.subList(0, count).clear();
		at -= count;
	}

	/** The tick of the start state that {@link #rewind} goes back to, or -1. */
	synchronized long rewindsTo() {
		return !pieces.isEmpty() && pieces.getFirst().isStart() && at > 0 ? pieces.getFirst().from : -1;
	}

	synchronized void rewind() {
		for (Piece one : pieces.subList(0, at)) {
			ahead += one.size;
			kept -= one.size;
		}
		at = 0;
	}

	/** Something can be taken, or it is known that nothing more comes. */
	synchronized boolean isReady() {
		return at < pieces.size() || whole;
	}

	/** Bytes held now, for measuring. */
	synchronized long held() {
		return ahead + kept;
	}

	/** Waits a moment for the reader. */
	synchronized void await(long millis) {
		if (at < pieces.size() || whole || failure != null || closed) return;
		try {
			wait(millis);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	// ---- the reader's thread

	private void read(InStream from, int number) {
		InStream.Item packets = null;
		try {
			while (true) {
				InStream.Item item = from.take(1_000);
				if (item == null) {
					if (from.isOver()) break;
					synchronized (this) {
						if (reader != number) return;
					}
					continue;
				}
				if (packets != null && !(item.what() instanceof Facts.StreamItem.OwnActions own && own.fromTick() == ((Facts.StreamItem.Packets) packets.what()).fromTick())) {
					if (!add(ticks(packets, null), number)) return;
					packets = null;
				}
				Piece piece = switch (item.what()) {
					case Facts.StreamItem.StartState(long tick) -> new Piece(tick, item.bytes());
					case Facts.StreamItem.OwnActions _ -> {
						Piece both = ticks(packets, item);
						packets = null;
						yield both;
					}
					case Facts.StreamItem.Packets _ -> {
						packets = item;
						yield null;
					}
					case Facts.StreamItem.Pack _, Facts.StreamItem.Import _ -> null;
				};
				if (piece != null && !add(piece, number)) return;
			}
			if (packets != null && !add(ticks(packets, null), number)) return;
			ended(number, null);
		} catch (CoreFailure e) {
			ended(number, e);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		} catch (Throwable e) {
			// Also when the memory is not enough. Somebody waits for this thread.
			LOG.error("The recording cannot be read", Unsaid.of(e));
			from.close();
			ended(number, e instanceof Exception reason ? reason : new IllegalStateException("the recording cannot be read", e));
		}
	}

	private static Piece ticks(InStream.@Nullable Item packets, InStream.@Nullable Item own) {
		long from, to;
		if (packets != null && packets.what() instanceof Facts.StreamItem.Packets(long a, long b)) {
			from = a;
			to = b;
		} else if (own != null && own.what() instanceof Facts.StreamItem.OwnActions(long a, long b)) {
			from = a;
			to = b;
		} else throw new IllegalArgumentException("no ticks");
		if (from < 0 || to < from || to - from >= LONGEST) throw new IllegalArgumentException("ticks from " + from + " to " + to);
		int count = (int) (to - from + 1);
		List<List<byte[]>> received = lists(count);
		List<List<Bodies.Own>> done = lists(count);
		long size = 0;
		if (packets != null) {
			size += packets.bytes().length;
			Bodies.readPackets(packets.bytes(), from, (tick, one) -> put(received, (int) (tick - from), one));
		}
		if (own != null) {
			size += own.bytes().length;
			Bodies.readOwn(own.bytes(), from, (tick, one) -> put(done, (int) (tick - from), one));
		}
		return new Piece(from, to, received, done, size);
	}

	private static <T> List<List<T>> lists(int count) {
		List<List<T>> all = new ArrayList<>(count);
		for (int i = 0; i < count; i++) all.add(List.of());
		return all;
	}

	private static <T> void put(List<List<T>> all, int index, T one) {
		List<T> list = all.get(index);
		if (list.isEmpty()) all.set(index, list = new ArrayList<>());
		list.add(one);
	}

	/** Waits while enough lies ahead. False if nobody wants it any more. */
	private synchronized boolean add(Piece piece, int number) throws InterruptedException {
		while (reader == number && ahead > AHEAD) wait();
		if (reader != number) return false;
		pieces.add(piece);
		ahead += piece.size;
		notifyAll();
		return true;
	}

	private synchronized void ended(int number, @Nullable Exception why) {
		if (reader != number) return;
		whole = why == null;
		failure = why;
		notifyAll();
	}
}
