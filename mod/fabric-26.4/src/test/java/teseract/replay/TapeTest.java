package teseract.replay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import teseract.link.CoreFailure;
import teseract.link.Facts;
import teseract.link.MadeStreams;
import teseract.record.Bodies;
import teseract.record.MadeBodies;
import teseract.record.Self;

/** Reading a recording: every tick once and in order, a limited amount at a time, back and forth, and what goes wrong. */
@Timeout(20)
class TapeTest {
	private final List<Long> asked = new ArrayList<>();
	private final AtomicInteger closed = new AtomicInteger();

	/** A recording with starts at 0 and 100 and pieces of 20 ticks. */
	private Tape recording(int ticks, int size) {
		return new Tape(tick -> {
			asked.add(tick);
			long start = tick >= 100 ? 100 : 0;
			return MadeStreams.open(feed -> {
				feed.item(new Facts.StreamItem.StartState(start), MadeBodies.start(start));
				for (long from = start; from < ticks; from += 20) {
					if (from == 100 && start < 100) feed.item(new Facts.StreamItem.StartState(100), MadeBodies.start(100));
					feed.item(new Facts.StreamItem.Packets(from, from + 19), MadeBodies.packets(from, from + 19, size));
					feed.item(new Facts.StreamItem.OwnActions(from, from + 19), MadeBodies.own(from, from + 19));
				}
				feed.end(null);
			}, closed::incrementAndGet);
		});
	}

	private static Tape.Begin begin(Tape tape) {
		while (true) {
			Tape.Begin begin = tape.begin();
			if (begin != null) return begin;
			tape.await(100);
		}
	}

	/** Whoever looks ahead sees every packet once, takes nothing away, and does not look behind a new beginning. */
	@Test
	void looksAhead() {
		try (Tape tape = recording(200, 8)) {
			tape.from(0);
			begin(tape);
			for (long tick = 0; tick < 30; tick++) take(tape, tick);
			List<Long> seen = new ArrayList<>();
			tape.peek(30, 60, 5_000, (tick, packet) -> {
				assertEquals(tick, ByteBuffer.wrap(packet).getLong());
				return seen.add(tick);
			});
			assertEquals(java.util.stream.LongStream.range(30, 60).boxed().toList(), seen);
			assertEquals(1, take(tape, 30).packets().size());
			seen.clear();
			tape.peek(31, 1_000, 5_000, (tick, _) -> seen.add(tick));
			assertEquals(99, seen.getLast(), "the world begins anew at 100");
			seen.clear();
			tape.peek(31, 1_000, 0, (tick, _) -> !seen.add(tick));
			assertEquals(List.of(31L), seen);
		}
	}

	private static Tape.Slice take(Tape tape, long tick) {
		while (true) {
			Tape.Slice slice = tape.take(tick);
			if (slice != null) return slice;
			tape.await(100);
		}
	}

	private static void isTick(Tape.Slice slice, long tick) {
		assertNull(slice.start());
		assertEquals(1, slice.packets().size());
		assertEquals(tick, ByteBuffer.wrap(slice.packets().getFirst()).getLong());
		assertEquals(Bodies.SELF, slice.own().getFirst().kind());
		assertEquals(tick, Self.read(slice.own().getFirst().bytes()).x());
	}

	@Test
	void everyTickComesOnceAndInOrder() {
		try (Tape tape = recording(200, 10)) {
			tape.from(0);
			assertEquals(0, begin(tape).tick());
			for (long tick = 0; tick < 200; tick++) {
				if (tick == 100) assertNotNull(take(tape, 100).start(), "the world begins anew");
				isTick(take(tape, tick), tick);
			}
			assertEquals(Tape.Slice.NOTHING, take(tape, 200));
			assertEquals(1, asked.size());
		}
	}

	@Test
	void goingBackALittleAsksNobody() {
		try (Tape tape = recording(200, 10)) {
			tape.from(0);
			begin(tape);
			for (long tick = 0; tick < 90; tick++) take(tape, tick);
			assertEquals(0, tape.rewindsTo());
			tape.rewind();
			assertEquals(0, begin(tape).tick());
			for (long tick = 0; tick < 50; tick++) isTick(take(tape, tick), tick);
			assertEquals(List.of(0L), asked);
			tape.from(150);
			assertEquals(100, begin(tape).tick());
			// The first ones are only passed.
			isTick(take(tape, 130), 130);
			assertEquals(List.of(0L, 150L), asked);
		}
	}

	/** The land of a wide view has some hundred MB when it is unpacked. Whoever builds the world takes it apart, and nothing here holds on to it. */
	@Test
	void aStartStateIsKeptAsItCame() {
		try (Tape tape = recording(200, 10)) {
			tape.from(0);
			var first = begin(tape).state();
			tape.rewind();
			var again = begin(tape).state();
			assertNotSame(first, again);
			assertEquals(first.self(), again.self());
			assertEquals(List.of(0L), asked);
		}
	}

	@Test
	void holdsOnlySoMuch() {
		int size = 1 << 19;
		try (Tape tape = recording(400, size)) {
			tape.from(100);
			begin(tape);
			long most = 0;
			for (long tick = 100; tick < 400; tick++) {
				isTick(take(tape, tick), tick);
				most = Math.max(most, tape.held());
			}
			assertTrue(most <= Tape.AHEAD + Tape.KEPT + 3 * 21L * size, "it held " + (most >> 20) + " MB");
			assertEquals(-1, tape.rewindsTo(), "without its start state there is no way back");
		}
	}

	@Test
	void aBrokenStreamSaysSoAfterWhatCame() {
		Tape tape = new Tape(_ -> MadeStreams.open(feed -> {
			feed.item(new Facts.StreamItem.StartState(0), MadeBodies.start(0));
			feed.item(new Facts.StreamItem.Packets(0, 19), MadeBodies.packets(0, 19, 8));
			feed.item(new Facts.StreamItem.OwnActions(0, 19), MadeBodies.own(0, 19));
			feed.end(MadeStreams.failure(CoreFailure.NO_LINK));
		}, () -> {}));
		tape.from(0);
		begin(tape);
		for (long tick = 0; tick < 20; tick++) isTick(take(tape, tick), tick);
		while (tape.failure() == null) tape.await(10);
		assertNull(tape.take(20));
		assertEquals(CoreFailure.NO_LINK, ((CoreFailure) tape.failure()).code());
		tape.close();
	}

	@Test
	void nonsenseIsAFailureToo() {
		Tape tape = new Tape(_ -> MadeStreams.open(feed -> feed.item(new Facts.StreamItem.StartState(0), new byte[] {9, 9, 9}), () -> {}));
		tape.from(0);
		while (tape.failure() == null) tape.await(10);
		tape.close();
	}

	@Test
	void aHugeNumberOfTicksIsAFailureToo() {
		for (long to : new long[] {2_000_000_000L, Long.MAX_VALUE - 1, -5}) {
			Tape tape = new Tape(_ -> MadeStreams.open(feed -> {
				feed.item(new Facts.StreamItem.StartState(0), MadeBodies.start(0));
				feed.item(new Facts.StreamItem.Packets(0, to), MadeBodies.packets(0, 19, 8));
				feed.end(null);
			}, () -> {}));
			tape.from(0);
			begin(tape);
			while (tape.failure() == null) tape.await(10);
			tape.close();
		}
	}

	/** Damaged parts of a file are left out by the core. */
	@Test
	void aHoleIsPassedWithoutAnything() {
		Tape tape = new Tape(_ -> MadeStreams.open(feed -> {
			feed.item(new Facts.StreamItem.StartState(0), MadeBodies.start(0));
			feed.item(new Facts.StreamItem.Packets(0, 19), MadeBodies.packets(0, 19, 8));
			feed.item(new Facts.StreamItem.Packets(40, 59), MadeBodies.packets(40, 59, 8));
			feed.end(null);
		}, () -> {}));
		tape.from(0);
		begin(tape);
		int packets = 0;
		for (long tick = 0; tick < 70; tick++) packets += take(tape, tick).packets().size();
		assertEquals(40, packets);
		tape.close();
	}

	@Test
	void closingEndsTheReader() throws InterruptedException {
		Tape tape = recording(200, 1 << 18);
		tape.from(0);
		begin(tape);
		tape.close();
		assertEquals(1, closed.get());
		for (int i = 0; i < 100; i++) {
			if (Thread.getAllStackTraces().keySet().stream().noneMatch(one -> one.getName().equals("teseract-replay"))) return;
			Thread.sleep(50);
		}
		throw new AssertionError("the thread still reads");
	}
}
