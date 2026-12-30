package teseract.editor.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import teseract.editor.model.Scene.Key;
import teseract.editor.model.Scene.Track;
import teseract.link.Cameras;

/**
 * A view that somebody has put down as a keyframe of a camera: the moment, and the place and direction. {@code roll} is how far they have leaned it on purpose, or NaN. The core says when the scene shows it.
 */
public record Kept(double t, Value value, double roll) {
	public Kept(double t, Value value) {
		this(t, value, Double.NaN);
	}

	/** Why the video shows something else at this moment. */
	public enum Hidden {
		/** The track is off. */
		OFF,
		/** Another track for the camera is further up. */
		ABOVE,
		/** A track that follows or circles somebody has the camera. */
		MOVES;

		/** The end of the name of its text. */
		public String key() {
			return name().toLowerCase(Locale.ROOT);
		}
	}

	private static final double NEAR = 0.01, TURNED = 0.05;

	/** Whether this is what the scene shows now. A shake lies over every keyframe, so with one the direction may be off by as much as it shakes. */
	public boolean isShown(Scene scene, Cameras.@Nullable Camera now) {
		if (now == null || now.eyes() != null) return false;
		double loose = TURNED + scene.tracks().stream().filter(one -> one.enabled() && one.kind() == Kind.CAMERA_SHAKE && runs(one)).flatMap(one -> one.keys().stream()).mapToDouble(one -> one.value().get(0)).max().orElse(0);
		return Math.abs(now.x() - value.get(0)) < NEAR && Math.abs(now.y() - value.get(1)) < NEAR && Math.abs(now.z() - value.get(2)) < NEAR && apart(now.yaw(), value.get(3)) < loose && apart(now.pitch(), value.get(4)) < loose && (Double.isNaN(roll) || apart(now.roll(), roll) < loose);
	}

	private static double apart(double a, double b) {
		return Math.abs(Math.IEEEremainder(a - b, 360));
	}

	private boolean runs(Track one) {
		return one.keys().size() > 1 && one.keys().getFirst().t() <= t && t <= one.keys().getLast().t();
	}

	/** Why it is not shown, if it is on this track. Null if nothing is in its way. */
	public @Nullable Hidden hidden(Scene scene, Track track) {
		if (!track.enabled()) return Hidden.OFF;
		if (scene.tracks().stream().anyMatch(one -> one.enabled() && one.kind().hasTarget() && runs(one))) return Hidden.MOVES;
		Track shown = camera(scene);
		return shown == null || shown.id().equals(track.id()) ? null : Hidden.ABOVE;
	}

	/** Why it will not be shown once it is on this track, or on a new one if there is none. */
	public @Nullable Hidden willHide(Scene scene, @Nullable Track track) {
		if (track == null) return scene.tracks().stream().anyMatch(one -> one.enabled() && one.kind().hasTarget() && runs(one)) ? Hidden.MOVES : null;
		Scene then = Desk.looks(List.of(put(track))).apply(scene);
		return hidden(then, java.util.Objects.requireNonNull(then.track(track.id())));
	}

	/** The track for the camera that the video shows, or null. */
	private static @Nullable Track camera(Scene scene) {
		return scene.tracks().stream().filter(one -> one.kind() == Kind.CAMERA && one.enabled() && !one.keys().isEmpty()).findFirst().orElse(null);
	}

	/** The track that a view goes to if nobody names one: the picked one, or the one with a picked keyframe, or the one that the video shows. Null if the scene has none. */
	public static @Nullable Track track(Scene scene, Picks picks) {
		Track picked = picks.track() == null ? null : scene.track(picks.track());
		if (picked != null && picked.kind() == Kind.CAMERA) return picked;
		for (Picks.Picked one : picks.in(scene)) if (one.track().kind() == Kind.CAMERA) return one.track();
		Track shown = camera(scene);
		if (shown != null) return shown;
		return scene.tracks().stream().filter(one -> one.kind() == Kind.CAMERA && one.enabled()).findFirst().orElse(scene.first(Kind.CAMERA));
	}

	/** The view as a keyframe of this track. One that is there at this moment takes it over and keeps its way. */
	public Desk.Put put(Track track) {
		Key there = track.at(t);
		return there == null ? new Desk.Put(track.id(), track.kind(), null, t, value, null, null, null) : Desk.Put.change(track, there.with(value));
	}

	/** The track that says how far the camera leans, or null. */
	public static @Nullable Track leaning(Scene scene) {
		List<Track> all = scene.tracks().stream().filter(one -> one.kind() == Kind.ROLL && one.enabled()).toList();
		return all.stream().filter(one -> !one.keys().isEmpty()).findFirst().orElse(all.isEmpty() ? null : all.getFirst());
	}

	/**
	 * The keyframe for the lean, for somebody who has leaned the camera. Only this view may lean: all others were finished. So the row stays as it was up to the last keyframe before this moment that places the camera, and from the
	 * next one on; between them it goes over to the lean and back. Where the camera stands still up to this view and then cuts, the lean waits as well. A row without keyframes gets upright ones there, because a single
	 * keyframe holds for the whole scene. {@code camera} is the track that gets the view, or null for a new one.
	 */
	public Desk.OnTrack lean(Scene scene, @Nullable Track camera, String name) {
		Key before = null, after = null, stood = null, goes = null;
		for (Track one : scene.tracks()) {
			boolean own = camera != null && one.id().equals(camera.id());
			// Of all rows for the camera the video shows only this one, and a ride around somebody works between its keyframes.
			if (!own && !(one.enabled() && one.kind().hasTarget() && one.keys().size() > 1)) continue;
			for (Key key : one.keys()) {
				if (key.t() < t - Scene.SAME && (before == null || key.t() > before.t())) before = key;
				if (key.t() > t + Scene.SAME && (after == null || key.t() < after.t())) after = key;
				if (own && key.t() < t - Scene.SAME) stood = key;
				if (own && key.t() > t + Scene.SAME && goes == null) goes = key;
			}
		}
		// Before its first keyframe and after its last one the camera stands still as well.
		boolean waits = stood == null || stood.way() == Way.HOLD;
		double end = after == null ? Double.POSITIVE_INFINITY : after.t();
		Key view = camera == null ? null : camera.at(t);
		Track track = leaning(scene);
		// The view stands still until the next cut. What the row already does in between goes on.
		boolean moves = track != null && track.keys().stream().anyMatch(one -> one.t() > t + Scene.SAME && one.t() < end - Scene.SAME);
		boolean stays = view != null && view.way() == Way.HOLD || goes == null && after != null;
		Way way = stays && !moves ? Way.HOLD : null;
		if (track != null && !track.keys().isEmpty()) {
			Key there = track.at(t);
			if (there != null) there = there.with(new Value(roll)).with(way == null ? there.way() : way);
			Desk.Stays rest = new Desk.Stays(before == null ? null : before.t(), before != null && waits, after == null ? null : after.t());
			return new Desk.OnTrack(track.id(), Kind.ROLL, name, List.of(there == null ? upTo(track.id(), t, roll, way) : Desk.Put.change(track, there)), rest);
		}
		UUID id = track == null ? null : track.id();
		List<Desk.Put> all = new ArrayList<>();
		if (before != null) all.add(upTo(id, before.t(), 0, waits ? Way.HOLD : null));
		all.add(upTo(id, t, roll, way));
		if (after != null) all.add(upTo(id, after.t(), 0, null));
		return new Desk.OnTrack(id, Kind.ROLL, name, all);
	}

	private static Desk.Put upTo(@Nullable UUID track, double t, double roll, @Nullable Way way) {
		return new Desk.Put(track == null ? new UUID(0, 0) : track, Kind.ROLL, null, t, new Value(roll), way, null, null);
	}
}
