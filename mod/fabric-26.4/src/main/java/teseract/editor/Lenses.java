package teseract.editor;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import teseract.editor.model.Flow;
import teseract.editor.model.Lens;
import teseract.editor.model.Scene;

/**
 * How the scene's camera leans and how wide it sees exactly at the keyframes that are drawn. {@link Flow} has some thousand moments of the whole scene, which in a long one lie half a second apart: too far for a number that
 * somebody reads. One question at a time.
 */
final class Lenses {
	/** So many moments are asked for at once at most. */
	private static final int MOST = 100;

	private final Map<Double, Lens> known = new HashMap<>();
	private final TreeSet<Double> wanted = new TreeSet<>();
	private @Nullable Scene about;
	private boolean flying;
	private long failedAt;

	/** Whether the answers are about the scene as it is now. */
	private boolean fresh;
	/** So near to each other the moments of {@link Flow} are good enough for a number. */
	private static final double CLOSE = 0.05;

	/** At the beginning of a frame. While the mouse holds something, only {@link Flow} knows how the scene would be. */
	void look(Studio studio, Scene scene) {
		fresh = !studio.rows().isAlone() && studio.desk() != null && studio.desk().held().isEmpty() && scene.equals(about);
	}

	/** The camera at this moment, or as nearly as {@link Flow} knows it until the core has answered. */
	@Nullable Lens at(Flow flow, double t) {
		wanted.add(t);
		Lens exact = fresh ? known.get(t) : null;
		return exact != null ? exact : flow.lens(t);
	}

	/** Whether that is exact enough to be read as a number. */
	boolean isExact(Flow flow, double t) {
		return fresh && known.containsKey(t) || flow.count() > 1 && flow.seconds() / (flow.count() - 1) <= CLOSE;
	}

	/** Once in every frame, after all of them were asked for. */
	void send(Studio studio, Scene scene) {
		List<Double> times = wanted.stream().limit(MOST).toList();
		wanted.clear();
		// Seen alone, some rows look otherwise than the scene that the core tells of. While something is held the scene is not the core's either.
		if (studio.rows().isAlone()) {
			known.clear();
			about = null;
			return;
		}
		// The same moment in another scene is another camera.
		if (about != null && !about.id().equals(scene.id())) {
			known.clear();
			about = null;
		}
		if (flying || times.isEmpty() || studio.desk() == null || studio.desk().isBusy() || !studio.desk().held().isEmpty()) return;
		if (scene.equals(about) && known.keySet().containsAll(times) || System.nanoTime() - failedAt < 1_000_000_000L && failedAt != 0) return;
		flying = true;
		studio.lenses(times, answer -> {
			flying = false;
			failedAt = answer == null ? System.nanoTime() : 0;
			if (answer == null) return;
			known.clear();
			known.putAll(answer);
			about = scene;
		});
	}
}
