package teseract.editor.model;

import java.util.List;
import java.util.Locale;

/** The kinds of tracks, with what their keyframes hold. The colors are those that a new track gets, from Adobe Spectrum 2. */
public enum Kind {
	CAMERA(false, 0x188EDC, Field.plain("x", 0.05, 2), Field.plain("y", 0.05, 2), Field.plain("z", 0.05, 2), Field.degrees("yaw", -1e9, 1e9), Field.degrees("pitch", -90, 90)),
	FOV(false, 0x0A9A80, Field.degrees("fov", 1, 170).with(Slide.even(10, 110, 1, 70))),
	ROLL(false, 0xA38454, Field.degrees("roll", -1e9, 1e9).with(Slide.even(-45, 45, 1, 0))),
	SPEED(false, 0xAD69E9, new Field("speed", Field.Shape.TIMES, 0.01, 0, 1000, 2).with(Slide.low(0, 4, 0.05, 1))),
	TIME_OF_DAY(false, 0xBA7C00, new Field("time_of_day", Field.Shape.CLOCK, 20, -1e9, 1e9, 0).with(Slide.even(-6000, 18_000 - 250 / 3.0, 250 / 3.0, Double.NaN))),
	TIMELAPSE(true, 0xEC43AF, new Field("timelapse", Field.Shape.MOMENT, 1, 0, 1e9, 0)),
	TRACK_ENTITY(true, 0x099D59, away("offset_right"), away("offset_up"), away("offset_forward")),
	ORBIT(true, 0x7A9300, Field.plain("radius", 0.05, 2).with(Slide.low(0, 32, 0.1, Double.NaN)), Field.plain("height", 0.05, 2).with(Slide.even(-16, 16, 0.1, 0)),
			Field.degrees("degrees_per_second", -1e6, 1e6).with(Slide.even(-90, 90, 1, 0))),
	CAMERA_SHAKE(true, 0xFF3377, new Field("intensity", Field.Shape.DEGREES, 0.02, 0, 180, 2).with(Slide.low(0, 10, 0.05, Double.NaN)),
			new Field("frequency", Field.Shape.PLAIN, 0.02, 0, 1000, 2).with(Slide.low(0, 20, 0.1, Double.NaN))),
	FOG(false, 0x6F8FA8, thick("fog_start"), thick("fog_end")),
	FOG_COLOR(false, 0x8DA1B0, channel("red"), channel("green"), channel("blue")),
	SKY_COLOR(false, 0x3F9BD8, channel("red"), channel("green"), channel("blue")),
	WEATHER(false, 0x5B7BD5, Field.part("rain"), Field.part("thunder")),
	NIGHT_VISION(false, 0x9C8CF0, Field.part("night_vision"));

	/** Works only from its first to its last keyframe. */
	public final boolean range;
	public final int color;
	public final List<Field> fields;

	Kind(boolean range, int color, Field... fields) {
		this.range = range;
		this.color = color;
		this.fields = List.of(fields);
	}

	private static Field channel(String name) {
		return new Field(name, Field.Shape.PLAIN, 0.5, 0, 255, 0);
	}

	/** Blocks from whom the camera follows. */
	private static Field away(String name) {
		return Field.plain(name, 0.05, 2).with(Slide.even(-10, 10, 0.1, 0));
	}

	/** Blocks from the camera. As far as the farthest land that the game can show. */
	private static Field thick(String name) {
		return new Field(name, Field.Shape.PLAIN, 0.25, 0, 4096, 1).with(Slide.low(0, 512, 1, Double.NaN));
	}

	/** The angle at which an orbit begins. It is no keyframe, but a setting of the track. */
	public static final Field START_ANGLE = Field.degrees("start_angle", -1e9, 1e9).with(Slide.even(0, 360, 1, Double.NaN));

	/** A color is picked as a whole. */
	public boolean isColor() {
		return this == FOG_COLOR || this == SKY_COLOR;
	}

	/** Whether the numbers stand below each other, each with a slider. */
	public boolean slides() {
		return fields.getFirst().slide() != null;
	}

	/** Makes room for the number that somebody has just changed: fog cannot end before it begins, so the other end goes along. */
	public Value fits(Value value, int changed) {
		if (this != FOG || value.get(1) - value.get(0) >= THIN - 1e-9) return value;
		if (changed == 1) return value.get(1) >= THIN ? value.with(0, fields.getFirst().tidy(value.get(1) - THIN)) : value.with(0, 0).with(1, THIN);
		double start = Math.min(value.get(0), fields.getFirst().most() - THIN);
		return value.with(0, start).with(1, fields.getFirst().tidy(start + THIN));
	}

	/** All numbers as near as they are allowed, without digits that nobody asked for. */
	public Value tidy(Value value) {
		Value now = value;
		for (int i = 0; i < fields.size(); i++) now = now.with(i, fields.get(i).tidy(value.get(i)));
		return fits(now, 1);
	}

	/** Fog is at least so many blocks deep. The core takes half of it, and may see a little less than that in what was rounded here. */
	private static final double THIN = 0.2;

	/** Changes only how the world looks. Its keyframes do not say where the video begins and ends. */
	public boolean isLook() {
		return switch (this) {
			case FOG, FOG_COLOR, SKY_COLOR, WEATHER, NIGHT_VISION -> true;
			default -> false;
		};
	}

	/** Says which moment of the recording is seen. */
	public boolean isTime() {
		return this == SPEED || this == TIMELAPSE;
	}

	/** Says where the camera is. */
	public boolean placesCamera() {
		return this == CAMERA || hasTarget();
	}

	/** The name that the core uses. */
	public String key() {
		return name().toLowerCase(Locale.ROOT);
	}

	static Kind of(String key) {
		return valueOf(key.toUpperCase(Locale.ROOT));
	}

	/** Follows somebody or something. */
	public boolean hasTarget() {
		return this == TRACK_ENTITY || this == ORBIT;
	}

	/** What stands beside a keyframe on the timeline, or nothing where it would be too long. */
	public String brief(Value value) {
		return switch (this) {
			case CAMERA, TRACK_ENTITY, FOG, FOG_COLOR, SKY_COLOR, WEATHER -> "";
			case ORBIT -> fields.get(2).show(value.get(2));
			default -> fields.getFirst().show(value.get(0));
		};
	}
}
