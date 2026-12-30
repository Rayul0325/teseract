package teseract.editor.model;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import teseract.editor.model.Graph.Point;
import teseract.editor.model.Graph.Side;
import teseract.editor.model.Graph.Stretch;
import teseract.editor.model.Scene.Key;
import teseract.editor.model.Scene.Track;

class BendsTest {
	private static final double NOT = Double.NaN;
	private final UUID a = new UUID(0, 1), b = new UUID(0, 2), c = new UUID(0, 3);

	private static double[] five(double x, double y, double z) {
		return new double[] {x, y, z, 5, 1};
	}

	private Key key(UUID id, double t, double x, Way way) {
		return new Key(id, t, new Value(five(x, 64, 0)), way, null, null);
	}

	private Track camera(Way first, Way second) {
		return new Track(new UUID(1, 0), Kind.CAMERA, "", 0, true, new JsonObject(), List.of(key(a, 0, 0, first), key(b, 3, 6, second), key(c, 9, 18, Way.SMOOTH)));
	}

	private static Stretch stretch(UUID from, UUID to, double begins, double ends, double[] leaves, double[] arrives) {
		return new Stretch(from, to, List.of(new Point(begins, five(0, 0, 0), 1), new Point(ends, five(0, 0, 0), 1)), false, 1, new Side(leaves, 0.5, 1), new Side(arrives, 0.5, 1));
	}

	/** As the core answers for a smooth track: 2 blocks a second at the keyframe in the middle, and none at the ends. */
	private Graph graph(double[] arrives, double[] leaves) {
		return new Graph(List.of(stretch(a, b, 0, 3, five(0, 0, 0), arrives), stretch(b, c, 3, 9, leaves, five(0, 0, 0))), null);
	}

	private Graph graph() {
		return graph(five(2, 0, 0), five(2, 0, 0));
	}

	private static Key of(List<Key> keys, UUID id) {
		return keys.stream().filter(one -> one.id().equals(id)).findFirst().orElseThrow();
	}

	@Test
	void aHandleIsAThirdOfTheStretchAway() {
		Track track = camera(Way.SMOOTH, Way.SMOOTH);
		// 2 blocks a second, 6 seconds to go: a third of 12. The reach of 0.5 is about time and counts for nothing here.
		assertArrayEquals(new double[] {10, 64, 0}, Bends.handle(track, graph(), b, true), 1e-9);
		assertArrayEquals(new double[] {4, 64, 0}, Bends.handle(track, graph(), b, false), 1e-9);
		assertNull(Bends.handle(track, graph(), a, false));
		assertNull(Bends.handle(track, graph(), c, true));
		assertNull(Bends.handle(camera(Way.LINEAR, Way.HOLD), graph(), b, false));
		assertNull(Bends.handle(camera(Way.LINEAR, Way.HOLD), graph(), b, true));
		assertEquals(List.of(), Bends.pulled(camera(Way.LINEAR, Way.HOLD), graph(), b, true, 1, 2, 3, false));
	}

	@Test
	void bothSidesStayInLine() {
		Track track = camera(Way.SMOOTH, Way.SMOOTH);
		List<Key> now = Bends.pulled(track, graph(), b, true, 10, 68, -2, false);
		assertEquals(3, now.size());
		Value bent = new Value(new double[] {2, 2, -1, 5, 1});
		assertEquals(bent, of(now, b).out());
		assertEquals(bent, of(now, b).in());
		assertEquals(Way.HERMITE, of(now, a).way());
		assertEquals(Way.HERMITE, of(now, b).way());
		// Nobody has pulled the far ends. They stay with the core, and so does the way behind the last keyframe.
		assertNull(of(now, a).out());
		assertNull(of(now, c).in());
		assertEquals(Way.SMOOTH, of(now, c).way());
		// The same from the other side.
		assertEquals(bent, of(Bends.pulled(track, graph(), b, false, 4, 62, 1, false), b).out());
	}

	@Test
	void oneSideAlone() {
		List<Key> now = Bends.pulled(camera(Way.SMOOTH, Way.SMOOTH), graph(), b, true, 10, 68, 0, true);
		assertEquals(2, now.size());
		assertNull(of(now, b).in());
		assertEquals(2, of(now, b).out().get(1), 1e-9);
	}

	@Test
	void whatIsApartStaysApart() {
		Track track = camera(Way.HERMITE, Way.HERMITE);
		Graph apart = graph(five(2, 0, 0), five(2, 3, 0));
		assertEquals(2, Bends.pulled(track, apart, b, true, 10, 68, 0, false).size());
		// In a graph only the number that is pulled counts: x is in line, y is not.
		assertEquals(3, Bends.bent(track, apart, b, true, new double[] {1, NOT, NOT, NOT, NOT}, false).size());
		assertEquals(2, Bends.bent(track, apart, b, true, new double[] {NOT, 1, NOT, NOT, NOT}, false).size());
	}

	@Test
	void aStraightNeighbourStaysStraight() {
		List<Key> now = Bends.pulled(camera(Way.LINEAR, Way.SMOOTH), graph(), b, true, 10, 68, 0, false);
		assertEquals(2, now.size());
		assertThrows(java.util.NoSuchElementException.class, () -> of(now, a));
	}

	@Test
	void pulledAndPutBackIsTheSamePlace() {
		Track track = camera(Way.SMOOTH, Way.SMOOTH);
		Key bent = of(Bends.pulled(track, graph(), b, true, 11, 60, 3, false), b);
		double[] slopes = {bent.out().get(0), bent.out().get(1), bent.out().get(2), 5, 1};
		assertArrayEquals(new double[] {11, 60, 3}, Bends.handle(track, graph(slopes, slopes), b, true), 1e-9);
	}

	/** With a pace of its own at each end, so that a test sees which one was taken. */
	private Graph paces() {
		Stretch first = graph().stretches().getFirst(), second = graph().stretches().getLast();
		return new Graph(List.of(new Stretch(a, b, first.points(), false, 2, new Side(five(0, 0, 0), 0.5, 0), new Side(five(2, 0, 0), 0.5, 0.9)), new Stretch(b, c, second.points(), false, 2, new Side(five(2, 0, 0), 0.5, 1.1), new Side(five(0, 0, 0), 0.5, 0.2))), null);
	}

	private static Ease pace(Double in, Double out) {
		return new Ease(null, null, in, out);
	}

	@Test
	void aBendKeepsThePaceOnOneSide() {
		Track track = camera(Way.SMOOTH, Way.SMOOTH);
		for (boolean leaves : new boolean[] {true, false}) for (boolean alone : new boolean[] {true, false}) {
			List<Key> now = Bends.pulled(track, paces(), b, leaves, 10, 68, 0, alone);
			assertEquals(pace(0.9, null), of(now, b).ease());
			for (Key one : now) if (!one.id().equals(b)) assertEquals(Ease.NONE, one.ease(), "the far ends follow what is beside them");
		}
		// In a graph somebody bends the values over time and sees it.
		assertEquals(Ease.NONE, of(Bends.bent(track, paces(), b, true, five(1, 1, 1), false), b).ease());
	}

	@Test
	void whereNothingArrivesTheWayOutKeepsIt() {
		assertEquals(pace(null, 0.0), of(Bends.pulled(camera(Way.SMOOTH, Way.SMOOTH), paces(), a, true, 3, 70, 0, false), a).ease());
		// The same behind a keyframe that waits: the core says of it neither how it arrives nor how fast.
		Stretch waits = new Stretch(a, b, paces().stretches().getFirst().points(), false, NOT, null, null);
		Graph graph = new Graph(List.of(waits, paces().stretches().getLast()), null);
		assertEquals(pace(null, 1.1), of(Bends.pulled(camera(Way.HOLD, Way.SMOOTH), graph, b, true, 10, 68, 0, false), b).ease());
		assertEquals(pace(0.2, null), of(Bends.pulled(camera(Way.SMOOTH, Way.SMOOTH), paces(), c, false, 10, 68, 0, false), c).ease());
	}

	@Test
	void aPaceThatIsThereStays() {
		for (Ease chosen : List.of(pace(0.4, null), pace(null, 3.0), pace(0.0, 2.0))) {
			Track track = camera(Way.SMOOTH, Way.SMOOTH);
			Key own = track.key(b).with(chosen);
			track = track.with(List.of(track.keys().getFirst(), own, track.keys().getLast()));
			assertEquals(chosen, of(Bends.pulled(track, paces(), b, true, 10, 68, 0, false), b).ease());
		}
	}

	@Test
	void aStraightNeighbourKeepsItsSpeed() {
		assertEquals(Ease.NONE, of(Bends.pulled(camera(Way.LINEAR, Way.SMOOTH), paces(), b, true, 10, 68, 0, false), b).ease());
		assertEquals(Ease.NONE, of(Bends.pulled(camera(Way.SMOOTH, Way.LINEAR), paces(), b, false, 4, 68, 0, false), b).ease());
	}
}
