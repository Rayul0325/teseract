package teseract.editor.model;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.jspecify.annotations.Nullable;
import teseract.link.Facts;
import teseract.link.Json;

/** The recordings, and the scenes of one of them, as lists. They ask again when the core says that something changed. */
public final class Shelf {
	/** A scene in a list. */
	public record Card(UUID id, String name, Facts.Turn turn) {}

	private final Tools tools;
	private final Runnable changed;
	private final Refresh recordings = new Refresh(this::askRecordings), scenes = new Refresh(this::askScenes);
	private @Nullable List<Facts.RecordingInfo> all;
	private @Nullable List<Card> cards;
	private @Nullable UUID recording;
	private @Nullable Throwable problem;
	private final Map<UUID, Scene> details = new HashMap<>();
	private final Set<UUID> asked = new HashSet<>();

	/** {@code changed} hears whenever something here is different. */
	public Shelf(Tools tools, Runnable changed) {
		this.tools = tools;
		this.changed = changed;
	}

	// ---- recordings

	/** The newest first, or null until they are known. */
	public @Nullable List<Facts.RecordingInfo> recordings() {
		return all;
	}

	/** Why the last question had no answer, or null. */
	public @Nullable Throwable problem() {
		return problem;
	}

	public void refreshRecordings() {
		recordings.now();
	}

	private CompletableFuture<?> askRecordings() {
		return Pages.all(tools, "recordings_list", new JsonObject()).handle((found, failure) -> {
			problem = failure;
			if (failure == null) {
				List<Facts.RecordingInfo> read = new ArrayList<>();
				for (JsonElement one : found) read.add(Json.GSON.fromJson(one, Facts.RecordingInfo.class));
				read.sort(Comparator.comparing(Facts.RecordingInfo::createdAt).reversed());
				all = List.copyOf(read);
			}
			changed.run();
			return null;
		});
	}

	public Facts.@Nullable RecordingInfo recording(UUID id) {
		if (all != null) for (Facts.RecordingInfo one : all) if (one.id().equals(id)) return one;
		return null;
	}

	// ---- the scenes of one recording

	/** Whose scenes are wanted. */
	public void open(@Nullable UUID recording) {
		if (recording != null && recording.equals(this.recording)) return;
		this.recording = recording;
		cards = null;
		details.clear();
		asked.clear();
		if (recording != null) scenes.now();
	}

	public @Nullable UUID open() {
		return recording;
	}

	/** By name, or null until they are known. */
	public @Nullable List<Card> scenes() {
		return cards;
	}

	public void refreshScenes() {
		if (recording != null) scenes.now();
	}

	/** What {@code turn_changed} said since the last question. */
	private final Map<UUID, Facts.Turn> news = new HashMap<>();

	private CompletableFuture<?> askScenes() {
		UUID of = recording;
		news.clear();
		if (of == null) return CompletableFuture.completedFuture(null);
		JsonObject args = new JsonObject();
		args.addProperty("recording_id", of.toString());
		return Pages.all(tools, "scenes_list", args).handle((found, failure) -> {
			if (!of.equals(recording)) {
				scenes.now();
				return null;
			}
			if (failure == null) {
				List<Card> read = new ArrayList<>();
				for (JsonElement one : found) {
					JsonObject card = one.getAsJsonObject();
					UUID id = UUID.fromString(card.get("id").getAsString());
					Facts.Turn turn = news.get(id);
					read.add(new Card(id, card.get("name").getAsString(), turn != null ? turn : Json.GSON.fromJson(card.get("turn"), Facts.Turn.class)));
				}
				cards = List.copyOf(read);
			} else if (cards == null) {
				cards = List.of();
			}
			changed.run();
			return null;
		});
	}

	/** {@code turn_changed}. */
	public void turn(UUID scene, Facts.Turn turn) {
		news.put(scene, turn);
		if (cards == null) return;
		cards = cards.stream().map(one -> one.id.equals(scene) ? new Card(one.id, one.name, turn) : one).toList();
	}

	/** {@code scene_changed}. */
	public void changed(UUID scene) {
		asked.remove(scene);
	}

	/** All about a scene in the list, once somebody has asked for it. It stays as it was while a newer one is on its way. */
	public @Nullable Scene details(UUID scene) {
		if (asked.add(scene) && tools.isLinked()) {
			JsonObject args = new JsonObject();
			args.addProperty("scene_id", scene.toString());
			tools.call("scene_get", args).thenAccept(answer -> {
				details.put(scene, Scene.read(answer));
				changed.run();
			}).exceptionally(_ -> null);
		}
		return details.get(scene);
	}

	/** There is a core again. */
	public void linked() {
		asked.clear();
		recordings.now();
		refreshScenes();
	}
}
