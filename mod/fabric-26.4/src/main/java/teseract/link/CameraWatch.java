package teseract.link;

import com.google.gson.JsonArray;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiConsumer;
import org.jspecify.annotations.Nullable;

/**
 * The cameras of a range of frames, sent again by the core whenever the scene changes. Made by {@link CoreClient#watchCamera}.
 * Everything here happens on the game's thread. After a break it asks again by itself.
 */
public final class CameraWatch implements AutoCloseable {
	/** Told on the game's thread. */
	public interface Listener {
		/** Cameras for the frames from {@code first} on, counted from the start of the range. Out of date ones never get here. */
		void cameras(int first, Cameras cameras);

		/** There will be no more, for example because the scene was deleted. */
		void ended(CoreError error);
	}

	final long number;
	private final Facts.CameraSource of;
	private final Listener listener;
	private final BiConsumer<CameraWatch, ToCore> send;
	private long range, revision;
	private double start, fps;
	private int count;
	private @Nullable List<UUID> only;
	private @Nullable JsonArray draft;
	/** Nothing has come for this range yet, and since it was asked for the draft is another one. */
	private boolean waits, stale;
	private boolean over;

	CameraWatch(long number, Facts.CameraSource of, Listener listener, BiConsumer<CameraWatch, ToCore> send) {
		this.number = number;
		this.of = of;
		this.listener = listener;
		this.send = send;
	}

	/** Asks for the frames {@code start + i / fps} for {@code i} below {@code count}. Call it again to move the range. */
	public void range(double start, double fps, int count) {
		if (over) return;
		this.start = start;
		this.fps = fps;
		this.count = count;
		range++;
		ask();
	}

	/** From now on the cameras are those of a scene that has only these tracks. Null for the whole scene. The old ones come no more, and new ones come by themselves if a range was asked for. */
	public void only(@Nullable List<UUID> tracks) {
		if (over || Objects.equals(only, tracks)) return;
		only = tracks == null ? null : List.copyOf(tracks);
		if (range == 0) return;
		range++;
		ask();
	}

	/**
	 * As if these keyframes were in the scene already, as {@code keyframes_set_bulk} takes them, or null for the scene as it is. It can be called in every frame: the next draft goes out when there
	 * is an answer to the one before, or whoever moves the mouse without a pause would never see one.
	 */
	public void draft(@Nullable JsonArray keyframes) {
		if (over || Objects.equals(draft, keyframes)) return;
		draft = keyframes;
		if (range == 0) return;
		stale = waits;
		if (waits) return;
		range++;
		ask();
	}

	private void ask() {
		waits = true;
		stale = false;
		send.accept(this, new ToCore.CameraWatch(number, range, of, start, fps, count, only, draft));
	}

	@Override
	public void close() {
		if (over) return;
		over = true;
		send.accept(this, new ToCore.CameraUnwatch(number));
	}

	boolean isOver() {
		return over;
	}

	/** This may be another core, which counts from the beginning. */
	void linked() {
		revision = 0;
		if (range == 0 || over) return;
		range = 1;
		ask();
	}

	void frames(ToGame.CameraFrames frames, byte[] body) {
		if (over || frames.range() != range || frames.revision() < revision) return;
		Cameras cameras = new Cameras(body, frames.warnings(), frames.eyes(), frames.look(), frames.falls());
		if (cameras.count() != frames.count()) throw new IllegalArgumentException("cameras of another size");
		revision = frames.revision();
		// A long range comes in pieces. Asking again before the last one would throw the others away, and whoever moves the mouse without a pause would never see all of it.
		waits = frames.first() + cameras.count() < count;
		listener.cameras(frames.first(), cameras);
		if (waits || !stale || over) return;
		range++;
		ask();
	}

	void ended(ToGame.CameraEnd end) {
		if (over || end.range() != range) return;
		over = true;
		listener.ended(end.error());
	}
}
