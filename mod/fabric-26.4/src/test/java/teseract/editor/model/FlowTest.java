package teseract.editor.model;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.DoubleUnaryOperator;
import org.junit.jupiter.api.Test;
import teseract.link.Cameras;
import teseract.link.Facts;

class FlowTest {
	private static final UUID TRACK = new UUID(0, 7);

	/** A camera that is so far to the east after so many seconds. */
	private static Flow way(double rate, int count, DoubleUnaryOperator x) {
		ByteBuffer all = ByteBuffer.allocate(count * Cameras.SIZE).order(ByteOrder.LITTLE_ENDIAN);
		for (int i = 0; i < count; i++) for (double one : new double[] {x.applyAsDouble(i / rate), 70, 0, 0, 0, 0, 70, i, 6000}) all.putDouble(one);
		return new Flow(rate, count, Map.of(0, new Cameras(all.array(), null, null, null, null)));
	}

	@Test
	void marksAtEqualTimesLieFartherApartWhereItIsFast() {
		// 2 blocks a second, from second 5 on 6, and at second 8 a cut.
		Flow flow = way(100, 1001, t -> t < 5 ? 2 * t : t < 8 ? 10 + 6 * (t - 5) : 500);
		assertEquals(0.1, flow.beat(0, 10, 300));
		assertEquals(0.25, flow.beat(0, 10, 50), "a long way has fewer of them");
		assertEquals(0.2, flow.place(1.1)[0] - flow.place(1.0)[0], 1e-9);
		assertEquals(0.6, flow.place(6.105)[0] - flow.place(6.005)[0], 1e-9, "also between two looks");
		assertEquals(2, flow.speed(3), 1e-9);
		assertEquals(6, flow.speed(7), 1e-9);
		assertEquals(6, flow.speed(7.99), 1e-9, "a cut is no speed");
		assertEquals(0, flow.speed(8), 1e-9);
		assertTrue(flow.joins(0, 799) && !flow.joins(700, 900) && flow.joins(800, 1000));
	}

	@Test
	void aCameraIsTheNewOneWhereItJumps() {
		Flow flow = way(100, 1001, t -> t < 8 ? 1 : 500);
		assertEquals(new Lens(500, 70, 0, 0, 0, 0, 70), flow.lens(8));
		assertEquals(1, flow.lens(7.99).x());
		assertEquals(500, flow.lens(99).x());
		assertNull(new Flow(100, 1001, Map.of()).lens(1));
	}

	private static Cameras cameras(double rate, int first, int count, DoubleUnaryOperator tick, Facts.WarningSpan... warnings) {
		ByteBuffer all = ByteBuffer.allocate(count * Cameras.SIZE).order(ByteOrder.LITTLE_ENDIAN);
		for (int i = first; i < first + count; i++) for (double one : new double[] {i, 0, 0, 0, 0, 0, 70, tick.applyAsDouble(i / rate), 6000}) all.putDouble(one);
		return new Cameras(all.array(), List.of(warnings), null, null, null);
	}

	@Test
	void findsTheMomentsOfTheRecording() {
		// Half as fast, for ten seconds of video.
		Flow flow = new Flow(100, 1001, Map.of(0, cameras(100, 0, 600, t -> t * 10), 600, cameras(100, 600, 401, t -> t * 10)));
		assertEquals(1001, flow.count());
		assertEquals(10, flow.seconds(), 1e-9);
		assertEquals(33.3, flow.tick(3.33), 1e-9);
		assertEquals(List.of(4.0), flow.when(40).stream().map(t -> Math.rint(t * 1e6) / 1e6).toList());
		assertEquals(5, flow.end(50), 0.011);
		assertTrue(Double.isNaN(flow.end(101)));
	}

	@Test
	void aWorldThatStandsStillIsSeenOnce() {
		// Until second 2, then it stands still until second 4, then it goes on.
		DoubleUnaryOperator tick = t -> t < 2 ? t * 20 : t < 4 ? 40 : 40 + (t - 4) * 20;
		Flow flow = new Flow(50, 301, Map.of(0, cameras(50, 0, 301, tick)));
		assertEquals(1, flow.when(40).size());
		assertEquals(List.of(), flow.when(500));
		assertEquals(1, flow.when(80).size(), "the very last one");
	}

	@Test
	void oneTickAfterTheOther() {
		// Slow, then it stands still, then as fast as usual, then a cut.
		DoubleUnaryOperator tick = t -> t < 2 ? t * 7 : t < 4 ? 14 : t < 6 ? 14 + (t - 4) * 20 : 900 + (t - 6) * 20;
		Flow flow = new Flow(50, 401, Map.of(0, cameras(50, 0, 401, tick)));
		double t = 0;
		for (int i = 1; i <= 14; i++) assertEquals(i / 7.0, t = flow.step(t, true), 1e-9, "tick " + i);
		assertEquals(4.05, t = flow.step(t, true), 1e-9, "past the pause");
		assertEquals(15, Flow.whole(flow.tick(t)));
		assertEquals(4, t = flow.step(t, false), 1e-9);
		assertEquals(13 / 7.0, flow.step(t, false), 1e-9, "before the pause");
		// From between two ticks to the nearest one on either side.
		assertEquals(5, flow.step(4.98, true), 1e-9);
		assertEquals(4.95, flow.step(4.98, false), 1e-9);
		assertEquals(6, flow.step(5.96, true), 0.021, "behind the cut");
		assertTrue(flow.step(6, false) < 6 && flow.step(6, false) > 5.9, "before the cut");
		assertTrue(Double.isNaN(flow.step(0, false)) && Double.isNaN(flow.step(8, true)));
	}

	@Test
	void aCutPassesNothing() {
		DoubleUnaryOperator tick = t -> t < 1 ? t * 20 : 2000 + t * 20;
		Flow flow = new Flow(50, 101, Map.of(0, cameras(50, 0, 101, tick)));
		assertEquals(List.of(), flow.when(1000));
	}

	@Test
	void warningsOfTwoPiecesAreOne() {
		Flow flow = new Flow(10, 200, Map.of(0, cameras(10, 0, 100, t -> t, new Facts.WarningSpan(80, 100, TRACK, "target_gone")), 100, cameras(10, 100, 100, t -> t, new Facts.WarningSpan(0, 20, TRACK, "target_gone"), new Facts.WarningSpan(50, 60, TRACK, "target_gone"))));
		assertEquals(List.of(new Flow.Warning(TRACK, "target_gone", 8, 12), new Flow.Warning(TRACK, "target_gone", 15, 16)), flow.of(TRACK));
	}
}
