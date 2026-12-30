package teseract.record;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;
import teseract.link.Actor;
import teseract.link.Facts;
import teseract.link.RecordingEvent;
import teseract.link.SummaryWriter;

/** Ticks become bodies that can be played from in between, and a computer that is too slow ends the recording instead of the game. */
class WriterTest {
	private record Sent(RecordingEvent event, byte[] body) {}

	private final List<Sent> sent = new ArrayList<>();

	private boolean send(RecordingEvent event, byte[] body, long now) {
		return sent.add(new Sent(event, body));
	}

	private static TickCopy tick(long number, int bytes) {
		TickCopy tick = new TickCopy(number);
		if (bytes > 0) tick.packet(new byte[bytes]);
		tick.own(Bodies.SELF, () -> new byte[] {1});
		TickCopy.Crowd crowd = new TickCopy.Crowd(0);
		for (int i = 0; i < 40; i++) crowd.add(new UUID(0, i), SummaryWriter.Kind.MOB, "minecraft:cow", "Cow", i, 64, number, 0, 0, 0, 1.4, 1.3);
		tick.block(1, 2, 3, "minecraft:air");
		tick.world(new TickCopy.World(new UUID(0, 99), 0, 1.6, 0, 0, 0, "minecraft:overworld", 6000, SummaryWriter.Weather.CLEAR, crowd));
		return tick;
	}

	private List<String> steps() {
		return sent.stream().map(one -> switch (one.event) {
			case RecordingEvent.StartState start -> "start " + start.tick();
			case RecordingEvent.Packets packets -> "packets " + packets.fromTick() + "-" + packets.toTick();
			case RecordingEvent.OwnActions own -> "own " + own.fromTick() + "-" + own.toTick();
			case RecordingEvent.Summary summary -> "summary " + summary.fromTick() + "-" + summary.toTick();
			case RecordingEvent.Stopped stopped -> "stopped " + stopped.tick() + " " + stopped.complete();
			default -> one.event.getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT);
		}).toList();
	}

	@Test
	void packetsAndActionsAreCutAtTheSameTicks() {
		Cutter cutter = new Cutter(this::send);
		cutter.step(new RecordingEvent.Started(null, Facts.WorldKind.SINGLEPLAYER, null, Instant.EPOCH, Actor.HUMAN), 0);
		cutter.start(0, new byte[] {1});
		for (int i = 0; i < 25; i++) cutter.tick(tick(i, 10));
		cutter.step(new RecordingEvent.Paused(25, Actor.HUMAN), 25);
		cutter.step(new RecordingEvent.Resumed(25, Actor.HUMAN), 25);
		cutter.start(25, new byte[] {1});
		cutter.tick(tick(25, 3 << 20));
		cutter.tick(tick(26, 0));
		cutter.step(new RecordingEvent.Stopped(27, Actor.HUMAN, true), 27);
		assertEquals(List.of("started", "start 0", "packets 0-19", "own 0-19", "summary 0-19", "packets 20-24", "own 20-24", "summary 20-24", "paused", "resumed", "start 25",
				"packets 25-25", "own 25-25", "summary 25-25", "packets 26-26", "own 26-26", "summary 26-26", "stopped 27 true"), steps());
		List<Long> ticks = new ArrayList<>();
		Bodies.readPackets(sent.get(5).body, 20, (tick, _) -> ticks.add(tick));
		assertEquals(List.of(20L, 21L, 22L, 23L, 24L), ticks);
	}

	/** The land of one server with the numbers of another would show other blocks, and nobody could tell later. */
	@Test
	void whatIsWrittenWhileTheNumbersChangeDoesNotCount() {
		Cutter cutter = new Cutter(this::send);
		TickCopy before = tick(0, 10);
		ServerNumbers.changed();
		org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> cutter.tick(before));
		assertEquals(List.of(), sent);
		assertTrue(new Cutter(this::send).tick(tick(0, 10)));
	}

	@Test
	void itIsWaitedForWhatIsWrittenNow() {
		Writer writer = new Writer(this::send, 1_000, _ -> {}).start();
		boolean[] done = new boolean[1];
		writer.must(_ -> {
			Thread.sleep(200);
			done[0] = true;
			return true;
		});
		assertFalse(writer.settle(20));
		assertTrue(writer.settle(5_000) && done[0]);
		writer.must(_ -> false);
		assertFalse(writer.settle(5_000), "it has ended");
		assertTrue(writer.finish(5_000));
	}

	@Test
	void whatTheOutboxRefusesEndsTheThread() {
		Writer writer = new Writer((event, body, now) -> send(event, body, now) && sent.size() < 3, 1 << 20, _ -> {}).start();
		for (int i = 0; i < 40; i++) writer.add(1, new Ticks(i));
		assertTrue(writer.finish(5_000));
		assertEquals(3, sent.size());
	}

	private record Ticks(long number) implements Writer.Work {
		@Override
		public boolean run(Cutter to) {
			return to.tick(tick(number, 0));
		}
	}

	@Test
	void tooMuchWorkIsRefusedAndWhatWasTakenStays() throws Exception {
		CountDownLatch slow = new CountDownLatch(1);
		Writer writer = new Writer(this::send, 1_000, _ -> {}).start();
		writer.must(_ -> {
			slow.await();
			return true;
		});
		int taken = 0;
		while (writer.add(100, new Ticks(taken))) taken++;
		assertEquals(10, taken);
		assertFalse(writer.add(100, new Ticks(taken)));
		writer.end(new RecordingEvent.Stopped(taken, Actor.HUMAN, false), taken);
		assertTrue(writer.add(100, new Ticks(99)), "after the end everything is passed over");
		slow.countDown();
		assertTrue(writer.finish(5_000));
		assertEquals(List.of("packets 0-9", "own 0-9", "summary 0-9", "stopped 10 false"), steps());
	}

	@Test
	void aMistakeIsTold() {
		for (Throwable mistake : List.of(new IllegalStateException("a test"), new StackOverflowError("a test"), new NoSuchMethodError("a test"), new OutOfMemoryError("a test"))) {
			Throwable[] told = new Throwable[1];
			Writer writer = new Writer(this::send, 1_000, why -> told[0] = why).start();
			writer.must(_ -> {
				if (mistake instanceof Error error) throw error;
				throw (Exception) mistake;
			});
			assertTrue(writer.finish(5_000));
			assertSame(mistake, told[0]);
		}
	}

	@Test
	void oneBadThingIsLeftOutButAFullMemoryIsNot() {
		assertNull(Failures.orNull(() -> {
			throw new NoSuchMethodError("a test");
		}));
		assertNull(Failures.orNull(() -> {
			throw new StackOverflowError("a test");
		}));
		assertThrows(OutOfMemoryError.class, () -> Failures.orNull(() -> {
			throw new OutOfMemoryError("a test");
		}));
	}

	/** However fast somebody pauses and goes on, there is one world at most. */
	@Test
	void worldsWaitForEachOther() {
		WorldGate<String> gate = new WorldGate<>();
		Object one = new Object(), other = new Object();
		assertTrue(gate.isOpen(one, 0));
		WorldGate.Turn<String> first = gate.put("first", one, 0, () -> false);
		assertFalse(gate.isOpen(one, 5), "ticks belong to the first");
		assertFalse(gate.isOpen(other, 0), "another recording waits too, and its tick 0 is another one");
		assertEquals("first", first.take());
		assertFalse(gate.isOpen(one, 0), "it is being written");
		first.done();
		assertTrue(gate.isOpen(one, 5));
		WorldGate.Turn<String> second = gate.put("second", one, 5, () -> false);
		assertTrue(gate.isOpen(one, 5), "nothing belongs to the second");
		boolean[] ended = new boolean[1];
		gate.put("third", one, 5, () -> ended[0]);
		assertNull(second.take(), "it was dropped, and the memory is free");
		second.done();
		assertFalse(gate.isOpen(one, 6));
		assertFalse(gate.isOpen(other, 0));
		ended[0] = true;
		assertTrue(gate.isOpen(other, 0), "a writer that broke does not keep the others waiting for ever");
	}
}
