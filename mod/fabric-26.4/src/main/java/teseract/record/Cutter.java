package teseract.record;

import teseract.link.RecordingEvent;
import teseract.link.SummaryWriter;

/**
 * Puts ticks together into bodies. Packets and own actions are always cut at the same ticks, and both go out before the next ones: only
 * there can somebody begin to play later.
 */
final class Cutter {
	interface Sink {
		/** False if nothing more can be taken. */
		boolean add(RecordingEvent event, byte[] body, long now);
	}

	/** Once a second is a good pace; more at once only if a lot arrives, such as new land. */
	static final int TICKS = 20, BYTES = 2 << 20;
	private static final byte[] NOTHING = new byte[0];

	private final Sink sink;
	private Out packets = begin(), own = begin();
	private final SummaryWriter summary = new SummaryWriter();
	private long first = -1, last;

	Cutter(Sink sink) {
		this.sink = sink;
	}

	private static Out begin() {
		return new Out(4 << 10).one(Bodies.FORMAT);
	}

	boolean start(long tick, byte[] body) {
		return flush() && sink.add(new RecordingEvent.StartState(tick), body, tick);
	}

	boolean tick(TickCopy tick) {
		if (first < 0) first = tick.tick;
		last = tick.tick;
		tick.writePackets(packets, first);
		tick.writeOwn(own, first);
		tick.writeSummary(summary);
		tick.check();
		return last - first + 1 < TICKS && packets.size() + own.size() < BYTES || flush();
	}

	/** Whatever happened before this step goes out before it. */
	boolean step(RecordingEvent event, long now) {
		return flush() && sink.add(event, NOTHING, now);
	}

	boolean flush() {
		if (first < 0) return true;
		long from = first, now = last + 1;
		first = -1;
		byte[] received = packets.take(), done = own.take();
		packets = begin();
		own = begin();
		return sink.add(new RecordingEvent.Packets(from, last), received, now) && sink.add(new RecordingEvent.OwnActions(from, last), done, now)
				&& sink.add(new RecordingEvent.Summary(from, last), summary.take(), now);
	}
}
