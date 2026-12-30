package teseract.editor.model;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import teseract.link.CoreFailure;
import teseract.link.Failures;

/** A core with one scene that answers only when a test wants it to. */
final class FakeCore implements Tools {
	record Call(String tool, JsonObject args, CompletableFuture<JsonElement> answer) {}

	final ArrayDeque<Call> open = new ArrayDeque<>();
	final List<String> heard = new ArrayList<>();
	boolean linked = true;
	JsonObject scene;

	static final UUID SCENE = new UUID(0, 1), RECORDING = new UUID(0, 2), FOV = new UUID(0, 10), CAMERA = new UUID(0, 11), TURN = new UUID(0, 20);

	FakeCore() {
		scene = JsonParser.parseString("""
				{"id": "%s", "recording_id": "%s", "name": "one", "created_by": "human", "start_tick": 0, "in_point": null, "out_point": null, "track_count": 2,
				 "turn": {"turn_id": null, "holder": "none", "since": "2026-12-24T01:02:03.004Z", "taken_back": false},
				 "tracks": [
				  {"id": "%s", "kind": "fov", "name": "fov", "color": "#0a9a80", "enabled": true, "settings": {}, "keyframes": []},
				  {"id": "%s", "kind": "camera", "name": "camera", "color": "#188edc", "enabled": true, "settings": {}, "keyframes": []}],
				 "export_settings": {"width": 1920, "height": 1080, "fps": 60, "format": "mp4_h264", "bitrate_mbps": null, "show_hud": false, "show_hand": false, "show_nametags": false, "audio": true, "game_music": false},
				 "history": [], "history_count": 0, "by_ai": []}""".formatted(SCENE, RECORDING, FOV, CAMERA)).getAsJsonObject();
	}

	@Override
	public CompletableFuture<JsonElement> call(String tool, JsonObject args) {
		CompletableFuture<JsonElement> answer = new CompletableFuture<>();
		heard.add(tool);
		if (linked) open.add(new Call(tool, args.deepCopy(), answer));
		else answer.completeExceptionally(Failures.of(CoreFailure.NO_LINK));
		return answer;
	}

	@Override
	public boolean isLinked() {
		return linked;
	}

	/** Steps of the history: "human keyframe_set" or "ai:x keyframe_set undone". */
	void history(String... steps) {
		JsonArray all = new JsonArray();
		for (String one : steps) {
			String[] part = one.split(" ");
			all.add(JsonParser.parseString("""
					{"by": "%s", "at": "2026-12-24T01:00:00Z", "turn_id": "%s", "action": "%s", "undone": %s, "parts": [{"part": "keyframe", "track_id": "%s", "keyframe_id": "%s", "how": "added"}]}""".formatted(part[0], TURN, part[1],
					part.length > 2, FOV, UUID.randomUUID())));
		}
		scene.add("history", all);
	}

	/** Everything that was asked for but the questions for the scene. */
	List<String> edits() {
		return heard.stream().filter(one -> !one.equals("scene_get")).toList();
	}

	/** Does the oldest thing that was asked for. */
	Call next() {
		Call call = open.remove();
		JsonObject answer = new JsonObject();
		switch (call.tool) {
			case "scene_get" -> answer = scene.deepCopy();
			case "keyframe_set" -> answer.addProperty("keyframe_id", set(call.args).toString());
			case "keyframes_set_bulk" -> {
				JsonArray ids = new JsonArray();
				for (JsonElement one : call.args.getAsJsonArray("keyframes")) ids.add(set(one.getAsJsonObject()).toString());
				answer.add("keyframe_ids", ids);
			}
			case "track_add_with_keyframes" -> {
				answer.addProperty("track_id", UUID.randomUUID().toString());
				JsonArray ids = new JsonArray();
				for (JsonElement _ : call.args.getAsJsonArray("keyframes")) ids.add(UUID.randomUUID().toString());
				answer.add("keyframe_ids", ids);
			}
			case "undo_ai_turn" -> {
				answer.addProperty("changed", true);
				answer.addProperty("partial", false);
				answer.add("kept", new JsonArray());
				scene.remove("ai_turn");
			}
			case "scene_rename" -> scene.add("name", call.args.get("name"));
			default -> {}
		}
		call.answer.complete(answer);
		return call;
	}

	private UUID set(JsonObject edit) {
		for (JsonElement one : scene.getAsJsonArray("tracks")) {
			JsonObject track = one.getAsJsonObject();
			if (!track.get("id").equals(edit.get("track_id"))) continue;
			UUID id = edit.has("keyframe_id") ? UUID.fromString(edit.get("keyframe_id").getAsString()) : UUID.randomUUID();
			JsonArray keys = track.getAsJsonArray("keyframes");
			// Without an id it is the one at this moment, if there is one.
			if (!edit.has("keyframe_id")) for (JsonElement key : keys) if (Math.abs(key.getAsJsonObject().get("t").getAsDouble() - edit.get("t").getAsDouble()) < Scene.SAME) id = UUID.fromString(key.getAsJsonObject().get("id").getAsString());
			for (int i = keys.size() - 1; i >= 0; i--) if (keys.get(i).getAsJsonObject().get("id").getAsString().equals(id.toString())) keys.remove(i);
			JsonObject key = new JsonObject();
			key.addProperty("id", id.toString());
			key.add("t", edit.get("t"));
			key.add("value", edit.get("value"));
			key.addProperty("interpolation", edit.has("interpolation") ? edit.get("interpolation").getAsString() : "smooth");
			for (String slope : List.of("tangent_in", "tangent_out", "reach_in", "reach_out", "pace_in", "pace_out")) if (edit.has(slope)) key.add(slope, edit.get(slope));
			int at = 0;
			while (at < keys.size() && keys.get(at).getAsJsonObject().get("t").getAsDouble() < edit.get("t").getAsDouble()) at++;
			List<JsonElement> all = new ArrayList<>(keys.asList());
			all.add(at, key);
			JsonArray sorted = new JsonArray();
			all.forEach(sorted::add);
			track.add("keyframes", sorted);
			return id;
		}
		throw new AssertionError("no such track");
	}

	void all() {
		while (!open.isEmpty()) next();
	}

	void fail(String code) {
		open.remove().answer.completeExceptionally(Failures.of(code));
	}

	/** The link breaks: nothing that was asked for gets an answer. */
	void breaks() {
		linked = false;
		while (!open.isEmpty()) fail(CoreFailure.NO_LINK);
	}
}
