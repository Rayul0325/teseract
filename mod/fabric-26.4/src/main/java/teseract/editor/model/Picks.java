package teseract.editor.model;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import teseract.editor.model.Scene.Key;
import teseract.editor.model.Scene.Track;

/** Which keyframes are picked, or which track. */
public final class Picks {
	private final Set<UUID> keys = new LinkedHashSet<>();
	private @Nullable UUID track;

	public Set<UUID> keys() {
		return keys;
	}

	public boolean has(UUID key) {
		return keys.contains(key);
	}

	/** The track whose name was clicked, or null. */
	public @Nullable UUID track() {
		return track;
	}

	public void clear() {
		keys.clear();
		track = null;
	}

	public void track(UUID id) {
		clear();
		track = id;
	}

	public void only(Collection<UUID> ids) {
		clear();
		keys.addAll(ids);
	}

	/** Shift: one more, or one less. */
	public void toggle(UUID key) {
		track = null;
		if (!keys.remove(key)) keys.add(key);
	}

	public void add(Collection<UUID> ids) {
		track = null;
		keys.addAll(ids);
	}

	/** What the scene no longer has is no longer picked. */
	public void keep(Scene scene) {
		keys.removeIf(one -> scene.trackOf(one) == null);
		if (track != null && scene.track(track) == null) track = null;
	}

	/** A keyframe with the track it is on. */
	public record Picked(Track track, Key key) {}

	/**
	 * Whether everything stays where it is from these keyframes on, until the next one. That is one thing with two names: the way to the next keyframe is Hold, and the shape of the move is Hold.
	 * Several that follow each other are one move, and how its last one goes on is no part of it. The last keyframe of a track goes nowhere.
	 */
	public static boolean hold(List<Picked> picked) {
		boolean any = false;
		for (Picked one : picked) {
			Key next = one.track.after(one.key), before = one.track.before(one.key);
			boolean goes = has(picked, next), comes = has(picked, before);
			if (next == null || comes && !goes) continue;
			if (one.key.way() != Way.HOLD) return false;
			any = true;
		}
		return any;
	}

	private static boolean has(List<Picked> picked, @Nullable Key key) {
		return key != null && picked.stream().anyMatch(one -> one.key.id().equals(key.id()));
	}

	/** In the order of the tracks, and by time. */
	public List<Picked> in(Scene scene) {
		List<Picked> all = new ArrayList<>();
		for (Track track : scene.tracks()) for (Key key : track.keys()) if (keys.contains(key.id())) all.add(new Picked(track, key));
		return all;
	}

	/**
	 * The picked keyframes, {@code seconds} later or earlier. Null if one of them would end up on another keyframe that is not picked, or before the beginning: nothing is lost by
	 * dragging.
	 */
	public @Nullable List<Desk.Put> moved(Scene scene, double seconds) {
		List<Desk.Put> all = new ArrayList<>();
		for (Picked one : in(scene)) {
			double t = one.key.t() + seconds;
			if (t < 0) {
				if (t < -Scene.SAME) return null;
				t = 0;
			}
			Key there = one.track.at(t);
			if (there != null && !keys.contains(there.id())) return null;
			all.add(Desk.Put.change(one.track, one.key.at(t)));
		}
		return all;
	}

	/** Copies of the picked keyframes, {@code seconds} later or earlier than those. Null if one of them would lie on a keyframe that is there, or before the beginning. */
	public @Nullable List<Desk.Put> copied(Scene scene, double seconds) {
		List<Desk.Put> all = new ArrayList<>();
		for (Picked one : in(scene)) {
			double t = one.key.t() + seconds;
			if (t < -Scene.SAME || one.track.at(Math.max(0, t)) != null) return null;
			all.add(Desk.Put.copy(one.track, one.key.at(Math.max(0, t))));
		}
		return all;
	}

	/** The first and the last moment of what is picked, or null if there are not two of them. */
	public double @Nullable [] span(Scene scene) {
		var all = in(scene).stream().mapToDouble(one -> one.key.t()).summaryStatistics();
		return all.getCount() < 2 || all.getMax() - all.getMin() < Scene.SAME ? null : new double[] {all.getMin(), all.getMax()};
	}

	/** So much longer or shorter the core lets it get. */
	static final double LEAST = 0.01, MOST = 100;

	/**
	 * The picked keyframes with {@code factor} times the distance from the moment {@code pivot}, as the core does it: with a longer way a slope is less steep. Null where the core would refuse: one would lie
	 * on another keyframe or before the beginning, or it is too much.
	 */
	public @Nullable List<Desk.Put> stretched(Scene scene, double pivot, double factor) {
		if (!(factor >= LEAST && factor <= MOST)) return null;
		List<Desk.Put> all = new ArrayList<>();
		for (Picked one : in(scene)) {
			double t = pivot + (one.key.t() - pivot) * factor;
			if (t <= -Scene.SAME) return null;
			t = Math.max(0, t);
			Key there = one.track.at(t);
			if (there != null && !keys.contains(there.id())) return null;
			all.add(Desk.Put.change(one.track, one.key.at(t).slopes(slower(one.key.in(), factor), slower(one.key.out(), factor))));
		}
		return all;
	}

	private static @Nullable Value slower(@Nullable Value slope, double factor) {
		if (slope == null) return null;
		Value now = slope;
		for (int i = 0; i < slope.size(); i++) now = now.with(i, slope.get(i) / factor);
		return now;
	}
}
