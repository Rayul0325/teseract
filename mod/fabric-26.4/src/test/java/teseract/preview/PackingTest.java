package teseract.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class PackingTest {
	private final List<String> did = new CopyOnWriteArrayList<>();

	private record Paper(String name, List<String> did, CountDownLatch closed) implements AutoCloseable {
		@Override
		public void close() {
			did.add("closed " + name);
			closed.countDown();
		}
	}

	@Test
	void whatComesAfterTheEndIsClosedAndNothingElse() throws Exception {
		Packing packing = new Packing();
		CountDownLatch closed = new CountDownLatch(3), begun = new CountDownLatch(1), go = new CountDownLatch(1);
		packing.add(new Paper("a", did, closed), _ -> {
			begun.countDown();
			try {
				go.await();
			} catch (InterruptedException e) {
				throw new AssertionError(e);
			}
			did.add("a");
		});
		packing.add(new Paper("b", did, closed), _ -> did.add("b"));
		assertTrue(begun.await(10, TimeUnit.SECONDS));
		// The request fails while one picture is worked on, one waits, and one is still on its way from the graphics card.
		packing.stop();
		packing.add(new Paper("c", did, closed), _ -> did.add("c"));
		assertEquals(List.of("closed c"), did);
		go.countDown();
		assertTrue(closed.await(10, TimeUnit.SECONDS));
		assertEquals(List.of("closed c", "a", "closed a", "closed b"), did);
	}
}
