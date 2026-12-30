package teseract.editor.model;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import teseract.editor.model.Scene.Track;

/**
 * How the rows of a scene are seen and handled in this editor: which are shown alone, and which are locked. The scene knows nothing of it, so neither the video nor anybody else who works on the scene
 * does. A lock guards against one's own slips. It keeps nobody from the scene.
 */
public final class Rows {
	private final Map<UUID, Kind> alone = new LinkedHashMap<>();
	private final Set<UUID> locked = new LinkedHashSet<>();

	/** Whether only some rows are shown. */
	public boolean isAlone() {
		return !alone.isEmpty();
	}

	public boolean isAlone(UUID track) {
		return alone.containsKey(track);
	}

	/** One more of those that are shown, or one less. With {@code others} away it is the only one, and when it was that already, all are shown again. */
	public void alone(Track track, boolean others) {
		if (others) {
			boolean was = alone.keySet().equals(Set.of(track.id()));
			alone.clear();
			if (!was) alone.put(track.id(), track.kind());
		} else if (alone.remove(track.id()) == null) {
			alone.put(track.id(), track.kind());
		}
	}

	public void all() {
		alone.clear();
	}

	/**
	 * Whether a track is away because others are shown alone. Two things always stay, because without them nobody could judge the one that is left. What says which moment of the recording is seen: or a keyframe
	 * would stand beside another picture than before. And what says where the camera is: whoever looks at a shake or an angle of view alone means the one of this camera, not of the eyes of a player. Only when a row
	 * of that kind is chosen itself, the others of that kind go: then the question is which way this one goes.
	 */
	public boolean leavesOut(Track track) {
		if (alone.isEmpty() || alone.containsKey(track.id()) || track.kind().isTime()) return false;
		return !track.kind().placesCamera() || alone.values().stream().anyMatch(Kind::placesCamera);
	}

	/** Whether what this track does can be seen now. */
	public boolean isSeen(Track track) {
		return track.enabled() && !leavesOut(track);
	}

	/** The tracks for the core, or null for the whole scene. */
	public @Nullable List<UUID> only(Scene scene) {
		return alone.isEmpty() ? null : scene.tracks().stream().filter(one -> !leavesOut(one)).map(Track::id).toList();
	}

	public boolean isLocked(UUID track) {
		return locked.contains(track);
	}

	public void lock(UUID track, boolean on) {
		if (on) locked.add(track);
		else locked.remove(track);
	}

	/** Whether this keyframe is on a locked track. */
	public boolean holds(Scene scene, UUID key) {
		Track of = locked.isEmpty() ? null : scene.trackOf(key);
		return of != null && locked.contains(of.id());
	}

	/** Those of them that can be picked. */
	public List<UUID> free(Scene scene, Collection<UUID> keys) {
		return keys.stream().filter(one -> !holds(scene, one)).toList();
	}

	/** Tracks that are gone are nobody's concern. One that comes back with an undo is a new one here. */
	public void keep(Scene scene) {
		alone.keySet().removeIf(one -> scene.track(one) == null);
		locked.removeIf(one -> scene.track(one) == null);
	}
}
