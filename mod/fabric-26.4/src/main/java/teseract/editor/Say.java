package teseract.editor;

import com.mojang.blaze3d.platform.InputConstants;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.InputQuirks;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.locale.Language;
import org.jspecify.annotations.Nullable;
import teseract.editor.model.Times;
import teseract.editor.model.Field;
import teseract.editor.model.Keys;
import teseract.editor.model.Kind;
import teseract.editor.model.Names;
import teseract.editor.model.Scene;
import teseract.editor.model.Scene.Part;
import teseract.editor.model.Scene.Track;
import teseract.editor.model.Way;
import teseract.link.Actor;
import teseract.link.Facts;

/** The words of the editor, in the language of the game. */
public final class Say {
	private Say() {}

	private static final String OURS = "teseract.editor.";

	public static String say(String key) {
		return Language.getInstance().getOrDefault(OURS + key);
	}

	public static String say(String key, Object... with) {
		return I18n.get(OURS + key, with);
	}

	public static String kind(Kind kind) {
		return say("kind." + kind.key());
	}

	/** What is dragged or typed there. */
	public static String field(Kind kind, Field field, boolean turnsAlong) {
		// Without the direction of the target, the offset is along the axes of the world.
		if (kind == Kind.TRACK_ENTITY && !turnsAlong) return say("field." + switch (field.name()) {
			case "offset_right" -> "x";
			case "offset_up" -> "y";
			default -> "z";
		});
		return say("field." + field.name());
	}

	public static String way(Way way) {
		return say("way." + way.key());
	}

	/** The name of a track. One that nobody chose is said in the words of today, see {@link Names}. */
	public static String track(Track track) {
		return Names.isUsual(track.kind(), track.name()) ? kind(track.kind()) : track.name();
	}

	/** The name of whoever it is, as in "claude-code" or "me". */
	public static String who(Actor who) {
		String ai = who.aiName();
		return ai == null ? say("me") : ai;
	}

	public static @Nullable String ai(Facts.Turn turn) {
		return new Actor(turn.holder()).aiName();
	}

	public static boolean isMine(Facts.Turn turn) {
		return turn.holder().equals("human");
	}

	/** Whether it is worth saying that it is the turn of the one who sits here: only if an AI has worked on the scene as well. */
	static boolean saysMine(Facts.Turn turn, @Nullable Scene scene) {
		return isMine(turn) && (scene == null || scene.knowsAi());
	}

	/** Who works on a scene, or when it was last changed. */
	public static String state(Facts.Turn turn, @Nullable Scene scene) {
		String ai = ai(turn);
		if (ai != null) return say("card.ai", ai);
		if (saysMine(turn, scene)) return say("card.me");
		Instant touched = scene == null ? null : scene.touched();
		return touched == null ? scene == null ? "" : say("card.new") : say("card.changed", ago(touched));
	}

	/** "Yesterday", "3 days ago". */
	public static String ago(Instant when) {
		Duration since = Duration.between(when, Instant.now());
		if (since.toMinutes() < 1) return say("ago.now");
		if (since.toHours() < 1) return say("ago.minutes", since.toMinutes());
		ZoneId zone = ZoneId.systemDefault();
		long days = java.time.temporal.ChronoUnit.DAYS.between(when.atZone(zone).toLocalDate(), Instant.now().atZone(zone).toLocalDate());
		if (days == 0) return say("ago.hours", since.toHours());
		return days == 1 ? say("ago.yesterday") : days < 30 ? say("ago.days", days) : date(when);
	}

	public static String date(Instant when) {
		return format(FormatStyle.MEDIUM, null).format(when);
	}

	static String dateAndTime(Instant when) {
		return format(FormatStyle.MEDIUM, FormatStyle.SHORT).format(when);
	}

	private static DateTimeFormatter format(FormatStyle date, @Nullable FormatStyle time) {
		DateTimeFormatter form = time == null ? DateTimeFormatter.ofLocalizedDate(date) : DateTimeFormatter.ofLocalizedDateTime(date, time);
		return form.withZone(ZoneId.systemDefault()).withLocale(Locale.forLanguageTag(Minecraft.getInstance().getLanguageManager().getSelected().replace('_', '-')));
	}

	/** What a move of the hand did, such as "moved a field of view keyframe". */
	public static String step(Scene.Step first, @Nullable Scene scene) {
		if (first.action().equals("undo_ai_turn")) return say("step.undo_ai_turn");
		if (first.action().equals("undo")) return say("step.undo");
		if (first.action().equals("keyframes_one_speed")) return say("step.keyframes_one_speed");
		if (first.parts().isEmpty()) return say("step." + first.action());
		Part added = first.added();
		if (added != null) return say(first.bends() ? "step.keyframe.added.bends" : "step.keyframe.added", track(added, scene));
		List<Part> together = first.together();
		if (!together.isEmpty()) return say("step.tracks.added", String.join(", ", together.stream().map(one -> track(one, scene)).toList()));
		Part part = first.parts().getFirst();
		for (Part one : first.parts()) if (one.part().equals("track")) part = one;
		String track = track(part, scene), how = part.how() == null ? "changed" : part.how();
		return switch (part.part()) {
			case "track" -> say("step.track." + how, track);
			case "keyframe", "timelapse" -> {
				long count = first.keyframes();
				if (first.track() == null) yield say("step.keyframes.many." + how, count);
				yield count > 1 ? say("step.keyframes." + how, track, count) : say("step.keyframe." + how, track);
			}
			case "track_name", "track_color", "track_enabled", "track_settings" -> say("step." + part.part(), track);
			default -> say("step." + part.part());
		};
	}

	private static String track(Part part, @Nullable Scene scene) {
		Track there = scene == null || part.trackId() == null ? null : scene.track(part.trackId());
		if (there != null) return track(there);
		String name = part.name();
		if (name == null) return say("some_track");
		Kind usual = Names.kindOf(name);
		return usual == null ? name : kind(usual);
	}

	/** What stayed as it was when everything of an AI was taken back. Each thing once. */
	public static List<String> kept(List<Part> kept, @Nullable Scene scene) {
		return kept.stream().map(one -> switch (one.part()) {
			case "keyframe", "timelapse" -> say("kept.keyframe", track(one, scene));
			case "track", "track_name", "track_color", "track_enabled", "track_settings" -> say("kept." + one.part(), track(one, scene));
			default -> say("kept." + one.part());
		}).distinct().toList();
	}

	/** The kind of a creature, from the names of the game: {@code minecraft:zombie}. */
	static String creature(String type) {
		int colon = type.indexOf(':');
		String key = "entity." + type.substring(0, Math.max(0, colon)) + "." + type.substring(colon + 1).replace('/', '.');
		return Language.getInstance().getOrDefault(key, type.substring(colon + 1));
	}

	/** Enough of an id to tell two nameless ones apart. */
	static String brief(UUID id) {
		return id.toString().substring(0, 4);
	}

	/** What stands beside a keyframe on the timeline. */
	static String brief(Track track, Scene.Key key) {
		return track.kind().brief(key.value()) + days(track, key);
	}

	/** All the numbers of a keyframe, for a row that has room for them. */
	static String numbers(Track track, Scene.Key key) {
		List<Field> fields = track.kind().fields;
		StringBuilder all = new StringBuilder();
		for (int i = 0; i < fields.size(); i++) all.append(i == 0 ? "" : "  ").append(fields.get(i).show(key.value().get(i)));
		return all + days(track, key);
	}

	/** What a row is, for the line below its name: its kind, whom it follows, and how many keyframes it has. */
	static String about(Studio studio, Track track) {
		UUID target = track.target();
		String kind = kind(track.kind()), what = kind.equals(track(track)) ? "" : kind + " · ", whom = target == null ? "" : studio.name(target) + " · ";
		return what + whom + say("row.keys", track.keys().size());
	}

	/** Which day a time of day belongs to, if it is not that of the first keyframe. */
	static String days(Track track, Scene.Key key) {
		long days = track.days(key);
		return days == 0 ? "" : " " + say(Math.abs(days) == 1 ? "day.other" : "days.other", (days > 0 ? "+" : "−") + Math.abs(days));
	}

	/** How long the video of a scene is. Without any length it says how far the scene is. */
	static String length(@Nullable Scene scene) {
		if (scene == null) return "";
		double seconds = scene.seconds();
		return seconds >= 60 ? Times.length(seconds) : seconds > 0 ? say("seconds", Times.number(seconds, seconds < 10 ? 1 : 0)) : say(noLength(scene));
	}

	/** What a scene without a length is told to be: empty, with a single keyframe, or with several at the same moment. */
	private static String noLength(Scene scene) {
		long keys = scene.tracks().stream().mapToLong(one -> one.keys().size()).sum();
		return keys == 0 ? "length.empty" : keys == 1 ? "length.one" : "length.none";
	}

	/** What gives a scene its length, for one that has none. */
	static String lengthTip(Scene scene) {
		return say(noLength(scene).equals("length.empty") ? "length.empty.tip" : "length.none.tip");
	}

	/** A key as people know it, such as "Ctrl Z". */
	public static String key(Keys.Combo key) {
		String name = InputConstants.Type.KEYBOARD.getOrCreate(key.key()).getDisplayName().getString();
		String command = InputQuirks.REPLACE_CTRL_KEY_WITH_CMD_KEY ? "⌘ " : "Ctrl ";
		return (key.command() ? command : "") + (key.alt() ? InputQuirks.REPLACE_CTRL_KEY_WITH_CMD_KEY ? "⌥ " : "Alt " : "") + (key.shift() ? "Shift " : "") + (name.length() == 1 ? name.toUpperCase(Locale.ROOT) : name);
	}

	/** What somebody presses, for {@link Editor#keys}. */
	public static Keys.Combo pressed(KeyEvent event) {
		return Keys.Combo.of(event.key(), event.keycode(), UiScreen.command(event), UiScreen.shift(event), UiScreen.alt());
	}

	/** The key of an action as it is set now. */
	public static String key(Keys.Action action) {
		return key(Editor.keys().of(action).getFirst());
	}

	/** Bytes as people know them: "1.2 GB". */
	public static String size(long bytes) {
		double number = bytes;
		int step = 0;
		while (number >= 1000 && step < 4) {
			number /= 1000;
			step++;
		}
		return Times.number(number, number < 10 && step > 1 ? 1 : 0) + " " + List.of("B", "KB", "MB", "GB", "TB").get(step);
	}

	/** How fast something is watched. */
	static String pace(double pace) {
		return (pace < 0 ? "−" : "") + Times.number(Math.abs(pace), 2) + "×";
	}
}
