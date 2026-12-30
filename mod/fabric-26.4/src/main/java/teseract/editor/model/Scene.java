package teseract.editor.model;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;
import teseract.link.Actor;
import teseract.link.Facts;
import teseract.link.Json;

/**
 * A scene as the core tells it with {@code scene_get}. It never changes; an edit of the core brings a new one. {@code history} has what was done last, and always the next steps that undo
 * and redo take. {@code aiTurn} is the turn of an AI that can be taken back as a whole, {@code byAi} are the keyframes that an AI was the last to touch.
 * {@code visible} is what the scene hides and shows by name. {@code automaticMbps} is the bitrate of its video if the settings leave it open, or NaN if nobody has said it.
 */
public record Scene(UUID id, UUID recording, String name, long startTick, @Nullable Double in, @Nullable Double out, List<Track> tracks, Map<String, Boolean> visible, Facts.ExportSettings export, Facts.Turn turn,
		List<Step> history, @Nullable UUID aiTurn, Set<UUID> byAi, double automaticMbps) {

	/** Whether an AI has worked on it, as far as the scene still knows. */
	public boolean knowsAi() {
		return aiTurn != null || !byAi.isEmpty() || turn.takenBack() || new Actor(turn.holder()).aiName() != null || history.stream().anyMatch(one -> one.by().aiName() != null);
	}

	/** {@code color} is {@code 0xRRGGBB}. */
	public record Track(UUID id, Kind kind, String name, int color, boolean enabled, JsonObject settings, List<Key> keys) {
		public Track with(List<Key> keys) {
			return new Track(id, kind, name, color, enabled, settings, keys);
		}

		public @Nullable Key key(UUID id) {
			for (Key one : keys) if (one.id.equals(id)) return one;
			return null;
		}

		/** The keyframe at this moment. */
		public @Nullable Key at(double t) {
			for (Key one : keys) if (Math.abs(one.t - t) < SAME) return one;
			return null;
		}

		public @Nullable Key before(Key key) {
			int at = keys.indexOf(key);
			return at < 1 ? null : keys.get(at - 1);
		}

		/** How many days after the first keyframe this one is, where that says something. */
		public long days(Key key) {
			return kind != Kind.TIME_OF_DAY || keys.isEmpty() ? 0 : Times.day(key.value.get(0)) - Times.day(keys.getFirst().value.get(0));
		}

		public @Nullable Key after(Key key) {
			int at = keys.indexOf(key);
			return at < 0 || at + 1 >= keys.size() ? null : keys.get(at + 1);
		}

		/** Whom it follows. */
		public @Nullable UUID target() {
			JsonElement target = settings.get("target_uuid");
			return target == null || target.isJsonNull() ? null : UUID.fromString(target.getAsString());
		}
	}

	/** {@code in} and {@code out} are the slopes on arrival and on departure, null if the core chooses them. */
	public record Key(UUID id, double t, Value value, Way way, @Nullable Value in, @Nullable Value out, Ease ease) {
		public Key(UUID id, double t, Value value, Way way, @Nullable Value in, @Nullable Value out) {
			this(id, t, value, way, in, out, Ease.NONE);
		}

		public Key at(double t) {
			return new Key(id, t, value, way, in, out, ease);
		}

		public Key with(Value value) {
			return new Key(id, t, value, way, in, out, ease);
		}

		public Key with(Way way) {
			return new Key(id, t, value, way, in, out, ease);
		}

		public Key with(Ease ease) {
			return new Key(id, t, value, way, in, out, ease);
		}

		public Key slopes(@Nullable Value in, @Nullable Value out) {
			return new Key(id, t, value, way, in, out, ease);
		}
	}

	/** One step of the history. {@code parts} is what it touched. */
	public record Step(Actor by, Instant at, UUID turnId, String action, boolean undone, List<Part> parts) {
		/** How many keyframes were touched. */
		public long keyframes() {
			return parts.stream().map(Part::keyframeId).filter(java.util.Objects::nonNull).distinct().count();
		}

		/** The one keyframe that was put down, or null. Its neighbours can have changed with it, but only so that nothing moves in another way. */
		public @Nullable Part added() {
			List<Part> all = action.equals("keyframe_set") ? parts.stream().filter(one -> one.keyframeId != null && "added".equals(one.how)).toList() : List.of();
			return all.size() == 1 ? all.getFirst() : null;
		}

		/** Whether the curves beside a keyframe that was {@link #added} are bent by hand now, so that they stay as they were. */
		public boolean bends() {
			return added() != null && parts.stream().anyMatch(one -> one.keyframeId != null && "changed".equals(one.how));
		}

		/** The tracks that got one keyframe each at the same time, such as a camera and its tilt, or nothing. A track can be new. */
		public List<Part> together() {
			List<Part> all = parts.stream().filter(one -> one.trackId != null && ("track".equals(one.part) || one.keyframeId != null)).toList();
			boolean onlyPut = all.stream().allMatch(one -> "added".equals(one.how) || one.keyframeId != null && "changed".equals(one.how));
			boolean added = all.stream().anyMatch(one -> "added".equals(one.how));
			long tracks = all.stream().map(Part::trackId).distinct().count();
			return added && onlyPut && tracks == all.size() && tracks > 1 && tracks < 4 ? all : List.of();
		}

		/** The track that all of it is about, or null. */
		public @Nullable UUID track() {
			List<UUID> all = parts.stream().map(Part::trackId).filter(java.util.Objects::nonNull).distinct().toList();
			return all.size() == 1 ? all.getFirst() : null;
		}
	}

	/** A piece of the scene that a step touched, or that stayed as it was. {@code how} is null for the latter, {@code name} is that of a track that came or went. */
	public record Part(String part, @Nullable UUID trackId, @Nullable UUID keyframeId, @Nullable String how, @Nullable String name) {}

	/** Two keyframes of a track cannot be closer than this, as in the core. */
	static final double SAME = 1e-6;
	/** What the core gives to whatever nobody chose a color for. Here such a track has the color of its kind. */
	public static final int NO_COLOR = 0xE0B040;

	public static Scene read(JsonElement json) {
		JsonObject from = json.getAsJsonObject();
		List<Track> tracks = new ArrayList<>();
		for (JsonElement one : from.getAsJsonArray("tracks")) tracks.add(track(one.getAsJsonObject()));
		List<Step> history = new ArrayList<>();
		for (JsonElement one : from.getAsJsonArray("history")) history.add(step(one.getAsJsonObject()));
		Set<UUID> ai = new HashSet<>();
		JsonElement byAi = from.get("by_ai"), turn = from.get("ai_turn");
		if (byAi != null) for (JsonElement one : byAi.getAsJsonArray()) ai.add(UUID.fromString(one.getAsString()));
		return new Scene(id(from, "id"), id(from, "recording_id"), from.get("name").getAsString(), from.get("start_tick").getAsLong(), number(from, "in_point"), number(from, "out_point"), List.copyOf(tracks), visible(from.get("visible")),
				Json.GSON.fromJson(from.get("export_settings"), Facts.ExportSettings.class), Json.GSON.fromJson(from.get("turn"), Facts.Turn.class), List.copyOf(history),
				turn == null || turn.isJsonNull() ? null : UUID.fromString(turn.getAsString()), Set.copyOf(ai), from.has("automatic_mbps") ? from.get("automatic_mbps").getAsDouble() : Double.NaN);
	}

	private static Map<String, Boolean> visible(@Nullable JsonElement from) {
		Map<String, Boolean> all = new HashMap<>();
		if (from != null && from.isJsonObject()) from.getAsJsonObject().entrySet().forEach(one -> all.put(one.getKey(), one.getValue().getAsBoolean()));
		return Map.copyOf(all);
	}

	private static UUID id(JsonObject from, String name) {
		return UUID.fromString(from.get(name).getAsString());
	}

	private static @Nullable Double number(JsonObject from, String name) {
		JsonElement one = from.get(name);
		return one == null || one.isJsonNull() ? null : (Double) one.getAsDouble();
	}

	private static Track track(JsonObject from) {
		Kind kind = Kind.of(from.get("kind").getAsString());
		List<Key> keys = new ArrayList<>();
		for (JsonElement one : from.getAsJsonArray("keyframes")) {
			JsonObject key = one.getAsJsonObject();
			keys.add(new Key(id(key, "id"), key.get("t").getAsDouble(), Value.read(kind, key.get("value")), Way.of(key.get("interpolation").getAsString()), slope(kind, key, "tangent_in"), slope(kind, key, "tangent_out"), Ease.read(key)));
		}
		JsonElement settings = from.get("settings");
		int color = Integer.parseInt(from.get("color").getAsString().substring(1), 16);
		return new Track(id(from, "id"), kind, from.get("name").getAsString(), color == NO_COLOR ? kind.color : color, from.get("enabled").getAsBoolean(),
				settings != null && settings.isJsonObject() ? settings.getAsJsonObject() : new JsonObject(), List.copyOf(keys));
	}

	private static @Nullable Value slope(Kind kind, JsonObject key, String name) {
		JsonElement one = key.get(name);
		return one == null || one.isJsonNull() ? null : Value.read(kind, one);
	}

	private static Step step(JsonObject from) {
		JsonElement parts = from.get("parts");
		List<Part> all = new ArrayList<>();
		if (parts != null) for (JsonElement one : parts.getAsJsonArray()) all.add(part(one));
		return new Step(new Actor(from.get("by").getAsString()), Instant.parse(from.get("at").getAsString()), id(from, "turn_id"), from.get("action").getAsString(), from.get("undone").getAsBoolean(), List.copyOf(all));
	}

	static Part part(JsonElement json) {
		return Json.GSON.fromJson(json, Part.class);
	}

	// ---- looking around

	public @Nullable Track track(UUID id) {
		for (Track one : tracks) if (one.id.equals(id)) return one;
		return null;
	}

	/** The track that has this keyframe. */
	public @Nullable Track trackOf(UUID key) {
		for (Track one : tracks) if (one.key(key) != null) return one;
		return null;
	}

	/** The uppermost one of a kind. */
	public @Nullable Track first(Kind kind) {
		for (Track one : tracks) if (one.kind == kind) return one;
		return null;
	}

	public double fps() {
		return export.fps();
	}

	/** Whether its keyframes say where the video begins and ends. */
	private static boolean counts(Track one) {
		return one.enabled && !one.kind.isLook();
	}

	/** The first keyframe of the tracks that are on and do more than change the look, or NaN. */
	public double firstKey() {
		return tracks.stream().filter(Scene::counts).filter(one -> !one.keys.isEmpty()).mapToDouble(one -> one.keys.getFirst().t).min().orElse(Double.NaN);
	}

	/** The last keyframe of the same tracks, or NaN. */
	public double lastKey() {
		return tracks.stream().filter(Scene::counts).filter(one -> !one.keys.isEmpty()).mapToDouble(one -> one.keys.getLast().t).max().orElse(Double.NaN);
	}

	/** Where the video begins: the in point, or else the first keyframe. */
	public double begins() {
		double first = firstKey();
		return in != null ? in : Double.isNaN(first) ? 0 : first;
	}

	/** Where the video ends: the out point, or else the last keyframe. */
	public double ends() {
		double last = lastKey();
		return out != null ? out : Double.isNaN(last) ? begins() : last;
	}

	/** Seconds of video, 0 as long as it has no beginning and end. */
	public double seconds() {
		return Math.max(0, ends() - begins());
	}

	/** So long a new track works that follows, circles or shakes, if the video has no end to go to. Less than a second to the end is no room for a move. */
	private static final double USUAL = 5, LEAST = 1;

	/** From when to when such a track works when it is added at {@code t}: to the end of the video. A shake is there from the beginning, because it lies over everything else and takes the camera from nobody. */
	public double[] spans(Kind kind, double t) {
		if (kind == Kind.CAMERA_SHAKE && seconds() >= LEAST) return new double[] {begins(), ends()};
		return new double[] {t, ends() - t >= LEAST ? ends() : t + USUAL};
	}

	/** When somebody last changed something, or null. */
	public @Nullable Instant touched() {
		return history.isEmpty() ? null : history.getLast().at;
	}

	/** The step that undo takes back next, or null. */
	public @Nullable Step undoable() {
		return history.reversed().stream().filter(one -> !one.undone).findFirst().orElse(null);
	}

	/** The step that redo does again next, or null. */
	public @Nullable Step redoable() {
		return history.stream().filter(one -> one.undone).findFirst().orElse(null);
	}

	// ---- the same scene with a change that is on its way

	public Scene withTurn(Facts.Turn turn) {
		return new Scene(id, recording, name, startTick, in, out, tracks, visible, export, turn, history, aiTurn, byAi, automaticMbps);
	}

	public Scene withTracks(List<Track> tracks) {
		return new Scene(id, recording, name, startTick, in, out, List.copyOf(tracks), visible, export, turn, history, aiTurn, byAi, automaticMbps);
	}

	Scene withRange(long startTick, @Nullable Double in, @Nullable Double out) {
		return new Scene(id, recording, name, startTick, in, out, tracks, visible, export, turn, history, aiTurn, byAi, automaticMbps);
	}

	/** With some of the settings of the video changed, by their names in the core. */
	public Scene withExport(JsonObject some) {
		JsonObject all = Json.GSON.toJsonTree(export).getAsJsonObject();
		some.entrySet().forEach(one -> all.add(one.getKey(), one.getValue()));
		return new Scene(id, recording, name, startTick, in, out, tracks, visible, Json.GSON.fromJson(all, Facts.ExportSettings.class), turn, history, aiTurn, byAi, automaticMbps);
	}

	Scene withVisible(JsonObject some) {
		Map<String, Boolean> all = new HashMap<>(visible);
		some.entrySet().forEach(one -> {
			if (one.getValue().isJsonNull()) all.remove(one.getKey());
			else all.put(one.getKey(), one.getValue().getAsBoolean());
		});
		return new Scene(id, recording, name, startTick, in, out, tracks, Map.copyOf(all), export, turn, history, aiTurn, byAi, automaticMbps);
	}

	Scene withName(String name) {
		return new Scene(id, recording, name, startTick, in, out, tracks, visible, export, turn, history, aiTurn, byAi, automaticMbps);
	}

	/** The next step is marked as undone, or the first undone one as done again. What it did is known only to the core. */
	Scene marked(boolean undone) {
		List<Step> steps = new ArrayList<>(history);
		int at = -1;
		for (int i = 0; i < steps.size(); i++) if (steps.get(i).undone != undone && (undone || at < 0)) at = i;
		if (at < 0) return this;
		Step old = steps.get(at);
		steps.set(at, new Step(old.by, old.at, old.turnId, old.action, undone, old.parts));
		return new Scene(id, recording, name, startTick, in, out, tracks, visible, export, turn, List.copyOf(steps), aiTurn, byAi, automaticMbps);
	}

	/** Changes one track. Another one that is not there any more stays away. */
	Scene withTrack(UUID id, UnaryOperator<Track> change) {
		return withTracks(tracks.stream().map(one -> one.id.equals(id) ? change.apply(one) : one).toList());
	}
}
