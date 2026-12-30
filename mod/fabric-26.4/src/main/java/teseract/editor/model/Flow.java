package teseract.editor.model;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import teseract.link.Cameras;
import teseract.link.Facts;

/**
 * The whole scene in some thousand moments, as the core worked them out: which moment of the recording is shown when, where the camera goes, and where something is not as it should
 * be. For drawing the timeline; nothing here is good enough for a picture.
 */
public final class Flow {
	/** From {@code from} to {@code to} seconds this track cannot do what it says, for the reason {@code kind}. */
	public record Warning(UUID track, String kind, double from, double to) {}

	private static final double END = 0.01;

	private final double step;
	private final double[] ticks;
	private final double[][] places;
	private final List<Warning> warnings;

	/** Moment {@code i} is at {@code i / rate} seconds. {@code parts} are the answers of the core by the number of their first moment. */
	public Flow(double rate, int count, Map<Integer, Cameras> parts) {
		step = 1 / rate;
		int there = 0;
		while (parts.containsKey(there) && parts.get(there).count() > 0) there += parts.get(there).count();
		there = Math.min(there, count);
		ticks = new double[there];
		places = new double[there][];
		List<Warning> all = new ArrayList<>();
		for (int first = 0; first < there; ) {
			Cameras part = parts.get(first);
			for (int i = 0; i < part.count() && first + i < there; i++) {
				Cameras.Camera one = part.get(i);
				ticks[first + i] = one.worldTick();
				places[first + i] = new double[] {one.x(), one.y(), one.z(), one.yaw(), one.pitch(), one.roll(), one.fov()};
			}
			for (Facts.WarningSpan one : part.warnings()) all.add(new Warning(one.trackId(), one.kind(), (first + one.from()) * step, (first + one.to()) * step));
			first += part.count();
		}
		warnings = joined(all);
	}

	/** Pieces of the answer cut long warnings apart. */
	private List<Warning> joined(List<Warning> all) {
		Map<UUID, Warning> open = new HashMap<>();
		List<Warning> joined = new ArrayList<>();
		for (Warning one : all) {
			Warning before = open.get(one.track);
			if (before != null && before.kind.equals(one.kind) && one.from - before.to < step / 2) {
				Warning both = new Warning(one.track, one.kind, before.from, one.to);
				joined.set(joined.indexOf(before), both);
				open.put(one.track, both);
			} else {
				joined.add(one);
				open.put(one.track, one);
			}
		}
		return List.copyOf(joined);
	}

	public int count() {
		return ticks.length;
	}

	/** Seconds up to the last moment. */
	public double seconds() {
		return Math.max(0, (ticks.length - 1) * step);
	}

	public List<Warning> warnings() {
		return warnings;
	}

	/** The moment of the recording at so many seconds, in ticks. */
	public double tick(double seconds) {
		if (ticks.length == 0) return 0;
		double at = Math.clamp(seconds / step, 0, ticks.length - 1);
		int i = (int) at;
		return i + 1 >= ticks.length ? ticks[i] : ticks[i] + (ticks[i + 1] - ticks[i]) * (at - i);
	}

	/** So near to a tick it is that tick. */
	private static final double SAME = 1e-3;

	/** The last tick that the world has got to. */
	public static long whole(double tick) {
		return (long) Math.floor(tick + SAME);
	}

	/**
	 * When the recording has moved on to the next tick, seen from so many seconds, or was at the one before. While the world stands still there is no other tick, and what lies behind a cut is the
	 * next one there is. NaN if there is none.
	 */
	public double step(double seconds, boolean on) {
		if (ticks.length == 0) return Double.NaN;
		double now = tick(seconds), wanted = on ? whole(now) + 1 : Math.ceil(now - SAME) - 1, limit = Math.max(40, 400 * step);
		int at = Math.clamp((long) (seconds / step), 0, ticks.length - 1);
		if (on) {
			for (int i = at; i + 1 < ticks.length; i++) {
				double a = i == at ? now : ticks[i], b = ticks[i + 1];
				if (b < a - SAME || b - a > limit) return (i + 1) * step;
				if (b >= wanted) return b == a ? (i + 1) * step : Math.max(seconds, i == at ? seconds + (wanted - a) / (b - a) * ((i + 1) * step - seconds) : (i + (wanted - a) / (b - a)) * step);
			}
			return Double.NaN;
		}
		for (int i = at; i >= 0; i--) {
			double a = ticks[i], b = i == at ? now : ticks[i + 1], to = i == at ? seconds : (i + 1) * step;
			if (a > b + SAME || b - a > limit) return i * step;
			if (a <= wanted) return b == a ? to : i * step + (wanted - a) / (b - a) * (to - i * step);
		}
		return Double.NaN;
	}

	/** Farther than this from one look to the next the camera has not gone, it was cut to there. In blocks for each second between the two, and never less than {@link #LEAP}. */
	private static final double FASTEST = 400, LEAP = 8;

	private boolean isCut(int i) {
		double[] a = places[i], b = places[i + 1];
		return distance(a, b) > Math.max(LEAP, FASTEST * step);
	}

	private static double distance(double[] a, double[] b) {
		return Math.sqrt((a[0] - b[0]) * (a[0] - b[0]) + (a[1] - b[1]) * (a[1] - b[1]) + (a[2] - b[2]) * (a[2] - b[2]));
	}

	/** Where the camera is after so many seconds, for a mark on its way. */
	public double[] place(double seconds) {
		double at = Math.clamp(seconds / step, 0, Math.max(0, places.length - 1));
		int i = (int) at;
		if (i + 1 >= places.length || isCut(i)) return places[i];
		double part = at - i;
		double[] a = places[i], b = places[i + 1];
		return new double[] {a[0] + (b[0] - a[0]) * part, a[1] + (b[1] - a[1]) * part, a[2] + (b[2] - a[2]) * part};
	}

	/** The camera at the first moment that is not before so many seconds, so that a value which jumps there is the new one. Null if nothing is known. */
	public @Nullable Lens lens(double seconds) {
		if (places.length == 0) return null;
		double[] one = places[Math.clamp((long) Math.ceil(seconds / step - 1e-6), 0, places.length - 1)];
		return new Lens(one[0], one[1], one[2], one[3], one[4], one[5], one[6]);
	}

	private static final double[] BEATS = {0.1, 0.25, 0.5, 1, 2, 5, 10, 30, 60};

	/** Equal times for marks on the way between two moments, so that marks far apart mean a fast camera: a tenth of a second, or longer for a long way. There are {@code most} of them at most. */
	public double beat(double from, double to, int most) {
		for (double one : BEATS) if (one >= 2 * step && (to - from) / one <= most) return one;
		return Math.max(BEATS[BEATS.length - 1], (to - from) / most);
	}

	/** How fast the camera moves then, in blocks for each second of the video. 0 at a cut. */
	public double speed(double seconds) {
		if (places.length < 3) return 0;
		int i = Math.clamp(Math.round(seconds / step), 1, places.length - 2);
		boolean before = isCut(i - 1), after = isCut(i);
		if (before && after) return 0;
		return before ? distance(places[i], places[i + 1]) / step : after ? distance(places[i - 1], places[i]) / step : (distance(places[i - 1], places[i]) + distance(places[i], places[i + 1])) / (2 * step);
	}

	/** Whether a line on the screen may join these two moments. */
	public boolean joins(int from, int to) {
		for (int i = from; i < to; i++) if (isCut(i)) return false;
		return true;
	}

	/** Where the camera is at moment {@code i}. */
	public double[] place(int i) {
		return places[i];
	}

	/** The number of the moment nearest to so many seconds. */
	public int index(double seconds) {
		return Math.clamp(Math.round(seconds / step), 0, Math.max(0, ticks.length - 1));
	}

	/** When the recording has come to its end, or NaN if that is later than the last moment. */
	public double end(double lastTick) {
		for (int i = 0; i < ticks.length; i++) if (ticks[i] >= lastTick - END) return i * step;
		return Double.NaN;
	}

	/** All seconds at which this tick of the recording is passed. A timelapse may leave it out or bring it twice; while the world stands still it counts once. */
	public List<Double> when(double tick) {
		List<Double> all = new ArrayList<>();
		for (int i = 0; i + 1 < ticks.length; i++) {
			double a = ticks[i], b = ticks[i + 1];
			// Between two moments that are far apart lies a cut, not a way.
			if (a <= tick && tick < b && b - a <= Math.max(40, 400 * step)) all.add((i + (tick - a) / (b - a)) * step);
		}
		if (ticks.length > 0 && ticks[ticks.length - 1] == tick) {
			int i = ticks.length - 1;
			while (i > 0 && ticks[i - 1] == tick) i--;
			all.add(i * step);
		}
		return all;
	}

	/** Warnings of one track. */
	public List<Warning> of(UUID track) {
		return warnings.stream().filter(one -> one.track.equals(track)).toList();
	}

	/** The seconds of all these ticks. */
	public List<Double> when(Collection<Long> all) {
		return all.stream().flatMap(one -> when(one).stream()).toList();
	}
}
