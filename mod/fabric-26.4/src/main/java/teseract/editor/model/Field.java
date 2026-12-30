package teseract.editor.model;

import org.jspecify.annotations.Nullable;

/**
 * One number of a keyframe value. {@code pull} is how much it changes when the mouse is dragged by one pixel, {@code digits} how many places behind the point are worth
 * showing. {@code slide} is what a slider beside it shows, or null if no part of its numbers makes more sense than the others.
 */
public record Field(String name, Shape shape, double pull, double least, double most, int digits, @Nullable Slide slide) {
	/** How a number is written and read. */
	public enum Shape { PLAIN, DEGREES, TIMES, CLOCK, MOMENT, PART }

	Field(String name, Shape shape, double pull, double least, double most, int digits) {
		this(name, shape, pull, least, most, digits, null);
	}

	/** The same with a slider. */
	Field with(Slide slide) {
		return new Field(name, shape, pull, least, most, digits, slide);
	}

	/** From nothing to all of it, 0 to 1. People read hundredths. */
	static Field part(String name) {
		return new Field(name, Shape.PART, 0.005, 0, 1, 2, Slide.even(0, 1, 0.01, Double.NaN));
	}

	static Field plain(String name, double pull, int digits) {
		return new Field(name, Shape.PLAIN, pull, -1e9, 1e9, digits);
	}

	static Field degrees(String name, double least, double most) {
		return new Field(name, Shape.DEGREES, 0.25, least, most, 1);
	}

	/** The nearest number that is allowed, without digits that nobody asked for. */
	public double tidy(double value) {
		double all = Math.pow(10, digits + 2);
		return Math.clamp(Math.rint(value * all) / all, least, most);
	}

	/** While the mouse drags it, a number has only the digits that are shown. */
	public double pulled(double from, double pixels) {
		double all = Math.pow(10, digits);
		return Math.clamp(Math.rint((from + pixels * pull) * all) / all, least, most);
	}

	/** As people read it. */
	public String show(double value) {
		return switch (shape) {
			case PLAIN -> Times.number(value, digits);
			case DEGREES -> Times.number(value, digits) + "°";
			case TIMES -> Times.number(value, digits) + "×";
			case CLOCK -> Times.clock(value);
			case MOMENT -> Times.tick(value);
			case PART -> Times.number(value * 100, digits - 2) + "%";
		};
	}

	/** What somebody typed, or NaN if it is no number. {@code old} says which day is meant for a time of day. */
	public double read(String text, double old) {
		double value = raw(text, old);
		return Double.isNaN(value) ? value : tidy(value);
	}

	/** Whether this is more or less than what is allowed. */
	public boolean isLimited(double value) {
		return Math.abs(tidy(value) - value) > 1.01 * Math.pow(10, -digits - 2);
	}

	/** The same as {@link #read}, also if it is more than what is allowed. */
	public double raw(String text, double old) {
		String plain = text.strip().replace(',', '.').replace("−", "-");
		return switch (shape) {
			case PLAIN -> Times.parse(plain);
			case DEGREES -> Times.parse(plain.replace("°", ""));
			case TIMES -> Times.parse(plain.replaceAll("[x×배]", ""));
			case CLOCK -> Times.parseClock(plain, old);
			case MOMENT -> Times.parseSeconds(plain) * 20;
			case PART -> Times.parse(plain.replace("%", "")) / 100;
		};
	}
}
