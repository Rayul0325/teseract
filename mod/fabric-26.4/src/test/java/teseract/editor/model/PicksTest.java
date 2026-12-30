package teseract.editor.model;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import teseract.editor.model.Scene.Key;
import teseract.editor.model.Scene.Track;

class PicksTest {
	/** Whether both buttons that say Hold are lit, for a track with these ways and the picked ones of its keyframes. */
	private static boolean hold(List<Way> ways, int... picked) {
		Track like = Scene.read(new FakeCore().scene).tracks().getFirst();
		List<Key> keys = new ArrayList<>();
		for (int i = 0; i < ways.size(); i++) keys.add(new Key(new UUID(1, i), i, new Value(new double[] {70}), ways.get(i), null, null));
		Track track = new Track(new UUID(0, 1), Kind.FOV, "one", 0, true, like.settings(), keys);
		return Picks.hold(IntStream.of(picked).mapToObj(i -> new Picks.Picked(track, keys.get(i))).toList());
	}

	@Test
	void holdIsOneThingWithTwoNames() {
		List<Way> ways = List.of(Way.HOLD, Way.HOLD, Way.SMOOTH, Way.HOLD);
		assertTrue(hold(ways, 0));
		assertTrue(hold(ways, 0, 1), "one move");
		assertTrue(hold(ways, 0, 1, 2), "how the last one of a move goes on is no part of it");
		assertFalse(hold(ways, 2));
		assertFalse(hold(ways, 0, 2), "two that do not follow each other are two moves");
		assertFalse(hold(ways, 0, 1, 2, 3));
		assertFalse(hold(ways, 3), "the last one of the track goes nowhere");
		assertFalse(hold(ways));
	}
}
