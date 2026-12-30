package teseract.test;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Collectors;

/** A scene that is made on the command line, as an AI makes it. */
final class TestScene {
	/** Uses a tool. {@link RealCore#ok} for example. */
	interface Tools {
		JsonObject ok(String name, String... args);
	}

	private final Tools core;
	final UUID id;

	TestScene(Tools core, UUID recording) {
		this.core = core;
		id = UUID.fromString(core.ok("scene_create", "--recording_id", recording.toString()).get("id").getAsString());
		core.ok("turn_take", "--scene_id", id.toString());
	}

	/** {@code settings} is JSON or null, {@code keyframes} are {@code "t": …, "value": …, "interpolation": …} without the braces. */
	String track(String kind, String settings, List<String> keyframes) {
		List<String> args = new ArrayList<>(List.of("--scene_id", id.toString(), "--kind", kind));
		if (settings != null) args.addAll(List.of("--settings", settings));
		String track = core.ok("track_add", args.toArray(String[]::new)).get("track_id").getAsString();
		set(track, keyframes);
		return track;
	}

	void set(String track, List<String> keyframes) {
		String all = keyframes.stream().map(one -> "{\"track_id\": \"" + track + "\", " + one + "}").collect(Collectors.joining(", ", "[", "]"));
		core.ok("keyframes_set_bulk", "--scene_id", id.toString(), "--keyframes", all);
	}

	static String key(double t, String value, String interpolation) {
		return String.format(Locale.ROOT, "\"t\": %s, \"value\": %s, \"interpolation\": \"%s\"", t, value, interpolation);
	}

	static String place(double x, double y, double z, double yaw, double pitch) {
		return "{\"pos\": [" + x + ", " + y + ", " + z + "], \"yaw\": " + yaw + ", \"pitch\": " + pitch + "}";
	}

	static String moments(double... times) {
		return java.util.Arrays.stream(times).mapToObj(Double::toString).collect(Collectors.joining(","));
	}

	/** What the core says about these moments. */
	List<SpecCamera> cameras(double... times) {
		JsonArray items = core.ok("camera_at", "--scene_id", id.toString(), "--t", moments(times)).getAsJsonArray("items");
		List<SpecCamera> all = new ArrayList<>();
		for (JsonElement one : items) all.add(SpecCamera.of(one.getAsJsonObject().has("camera") ? one.getAsJsonObject().getAsJsonObject("camera") : one.getAsJsonObject()));
		if (all.size() != times.length) throw new AssertionError(times.length + " moments: " + items);
		return all;
	}

	static JsonObject json(String text) {
		return JsonParser.parseString(text).getAsJsonObject();
	}
}
