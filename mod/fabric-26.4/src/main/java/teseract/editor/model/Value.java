package teseract.editor.model;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.Arrays;
import org.jspecify.annotations.Nullable;
import teseract.link.Cameras;

/**
 * The value of a keyframe, or a tangent: the numbers of its {@link Kind} in the order of {@link Kind#fields}. It never changes. One of {@code track_entity} that also turns the camera has yaw, pitch and roll
 * behind those: nobody edits them here yet, but they are kept.
 */
public final class Value {
	private final double[] numbers;

	public Value(double... numbers) {
		this.numbers = numbers.clone();
	}

	public double get(int field) {
		return numbers[field];
	}

	public int size() {
		return numbers.length;
	}

	public Value with(int field, double number) {
		Value other = new Value(numbers);
		other.numbers[field] = number;
		return other;
	}

	/** What this says about how the world looks, or null if it says nothing about that. */
	public static @Nullable Value of(Kind kind, Cameras.@Nullable Look look) {
		if (look == null) return null;
		return switch (kind) {
			case FOG -> look.fog() == null ? null : new Value(look.fog().start(), look.fog().end());
			case FOG_COLOR -> color(look.fogColor());
			case SKY_COLOR -> color(look.skyColor());
			case WEATHER -> look.weather() == null ? null : new Value(look.weather().rain(), look.weather().thunder());
			case NIGHT_VISION -> look.nightVision() == null ? null : new Value(look.nightVision());
			default -> null;
		};
	}

	private static @Nullable Value color(Cameras.@Nullable Color color) {
		return color == null ? null : new Value(color.red(), color.green(), color.blue());
	}

	static Value read(Kind kind, JsonElement json) {
		if (json.isJsonPrimitive()) return new Value(json.getAsDouble());
		JsonObject from = json.getAsJsonObject();
		return switch (kind) {
			case CAMERA -> {
				JsonArray pos = from.getAsJsonArray("pos");
				yield new Value(pos.get(0).getAsDouble(), pos.get(1).getAsDouble(), pos.get(2).getAsDouble(), from.get("yaw").getAsDouble(), from.get("pitch").getAsDouble());
			}
			case TRACK_ENTITY -> {
				JsonArray offset = from.getAsJsonArray("offset");
				double yaw = or0(from, "yaw"), pitch = or0(from, "pitch"), roll = or0(from, "roll"), x = offset.get(0).getAsDouble(), y = offset.get(1).getAsDouble(), z = offset.get(2).getAsDouble();
				yield yaw == 0 && pitch == 0 && roll == 0 ? new Value(x, y, z) : new Value(x, y, z, yaw, pitch, roll);
			}
			case ORBIT -> new Value(from.get("radius").getAsDouble(), from.get("height").getAsDouble(), from.get("degrees_per_second").getAsDouble());
			case CAMERA_SHAKE -> new Value(from.get("intensity").getAsDouble(), from.get("frequency").getAsDouble());
			case FOG -> new Value(from.get("start").getAsDouble(), from.get("end").getAsDouble());
			case FOG_COLOR, SKY_COLOR -> new Value(from.get("red").getAsDouble(), from.get("green").getAsDouble(), from.get("blue").getAsDouble());
			case WEATHER -> new Value(from.get("rain").getAsDouble(), from.get("thunder").getAsDouble());
			default -> throw new IllegalArgumentException(kind + " has only one number");
		};
	}

	/** As the tools of the core want it. */
	public JsonElement json(Kind kind) {
		JsonObject to = new JsonObject();
		switch (kind) {
			case CAMERA -> {
				to.add("pos", row(0));
				to.addProperty("yaw", numbers[3]);
				to.addProperty("pitch", numbers[4]);
			}
			case TRACK_ENTITY -> {
				to.add("offset", row(0));
				if (numbers.length > 3) {
					to.addProperty("yaw", numbers[3]);
					to.addProperty("pitch", numbers[4]);
					to.addProperty("roll", numbers[5]);
				}
			}
			case ORBIT -> {
				to.addProperty("radius", numbers[0]);
				to.addProperty("height", numbers[1]);
				to.addProperty("degrees_per_second", numbers[2]);
			}
			case CAMERA_SHAKE -> {
				to.addProperty("intensity", numbers[0]);
				to.addProperty("frequency", numbers[1]);
			}
			case FOG -> {
				to.addProperty("start", numbers[0]);
				to.addProperty("end", numbers[1]);
			}
			case FOG_COLOR, SKY_COLOR -> {
				to.addProperty("red", numbers[0]);
				to.addProperty("green", numbers[1]);
				to.addProperty("blue", numbers[2]);
			}
			case WEATHER -> {
				to.addProperty("rain", numbers[0]);
				to.addProperty("thunder", numbers[1]);
			}
			default -> {
				return new JsonPrimitive(numbers[0]);
			}
		}
		return to;
	}

	private static double or0(JsonObject from, String name) {
		return from.has(name) ? from.get(name).getAsDouble() : 0;
	}

	private JsonArray row(int from) {
		JsonArray row = new JsonArray();
		for (int i = from; i < from + 3; i++) row.add(numbers[i]);
		return row;
	}

	@Override
	public boolean equals(Object other) {
		return other instanceof Value value && Arrays.equals(numbers, value.numbers);
	}

	@Override
	public int hashCode() {
		return Arrays.hashCode(numbers);
	}

	@Override
	public String toString() {
		return Arrays.toString(numbers);
	}

	/** For the value of a camera: the same view from so many blocks nearer to what it looks at, higher, or further to its right. */
	public Value moved(double nearer, double higher, double right) {
		double yaw = Math.toRadians(get(3));
		Value now = ahead(nearer);
		return now.with(0, now.get(0) - Math.cos(yaw) * right).with(1, now.get(1) + higher).with(2, now.get(2) - Math.sin(yaw) * right);
	}

	/** For the value of a camera: the same view from a little further ahead, where it looks. */
	public Value ahead(double blocks) {
		double yaw = Math.toRadians(get(3)), pitch = Math.toRadians(get(4)), flat = Math.cos(pitch) * blocks;
		return with(0, get(0) - Math.sin(yaw) * flat).with(1, get(1) - Math.sin(pitch) * blocks).with(2, get(2) + Math.cos(yaw) * flat);
	}
}
