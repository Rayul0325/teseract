package teseract.editor.model;

import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import teseract.editor.model.Scene.Key;
import teseract.editor.model.Scene.Track;

/** Copied keyframes. They can go to another moment, another track of the same kind, or another scene. */
public record Clip(List<Row> rows) {
	/** Those of one track. Their times count from the first one of all that were copied. */
	public record Row(UUID track, Kind kind, String name, int color, JsonObject settings, List<Key> keys) {}

	/** Null if nothing is picked. */
	public static @Nullable Clip of(Scene scene, Picks picks) {
		List<Picks.Picked> all = picks.in(scene);
		if (all.isEmpty()) return null;
		double first = all.stream().mapToDouble(one -> one.key().t()).min().orElse(0);
		List<Row> rows = new ArrayList<>();
		for (Track track : scene.tracks()) {
			List<Key> keys = all.stream().filter(one -> one.track() == track).map(one -> one.key().at(one.key().t() - first)).toList();
			if (!keys.isEmpty()) rows.add(new Row(track.id(), track.kind(), track.name(), track.color(), track.settings(), keys));
		}
		return new Clip(rows);
	}

	/** Where a row goes: the track it came from, or the picked one, or the first of its kind. Null if the scene needs a new one. */
	public @Nullable Track target(Scene scene, Row row, @Nullable UUID picked) {
		Track own = scene.track(row.track), chosen = picked == null ? null : scene.track(picked);
		if (chosen != null && chosen.kind() == row.kind && rows.size() == 1) return chosen;
		return own != null ? own : scene.first(row.kind);
	}

	/** The keyframes of a row at their new places. */
	public static List<Desk.Put> puts(Row row, UUID track, double at) {
		return row.keys.stream().map(key -> new Desk.Put(track, row.kind, null, at + key.t(), key.value(), key.way(), key.in(), key.out(), key.ease())).toList();
	}
}
