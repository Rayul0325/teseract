package teseract.editor.model;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** The curves of a track between two keyframes, as the core has calculated them. {@code shape} is the ready-made one that they have, or null. */
public record Graph(List<Stretch> stretches, Ease.@Nullable Shape shape) {
	/** The part between two of its keyframes. */
	public Graph between(UUID from, UUID to) {
		int first = 0, last = stretches.size() - 1;
		while (first < last && !stretches.get(first).from().equals(from)) first++;
		while (last > first && !stretches.get(last).to().equals(to)) last--;
		return new Graph(stretches.subList(first, last + 1), shape);
	}

	/** The way from one keyframe to the next. {@code degrees} is true if the speed of it counts how far the camera turns, and {@code average} is NaN if there is no way to go. */
	public record Stretch(UUID from, UUID to, List<Point> points, boolean degrees, double average, @Nullable Side leaves, @Nullable Side arrives) {
		public double begins() {
			return points.getFirst().t;
		}

		public double seconds() {
			return points.getLast().t - points.getFirst().t;
		}

		/** Whether there is a speed to draw. */
		public boolean hasSpeed() {
			return !Double.isNaN(average);
		}
	}

	/** {@code speed} is NaN where the camera has no path. */
	public record Point(double t, double[] values, double speed) {}

	/** One end of a stretch as it counts, also if nobody has chosen it: the change per second of each number, the reach of its handle, and the speed as a part of the average. */
	public record Side(double[] slopes, double reach, double pace) {}

	public static Graph read(JsonElement json) {
		JsonObject from = json.getAsJsonObject();
		List<Stretch> all = new ArrayList<>();
		for (JsonElement one : from.getAsJsonArray("stretches")) all.add(stretch(one.getAsJsonObject()));
		return new Graph(List.copyOf(all), Ease.Shape.of(from.get("shape")));
	}

	private static Stretch stretch(JsonObject from) {
		List<Point> points = new ArrayList<>();
		for (JsonElement one : from.getAsJsonArray("points")) {
			JsonObject point = one.getAsJsonObject();
			points.add(new Point(point.get("t").getAsDouble(), numbers(point.getAsJsonArray("values")), number(point, "speed")));
		}
		boolean degrees = from.has("unit") && from.get("unit").getAsString().equals("degrees");
		return new Stretch(UUID.fromString(from.get("from").getAsString()), UUID.fromString(from.get("to").getAsString()), List.copyOf(points), degrees, number(from, "average"), side(from.get("leaves")), side(from.get("arrives")));
	}

	private static @Nullable Side side(@Nullable JsonElement json) {
		if (json == null || json.isJsonNull()) return null;
		JsonObject from = json.getAsJsonObject();
		return new Side(numbers(from.getAsJsonArray("slopes")), from.get("reach").getAsDouble(), number(from, "pace"));
	}

	private static double number(JsonObject from, String name) {
		JsonElement one = from.get(name);
		return one == null || one.isJsonNull() ? Double.NaN : one.getAsDouble();
	}

	private static double[] numbers(JsonArray from) {
		double[] all = new double[from.size()];
		for (int i = 0; i < all.length; i++) all[i] = from.get(i).getAsDouble();
		return all;
	}
}
