package teseract.editor.model;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.jspecify.annotations.Nullable;

/**
 * How a keyframe is passed: how far its handles reach, as a part of the stretch they lie in, and how fast the camera goes along its path there, as a part of the average of that stretch.
 * What is null is left to the core.
 */
public record Ease(@Nullable Double reachIn, @Nullable Double reachOut, @Nullable Double paceIn, @Nullable Double paceOut) {
	public static final Ease NONE = new Ease(null, null, null, null);

	static Ease read(JsonObject key) {
		Ease ease = new Ease(number(key, "reach_in"), number(key, "reach_out"), number(key, "pace_in"), number(key, "pace_out"));
		return ease.equals(NONE) ? NONE : ease;
	}

	private static @Nullable Double number(JsonObject from, String name) {
		JsonElement one = from.get(name);
		return one == null || one.isJsonNull() ? null : (Double) one.getAsDouble();
	}

	void write(JsonObject key) {
		if (reachIn != null) key.addProperty("reach_in", reachIn);
		if (reachOut != null) key.addProperty("reach_out", reachOut);
		if (paceIn != null) key.addProperty("pace_in", paceIn);
		if (paceOut != null) key.addProperty("pace_out", paceOut);
	}

	/** With another reach on one side. */
	public Ease reach(boolean leaves, double reach) {
		return leaves ? new Ease(reachIn, reach, paceIn, paceOut) : new Ease(reach, reachOut, paceIn, paceOut);
	}

	/** With another speed on one side. */
	public Ease pace(boolean leaves, double pace) {
		return leaves ? new Ease(reachIn, reachOut, paceIn, pace) : new Ease(reachIn, reachOut, pace, paceOut);
	}

	/** The ready-made ways to begin and end a move. */
	public enum Shape {
		GENTLE_START, GENTLE_STOP, GENTLE, EVEN, SUDDEN, AUTO;

		/** The name that the core uses. */
		public String key() {
			return name().toLowerCase(java.util.Locale.ROOT);
		}

		static @Nullable Shape of(@Nullable JsonElement key) {
			return key == null || key.isJsonNull() ? null : valueOf(key.getAsString().toUpperCase(java.util.Locale.ROOT));
		}
	}
}
