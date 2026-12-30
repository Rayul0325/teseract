package teseract.camera;

import com.google.gson.JsonArray;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import teseract.core.Core;
import teseract.link.CameraWatch;
import teseract.link.Cameras;
import teseract.link.CoreError;
import teseract.link.Facts;

/**
 * The cameras of the moments {@code start + i / fps} of a video, as the core works them out. They come a moment after {@link #ask}, and again by themselves when the scene
 * changes or when another core has taken over; until then the old ones stay.
 *
 * <p>For a video ask once for all its frames, with the start and the fps of the order: then frame {@code i} is the very moment that the camera data of the core has for it, to the
 * last bit. A frame takes 72 bytes, and up to 88 more for how the world looks. {@link #forget} lets go of those that were drawn.
 */
public final class CameraRange implements AutoCloseable {
	private final CameraWatch watch;
	/** By the number of the first one in each. */
	private final TreeMap<Integer, Cameras> parts = new TreeMap<>();
	private double start = Double.NaN, fps;
	private int count, forgotten;
	private @Nullable CoreError ended;

	/** Nothing is asked for yet. */
	public CameraRange(Facts.CameraSource of) {
		watch = Core.client().watchCamera(of, new CameraWatch.Listener() {
			@Override
			public void cameras(int first, Cameras cameras) {
				arrived(first, cameras);
			}

			@Override
			public void ended(CoreError error) {
				ended = error;
			}
		});
	}

	/** Asks for these moments and forgets the ones from before. Asking for the same again changes nothing, and neither does it once nothing more comes. */
	public void ask(double start, double fps, int count) {
		if (ended != null || start == this.start && fps == this.fps && count == this.count) return;
		this.start = start;
		this.fps = fps;
		this.count = count;
		forgotten = 0;
		parts.clear();
		watch.range(start, fps, count);
	}

	/** As if the scene had only these tracks, or null for all of them. The cameras that are there stay until the others come. */
	void only(@Nullable List<UUID> tracks) {
		watch.only(tracks);
	}

	/** As if these keyframes were in the scene already, or null for the scene as it is. The camera that is there stays until the other one comes. */
	void draft(@Nullable JsonArray keyframes) {
		watch.draft(keyframes);
	}

	private void arrived(int first, Cameras cameras) {
		if (first + cameras.count() <= forgotten) return;
		parts.subMap(first, first + Math.max(1, cameras.count())).clear();
		parts.put(first, cameras);
	}

	public double start() {
		return start;
	}

	public double fps() {
		return fps;
	}

	public int count() {
		return count;
	}

	/** The camera of moment {@code index}, or null if it has not come yet. */
	public Cameras.@Nullable Camera get(int index) {
		Map.Entry<Integer, Cameras> part = parts.floorEntry(index);
		return part == null || index - part.getKey() >= part.getValue().count() ? null : part.getValue().get(index - part.getKey());
	}

	/** What is not as the scene wants it at this moment, for example because the target of a track is gone. */
	public List<Facts.WarningSpan> warnings(int index) {
		Map.Entry<Integer, Cameras> part = parts.floorEntry(index);
		if (part == null) return List.of();
		int at = index - part.getKey();
		return part.getValue().warnings().stream().filter(one -> one.from() <= at && at < one.to()).toList();
	}

	/** Lets go of the moments before this one, as far as nothing after it needs them. */
	public void forget(int before) {
		forgotten = Math.max(forgotten, before);
		while (!parts.isEmpty() && parts.firstKey() + parts.firstEntry().getValue().count() <= before) parts.pollFirstEntry();
	}

	/** Why nothing more comes, for example because the scene was deleted, or null. What has come stays. */
	public @Nullable CoreError ended() {
		return ended;
	}

	@Override
	public void close() {
		watch.close();
		parts.clear();
	}
}
