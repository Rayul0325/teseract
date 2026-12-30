package teseract.export;

import org.jspecify.annotations.Nullable;
import teseract.link.Cameras;

/**
 * Knows where a scene cuts to another picture, as at a keyframe that holds its value until the next one. A camera that only moves quickly does so for more than one frame.
 */
final class Cuts {
	private Cuts() {}

	/** So far a camera may always move from one frame to the next: in blocks, in degrees, and in ticks of the day. */
	private static final double FAR = 1, TURNED = 8, LATER = 400;
	private static final double DAY = 24_000;
	/** The same for the look, with all of its kinds added up. */
	private static final double OTHER = 0.35;

	/** Whether there is a cut between {@code before} and {@code now}. The two around them say how quickly everything moves anyway; null at the ends of the video. */
	static boolean isCut(Cameras.@Nullable Camera first, Cameras.Camera before, Cameras.Camera now, Cameras.@Nullable Camera last) {
		return leaps(way(before, now), way(first, before), way(now, last), FAR) || leaps(turn(before, now), turn(first, before), turn(now, last), TURNED) || leaps(time(before, now), time(first, before), time(now, last), LATER) || leaps(look(before, now), look(first, before), look(now, last), OTHER);
	}

	private static boolean leaps(double here, double before, double after, double most) {
		return here > most + 2 * Math.max(before, after);
	}

	private static double way(Cameras.@Nullable Camera a, Cameras.@Nullable Camera b) {
		if (a == null || b == null) return 0;
		double x = a.x() - b.x(), y = a.y() - b.y(), z = a.z() - b.z();
		return Math.sqrt(x * x + y * y + z * z);
	}

	private static double turn(Cameras.@Nullable Camera a, Cameras.@Nullable Camera b) {
		if (a == null || b == null) return 0;
		return round(a.yaw() - b.yaw(), 360) + round(a.pitch() - b.pitch(), 360) + round(a.roll() - b.roll(), 360) + Math.abs(a.fov() - b.fov());
	}

	private static double time(Cameras.@Nullable Camera a, Cameras.@Nullable Camera b) {
		return a == null || b == null ? 0 : round(a.timeOfDay() - b.timeOfDay(), DAY);
	}

	/** How much the air changes. A shader pack keeps something of the picture before, so a fog that is suddenly there would come in slowly. */
	private static double look(Cameras.@Nullable Camera a, Cameras.@Nullable Camera b) {
		if (a == null || b == null || a.look() == null || b.look() == null) return 0;
		Cameras.Look from = a.look(), to = b.look();
		double all = color(from.fogColor(), to.fogColor()) + color(from.skyColor(), to.skyColor());
		if (from.fog() != null && to.fog() != null) all += distance(from.fog().start(), to.fog().start()) + distance(from.fog().end(), to.fog().end());
		if (from.weather() != null && to.weather() != null) all += Math.abs(from.weather().rain() - to.weather().rain()) + Math.abs(from.weather().thunder() - to.weather().thunder());
		if (from.nightVision() != null && to.nightVision() != null) all += Math.abs(from.nightVision() - to.nightVision());
		return all;
	}

	/** From 0 to 3 for three channels, and a little is seen sooner in a color than anywhere else. */
	private static double color(Cameras.@Nullable Color a, Cameras.@Nullable Color b) {
		return a == null || b == null ? 0 : (Math.abs(a.red() - b.red()) + Math.abs(a.green() - b.green()) + Math.abs(a.blue() - b.blue())) / 255;
	}

	/** Near fog that moves by some blocks is another picture, far fog is not. */
	private static double distance(double a, double b) {
		return Math.abs(Math.log((a + 8) / (b + 8)));
	}

	private static double round(double way, double whole) {
		return Math.abs(Math.IEEEremainder(way, whole));
	}
}
