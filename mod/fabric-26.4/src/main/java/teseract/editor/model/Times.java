package teseract.editor.model;

import java.util.Locale;
import org.jspecify.annotations.Nullable;

/** Moments and numbers as people write them. */
public final class Times {
	private Times() {}

	private static final double DAY = 24_000;

	/** {@code 00:00:09:30}: hours, minutes, seconds and frames, as editing programs have it. */
	public static String code(double seconds, double fps) {
		int each = Math.max(1, (int) Math.round(fps));
		// Counted in whole seconds first, so that 29.97 frames do not run away from the clock.
		long whole = (long) Math.floor(seconds + 1e-6);
		long frame = Math.round((seconds - whole) * fps);
		if (frame >= each) {
			whole++;
			frame = 0;
		}
		return String.format(Locale.ROOT, "%02d:%02d:%02d:%02d", whole / 3600, whole / 60 % 60, whole % 60, Math.max(0, frame));
	}

	/** Reads {@link #code}, or seconds such as {@code 9.5}, or {@code 1:04.5}. NaN if it is neither. */
	public static double parseCode(String text, double fps) {
		String[] parts = text.strip().split(":");
		if (parts.length != 4) return parseSeconds(text);
		double[] all = new double[4];
		for (int i = 0; i < 4; i++) {
			all[i] = parse(parts[i]);
			if (!(all[i] >= 0)) return Double.NaN;
		}
		return all[0] * 3600 + all[1] * 60 + all[2] + all[3] / fps;
	}

	/** {@code 9.5} or {@code 1:04.5} or {@code 1:00:04}. */
	public static double parseSeconds(String text) {
		double sum = 0;
		String[] parts = text.strip().split(":");
		if (parts.length > 3) return Double.NaN;
		for (String one : parts) {
			double part = parse(one);
			if (!(part >= 0)) return Double.NaN;
			sum = sum * 60 + part;
		}
		return sum;
	}

	/** Length in short: {@code 0:24}, {@code 1:02:03}. */
	public static String length(double seconds) {
		long all = Math.round(seconds);
		return all < 3600 ? String.format(Locale.ROOT, "%d:%02d", all / 60, all % 60) : String.format(Locale.ROOT, "%d:%02d:%02d", all / 3600, all / 60 % 60, all % 60);
	}

	/** A tick of the recording as a time in it: {@code 1:04.50}. */
	static String tick(double tick) {
		double seconds = tick / 20;
		long minutes = (long) (seconds / 60);
		return String.format(Locale.ROOT, "%d:%05.2f", minutes, seconds - minutes * 60);
	}

	/** Ticks of a day as a clock shows them. The day of the game begins at six in the morning. */
	static String clock(double ticks) {
		long minutes = Math.floorMod(Math.round((ticks / 1000 + 6) * 60), 24L * 60);
		return String.format(Locale.ROOT, "%02d:%02d", minutes / 60, minutes % 60);
	}

	/** Which day of people this is, from midnight to midnight. */
	public static long day(double ticks) {
		return Math.floorDiv(Math.round(ticks) + 6000, 24_000L);
	}

	/**
	 * The moment with the time of day of {@code clock} at which the sky runs backwards neither before nor after it: not before {@code before} and not after {@code after}, where these are
	 * known. If there are several, the one on the day of {@code now}, or else the nearest. NaN if there is none. Where the sky runs backwards already, only {@code before} counts.
	 */
	public static double fit(double clock, double now, @Nullable Double before, @Nullable Double after) {
		if (before != null && after != null && before > after) after = null;
		// On the day of people that now is on. That day begins at midnight.
		double start = day(now) * DAY - 6000, best = start + ((clock - start) % DAY + DAY) % DAY;
		if (before != null && best < before) best += Math.ceil((before - best) / DAY) * DAY;
		if (after != null && best > after) best -= Math.ceil((best - after) / DAY) * DAY;
		return before != null && best < before ? Double.NaN : best;
	}

	/** The day in the brackets behind a time, such as 1 in {@code 06:00 (+1 day)}. Null if there is none. */
	public static @Nullable Long daysIn(String text) {
		java.util.regex.Matcher found = java.util.regex.Pattern.compile("\\(\\s*([+\\-−]?)(\\d{1,6})").matcher(text);
		if (!found.find()) return null;
		long days = Long.parseLong(found.group(2));
		return found.group(1).isEmpty() || found.group(1).equals("+") ? days : -days;
	}

	static double parseClock(String text, double old) {
		// Behind the time may stand which day it is.
		String[] parts = text.replaceAll("\\(.*", "").split(":");
		if (parts.length > 2) return Double.NaN;
		double hours = parse(parts[0]), minutes = parts.length == 2 ? parse(parts[1]) : 0;
		if (!(hours >= 0 && hours <= 24 && minutes >= 0 && minutes < 60)) return Double.NaN;
		double late = ((hours + minutes / 60 - 6) % 24 + 24) % 24 * 1000;
		return (Double.isNaN(old) ? 0 : Math.floor(old / DAY) * DAY) + late;
	}

	/** Without zeros at the end. */
	public static String number(double value, int digits) {
		String text = String.format(Locale.ROOT, "%." + digits + "f", value);
		if (text.indexOf('.') >= 0) text = text.replaceAll("0+$", "").replaceAll("\\.$", "");
		return text.equals("-0") ? "0" : text;
	}

	/** A plain number, or NaN. */
	public static double parseNumber(String text) {
		return parse(text.replace(',', '.').replace("−", "-"));
	}

	static double parse(String text) {
		try {
			double value = Double.parseDouble(text.strip());
			return Double.isFinite(value) ? value : Double.NaN;
		} catch (NumberFormatException e) {
			return Double.NaN;
		}
	}

	/** The rate at which Blender has to open a file of the camera: the times in it are written for this one, see {@code gltf.rs}. */
	public static int wholeRate(double fps) {
		return (int) Math.max(1, Math.floor(fps + 0.5));
	}
}
