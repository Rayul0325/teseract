package teseract.link;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The bookkeeping of a recording, without threads and without a core. */
class OutboxTest {
	private static final ByteBuffer NONE = ByteBuffer.allocate(0);

	private static ToCore.Recording next(Outbox box) {
		return (ToCore.Recording) box.nextUnsent().message();
	}

	private static ByteBuffer body(int size) {
		return ByteBuffer.wrap(new byte[size]);
	}

	@Test
	void cutsALargeBodyIntoPiecesThatStayTogether() {
		Outbox box = new Outbox(UUID.randomUUID(), 1 << 20, 10);
		byte[] all = new byte[25];
		new Random(1).nextBytes(all);
		assertTrue(box.push(new RecordingEvent.StartState(5), ByteBuffer.wrap(all), 5));
		ByteBuffer again = ByteBuffer.allocate(25);
		for (int i = 0; i < 3; i++) {
			Link.Out out = box.nextUnsent();
			assertEquals(new ToCore.Recording(box.recordingId, i, new RecordingEvent.StartState(5, i < 2)), out.message());
			again.put(out.body().duplicate());
		}
		assertNull(box.nextUnsent());
		assertEquals(ByteBuffer.wrap(all), again.flip());
	}

	@Test
	void keepsStepsUntilTheyAreSafe() {
		Outbox box = new Outbox(UUID.randomUUID(), 1 << 20, 100);
		for (int i = 0; i < 6; i++) box.push(new RecordingEvent.Packets(i, i), body(10), i);
		for (int i = 0; i < 4; i++) assertEquals(i, next(box).seq());
		box.acked(2, false);
		assertEquals(4 * (10 + Outbox.STEP), box.bytes());
		assertEquals(4, next(box).seq(), "an ordinary answer sends nothing twice");
		box.acked(3, true);
		for (int i = 3; i < 6; i++) assertEquals(new ToCore.Recording(box.recordingId, i, new RecordingEvent.Packets(i, i)), next(box));
		assertNull(box.nextUnsent());
		// An answer that was on its way for long.
		box.acked(1, false);
		box.acked(6, false);
		assertEquals(0, box.bytes());
		assertFalse(box.isDone(), "the recording goes on");
	}

	@Test
	void acknowledgesWhatWasNeverSentOnThisLink() {
		Outbox box = new Outbox(UUID.randomUUID(), 1 << 20, 100);
		for (int i = 0; i < 6; i++) box.push(new RecordingEvent.Packets(i, i), body(10), i);
		next(box);
		box.acked(3, true);
		assertEquals(3, next(box).seq());
	}

	@Test
	void theLastStepAlwaysFits() {
		Outbox box = new Outbox(UUID.randomUUID(), 1000, 100);
		assertTrue(box.push(new RecordingEvent.Packets(0, 0), body(100), 0));
		assertFalse(box.push(new RecordingEvent.Packets(1, 1), body(600), 1));
		assertTrue(box.isClosed());
		next(box);
		assertEquals(new RecordingEvent.Stopped(1, Actor.HUMAN, false), next(box).event());
		assertTrue(box.push(new RecordingEvent.Packets(2, 2), body(1), 2), "what comes after is dropped quietly");
		assertNull(box.nextUnsent());
		box.acked(2, false);
		assertTrue(box.isDone());

		Outbox full = new Outbox(UUID.randomUUID(), 400, 100);
		assertTrue(full.push(new RecordingEvent.Packets(0, 0), body(100), 0));
		assertTrue(full.push(new RecordingEvent.Stopped(1, Actor.HUMAN, true), NONE, 1));
		next(full);
		assertEquals(new RecordingEvent.Stopped(1, Actor.HUMAN, true), next(full).event());
	}

	@Test
	void forgetsEverythingWhenTheCoreEndsIt() {
		Outbox box = new Outbox(UUID.randomUUID(), 1 << 20, 100);
		for (int i = 0; i < 6; i++) box.push(new RecordingEvent.Packets(i, i), body(10), i);
		next(box);
		box.ended();
		assertTrue(box.isDone());
		assertEquals(0, box.bytes());
		box.push(new RecordingEvent.Packets(9, 9), body(10), 9);
		assertNull(box.nextUnsent());
	}

	/** Breaks and answers at any moment: the other side ends up with every step once and in order. */
	@Test
	void nothingIsLostOrDoubledWhateverHappens() {
		for (int seed = 0; seed < 300; seed++) {
			Random random = new Random(seed);
			Outbox box = new Outbox(UUID.randomUUID(), 1 << 30, 7);
			List<byte[]> pushed = new ArrayList<>(), saved = new ArrayList<>();
			// What the core has: whole bodies up to `safe`, and one that is not complete.
			long want = 0, safe = 0;
			ByteBuffer partial = ByteBuffer.allocate(64);
			int left = 40;
			while (left > 0 || !box.isDone()) {
				int what = random.nextInt(10);
				if (what < 4 && left > 0) {
					byte[] body = new byte[random.nextInt(30)];
					random.nextBytes(body);
					left--;
					box.push(left == 0 ? new RecordingEvent.Stopped(9, Actor.HUMAN, true) : new RecordingEvent.Packets(left, left), left == 0 ? NONE : ByteBuffer.wrap(body), 0);
					if (left > 0) pushed.add(body);
				} else if (what < 8) {
					Link.Out out = box.nextUnsent();
					if (out == null) continue;
					ToCore.Recording step = (ToCore.Recording) out.message();
					assertEquals(want, step.seq());
					want++;
					partial.put(out.body().duplicate());
					if (step.event() instanceof RecordingEvent.Packets(long _, long _, boolean more) && more) continue;
					byte[] whole = new byte[partial.flip().remaining()];
					partial.get(whole).clear();
					if (!step.event().isLast()) saved.add(whole);
					safe = want;
				} else if (what == 8) {
					box.acked(safe, false);
				} else {
					// A break. What the core has not saved is gone there.
					box.acked(safe, true);
					want = safe;
					partial.clear();
				}
			}
			assertEquals(pushed.size(), saved.size());
			for (int i = 0; i < saved.size(); i++) org.junit.jupiter.api.Assertions.assertArrayEquals(pushed.get(i), saved.get(i));
		}
	}
}
