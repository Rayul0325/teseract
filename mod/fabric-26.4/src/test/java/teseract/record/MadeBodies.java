package teseract.record;

import java.util.List;
import java.util.UUID;

/** Bodies of a recording as the recorder writes them, for tests of whoever reads them. */
public final class MadeBodies {
	private MadeBodies() {}

	/** One packet for every tick, with the number of the tick in it. */
	public static byte[] packets(long from, long to, int size) {
		Out out = new Out(1).one(Bodies.FORMAT);
		for (long tick = from; tick <= to; tick++) {
			TickCopy one = new TickCopy(tick);
			byte[] packet = new byte[Math.max(size, 8)];
			java.nio.ByteBuffer.wrap(packet).putLong(tick);
			one.packet(packet);
			one.writePackets(out, from);
		}
		return out.take();
	}

	/** The own player for every tick, {@code x} is the number of the tick. */
	public static byte[] own(long from, long to) {
		Out out = new Out(1).one(Bodies.FORMAT);
		for (long tick = from; tick <= to; tick++) {
			TickCopy one = new TickCopy(tick);
			byte[] self = self(tick).write();
			one.own(Bodies.SELF, () -> self);
			one.writeOwn(out, from);
		}
		return out.take();
	}

	public static Self self(double x) {
		return new Self(x, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
	}

	public static byte[] start(double x) {
		return StartState.write(100, 1, new UUID(1, 2), List.of(), List.of(), new byte[0], List.of(), out -> out.small(0), List.of(), self(x), List.of(), List.of(), List.of(), List.of(), new byte[0], new byte[0], new byte[0]);
	}
}
