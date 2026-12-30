package teseract.link;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonArray;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CameraWatchTest {
	private final List<ToCore.CameraWatch> asked = new ArrayList<>();
	private final List<Integer> came = new ArrayList<>();
	private final CameraWatch watch = new CameraWatch(1, Facts.CameraSource.scene(new UUID(0, 1)), new CameraWatch.Listener() {
		@Override
		public void cameras(int first, Cameras cameras) {
			came.add(first);
		}

		@Override
		public void ended(CoreError error) {}
	}, (_, message) -> asked.add((ToCore.CameraWatch) message));

	private static JsonArray draft(int number) {
		JsonArray draft = new JsonArray();
		draft.add(number);
		return draft;
	}

	private void answer(int first, int count) {
		watch.frames(new ToGame.CameraFrames(1, asked.getLast().range(), 1, first, count, null, null, null, null), new byte[count * Cameras.SIZE]);
	}

	/** Somebody moves the mouse in every frame, and the answer to each draft comes in pieces. */
	@Test
	void aDraftWaitsForAllOfTheOneBefore() {
		watch.range(0, 10, 5);
		answer(0, 3);
		watch.draft(draft(1));
		assertEquals(1, asked.size(), "the rest of the first answer is on its way");
		watch.draft(draft(2));
		answer(3, 2);
		assertEquals(List.of(0, 3), came);
		assertEquals(2, asked.size());
		assertEquals(draft(2), asked.getLast().draft(), "only the last one counts");
		watch.draft(draft(3));
		answer(0, 3);
		assertEquals(2, asked.size());
		answer(3, 2);
		assertEquals(3, asked.size());
		assertEquals(List.of(0, 3, 0, 3), came, "each one was seen as a whole");
		answer(0, 5);
		watch.draft(null);
		assertEquals(4, asked.size(), "nothing is on its way, so it goes out at once");
		assertNull(asked.getLast().draft());
	}
}
