package teseract.editor.windows;

import static teseract.editor.Say.say;
import static teseract.editor.ui.Theme.*;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import teseract.editor.Editor;
import teseract.editor.EditorWindow;
import teseract.editor.Studio;
import teseract.editor.model.Preferences;
import teseract.editor.model.Problems;
import teseract.editor.model.Times;
import teseract.editor.ui.Ui;
import teseract.editor.ui.Ui.Change;
import teseract.editor.ui.Ui.Font;
import teseract.editor.ui.Ui.Phase;

/** The settings of Teseract. All of them have a value that works, so nobody has to come here. */
final class SettingsWindow implements EditorWindow {
	private static final List<String> LANGUAGES = List.of("auto", "ko", "en");
	/** What the button for the first guide does. */
	static Runnable guide = () -> {};

	private @Nullable Trouble trouble;
	private String said = "";
	private double workers = Double.NaN, memory = Double.NaN;

	@Override
	public int width() {
		return 660;
	}

	@Override
	public int height() {
		return 760;
	}

	@Override
	public void opened(@Nullable Studio studio) {
		trouble = null;
		said = "";
		Editor.preferences().refresh();
		Editor.problems().refresh();
	}

	@Override
	public float draw(Ui ui, @Nullable Studio studio, float x, float y, float w, float h) {
		Preferences all = Editor.preferences();
		float top = ui.beginScroll("settings", x, y, w, h);
		Form form = new Form(ui, x, top, w - ui.p(12), 200);
		if (!all.isThere()) {
			ui.text(Font.SMALL, x, top + ui.p(12), DETAIL, Form.waiting());
			ui.endScroll(top + ui.p(24));
			return ui.p(24);
		}
		form.trouble(trouble);
		if (!said.isEmpty()) form.words(said);
		for (Problems.Problem one : Editor.problems().all()) form.trouble(new Trouble(one.message(), one.hint()));

		form.title(say("settings.recording"));
		toggle(form, all, "auto_record");
		toggle(form, all, "marker_on_dimension_change");
		form.line();

		form.title(say("settings.files"));
		path(form, all, "recordings_dir");
		path(form, all, "exports_dir");
		path(form, all, "ffmpeg_path");
		form.words(say("settings.ffmpeg_path.what"));
		form.line();

		form.title(say("settings.workers"));
		form.words(say("settings.workers.what"));
		form.name(say("settings.worker_max"));
		workers = number(form, all, "worker_max", workers, 1, 16, 1, "");
		form.name(say("settings.worker_memory_gb"));
		memory = number(form, all, "worker_memory_gb", memory, 1, 64, 0.5, " GB");
		form.line();

		form.title(say("settings.others"));
		form.name(say("settings.language"));
		String language = all.text("language");
		int picked = ui.choose("language", form.field(), form.y, ui.p(220), ui.p(CONTROL), say("settings.language." + (language == null ? "auto" : language)), LANGUAGES.stream().map(one -> say("settings.language." + one)).toList());
		if (picked >= 0) set(all, "language", new JsonPrimitive(LANGUAGES.get(picked)));
		form.next();
		form.words(say("settings.language.what"));
		form.name(say("settings.guide"));
		String again = say("settings.guide.again");
		if (ui.button("guide", form.field(), form.y, ui.buttonWidth(Font.REGULAR, again), ui.p(CONTROL), again)) {
			guide.run();
			said = say("settings.guide.said");
		}
		form.y += ui.p(CONTROL);
		ui.endScroll(form.y);
		return form.y - top;
	}

	private void toggle(Form form, Preferences all, String key) {
		if (form.toggle(key, form.x, say("settings." + key), all.on(key))) set(all, key, new JsonPrimitive(!all.on(key)));
		form.y += form.ui.p(36);
	}

	/** Gives what is shown while somebody drags it. */
	private double number(Form form, Preferences all, String key, double shown, double least, double most, double step, String unit) {
		double now = all.number(key), show = Double.isNaN(shown) ? now : shown;
		Change change = form.ui.number(key, form.field(), form.y, form.ui.p(110), form.ui.p(CONTROL), "", now, Times.number(show, 1) + unit, Times.number(least, 1) + unit, Times.number(most, 1) + unit, (from, pixels) -> Math.clamp(Math.rint((from + pixels / 20) / step) * step, least, most), text -> {
			double value = Times.parseNumber(text.replaceAll("[^0-9.,]", ""));
			return value >= least && value <= most ? Math.rint(value / step) * step : Double.NaN;
		});
		form.ui.tip(say("settings." + key + ".tip"));
		form.next();
		if (change == null) return Double.NaN;
		if (change.phase() == Phase.DRAGS) return change.value();
		if (change.phase() == Phase.DONE) set(all, key, step == 1 ? new JsonPrimitive((int) change.value()) : new JsonPrimitive(change.value()));
		return Double.NaN;
	}

	private void path(Form form, Preferences all, String key) {
		Ui ui = form.ui;
		form.name(say("settings." + key));
		String now = all.text(key), pick = say("settings.pick"), usual = say("settings.usual");
		float pw = ui.p(CONTROL), uw = now == null ? 0 : ui.buttonWidth(Font.SMALL, usual) + ui.p(4), room = form.right() - form.field() - pw - uw - ui.p(4);
		boolean moves = all.isChanging();
		String field = "path" + key;
		if (ui.isTyping(field)) {
			String typed = ui.typed(field, form.field(), form.y, room, ui.p(CONTROL), Font.SMALL);
			if (typed != null) set(all, key, typed.isBlank() ? JsonNull.INSTANCE : new JsonPrimitive(typed.strip()));
		} else {
			if (ui.hitBelow(field, form.field(), form.y, room, ui.p(CONTROL)) && !moves) ui.type(field, now == null ? "" : now);
			if (ui.hovered) ui.pointer(Ui.Pointer.TEXT);
			ui.rect(form.field(), form.y, room, ui.p(CONTROL), GRAY_25, RADIUS);
			ui.frame(form.field(), form.y, room, ui.p(CONTROL), ui.hovered ? GRAY_500 : GRAY_300, RADIUS);
			boolean mine = all.isChanging(key);
			String text = mine ? say(key.equals("ffmpeg_path") ? "settings.checking" : "settings.changing") : now == null ? say("settings." + key + ".usual") : Form.path(ui, Font.SMALL, now, room - ui.p(20));
			ui.text(Font.SMALL, form.field() + ui.p(10), form.middle(), now == null || mine ? DETAIL : TEXT, ui.fit(Font.SMALL, text, room - ui.p(16)));
			ui.tip(now == null ? say("settings.path.tip") : now);
		}
		// This moves files, so it says what it does and does not look like a way to empty the field.
		if (now != null && ui.button("usual" + key, form.right() - pw - uw, form.y + ui.p(2), uw - ui.p(4), ui.p(28), usual, Ui.Look.QUIET, !moves)) set(all, key, JsonNull.INSTANCE);
		if (ui.button("pick" + key, form.right() - pw, form.y, pw, ui.p(CONTROL), Ui.Sign.FOLDER, Ui.Look.PLAIN, !moves)) Outside.hands.pick(!key.equals("ffmpeg_path"), now, path -> {
			if (path != null) set(all, key, new JsonPrimitive(path));
		});
		ui.tip(pick);
		form.next();
	}

	private void set(Preferences all, String key, JsonElement value) {
		trouble = null;
		said = "";
		all.set(key, value).whenComplete((answer, failure) -> {
			if (failure != null) trouble = Trouble.of(failure);
			else said = left(answer);
		});
	}

	/** Files that could not go along when a folder moved. */
	static String left(JsonObject answer) {
		return answer.has("left") ? say("settings.left", answer.getAsJsonArray("left").size(), answer.getAsJsonArray("left").get(0).getAsJsonObject().get("path").getAsString()) : "";
	}

	/** For other windows. {@code said} hears what could not go along, or nothing at all. */
	static void pickFolder(String key, @Nullable Path now, Consumer<String> said, Consumer<Throwable> failed) {
		Outside.hands.pick(true, now == null ? null : now.toString(), path -> {
			if (path != null) Editor.preferences().set(key, new JsonPrimitive(path)).whenComplete((answer, failure) -> {
				if (failure != null) failed.accept(failure);
				else said.accept(left(answer));
			});
		});
	}

	static void pickFfmpeg(Runnable then, Consumer<Throwable> failed) {
		Outside.hands.pick(false, null, path -> {
			if (path != null) Editor.preferences().set("ffmpeg_path", new JsonPrimitive(path)).whenComplete((_, failure) -> {
				if (failure != null) failed.accept(failure);
				else then.run();
			});
		});
	}
}
