package teseract.editor.windows;

import static teseract.editor.Say.say;
import static teseract.editor.ui.Theme.*;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import teseract.core.Core;
import teseract.editor.CoreTools;
import teseract.editor.Deleted;
import teseract.editor.Editor;
import teseract.editor.EditorWindow;
import teseract.editor.Say;
import teseract.editor.Studio;
import teseract.editor.model.Desk;
import teseract.editor.model.Scene;
import teseract.editor.model.Shelf;
import teseract.editor.model.Times;
import teseract.editor.model.Videos;
import teseract.editor.ui.Ui;
import teseract.editor.ui.Ui.Change;
import teseract.editor.ui.Ui.Font;
import teseract.editor.ui.Ui.Look;
import teseract.editor.ui.Ui.Phase;
import teseract.link.Facts;
import teseract.link.ToGame;

/** Makes a video of the open scene, and shows how far all the videos are. */
final class VideoWindow implements EditorWindow {
	private record Size(String name, int width, int height) {}

	private static final List<Size> SIZES = List.of(new Size("fhd", 1920, 1080), new Size("qhd", 2560, 1440), new Size("uhd", 3840, 2160), new Size("shorts", 1080, 1920), new Size("hd", 1280, 720));
	private static final List<Double> RATES = List.of(24.0, 30.0, 60.0);
	private static final List<String> FORMATS = List.of("mp4_h264", "mp4_h265", "png_sequence");
	private static final URI FFMPEG = URI.create("https://ffmpeg.org/download.html");

	private final Videos videos = new Videos(new CoreTools());
	/** The scene whose video begins as soon as the core has all edits. */
	private @Nullable UUID wanted;
	private boolean starting;
	/** Whoever has pressed "cancel" is asked once more. */
	private @Nullable UUID asks;
	private @Nullable Trouble trouble;
	/** What is worth knowing, though nothing went wrong. */
	private String said = "";
	private boolean open;
	private final Deleted gone = new Deleted();

	VideoWindow() {
		Core.client().on(ToGame.ExportChanged.class, news -> videos.heard(news.job()));
		Core.client().on(ToGame.LibraryChanged.class, news -> {
			if (news.what() == Facts.Library.SETTINGS) videos.forgetFolder();
			if (news.what() == Facts.Library.TRASH && videos.isKnown()) videos.refresh();
			if (news.what() == Facts.Library.TRASH) gone.look(new CoreTools());
		});
	}

	/** For tests. */
	Videos videos() {
		return videos;
	}

	@Override
	public int width() {
		return 1000;
	}

	@Override
	public int height() {
		return 760;
	}

	@Override
	public boolean isAboutScene() {
		return true;
	}

	@Override
	public void linked() {
		videos.forgetFolder();
		if (open) videos.refresh();
	}

	@Override
	public void opened(@Nullable Studio studio) {
		open = true;
		said = "";
		trouble = null;
		asks = null;
		videos.refresh();
	}

	@Override
	public void closed(@Nullable Studio studio) {
		open = false;
		wanted = null;
	}

	@Override
	public float draw(Ui ui, @Nullable Studio studio, float x, float y, float w, float h) {
		videos.look(System.nanoTime());
		float gap = ui.p(48), left = Math.round((w - gap) * 0.54F);
		Scene scene = Objects.requireNonNull(studio).scene();
		Desk desk = studio.desk();
		float foot = ui.p(56), begin = ui.beginScroll("video", x, y, left + ui.p(12), h - foot), end = begin + ui.p(24);
		if (scene == null || desk == null) ui.text(Font.SMALL, x, begin + ui.p(12), DETAIL, Form.waiting());
		else end = settings(ui, studio, desk, scene, x, begin, left);
		ui.endScroll(end);
		if (scene != null && desk != null) start(ui, desk, scene, x, y + h - ui.p(40), left);
		ui.down(x + left + gap / 2, y, h, GRAY_200);
		// The list can be long. It takes the room that there is, and asks for some if there is little on the left.
		return Math.max(end - begin + foot, list(ui, studio, x + left + gap, y, w - left - gap + ui.p(12), h));
	}

	// ---- how it should be

	private static JsonObject one(String name, JsonElement value) {
		JsonObject some = new JsonObject();
		some.add(name, value);
		return some;
	}

	private static JsonObject size(int width, int height) {
		JsonObject some = new JsonObject();
		some.addProperty("width", width);
		some.addProperty("height", height);
		return some;
	}

	private float settings(Ui ui, Studio studio, Desk desk, Scene scene, float x, float y, float w) {
		Facts.ExportSettings now = scene.export();
		Form form = new Form(ui, x, y, w, 116);
		ui.text(Font.BOLD, x, form.y + ui.p(10), INK, ui.fit(Font.BOLD, scene.name(), w));
		form.y += ui.p(24);
		if (scene.seconds() > 0) form.words(say("video.part", Times.number(scene.seconds(), 1), Times.code(scene.begins(), scene.fps()), Times.code(scene.ends(), scene.fps())));
		else {
			form.trouble(new Trouble(say("video.no_length"), say("video.no_length.hint", Say.key(teseract.editor.model.Keys.Action.MARK_IN), Say.key(teseract.editor.model.Keys.Action.MARK_OUT))));
			String whole = say("video.whole");
			if (ui.button("whole", x, form.y, ui.buttonWidth(Font.REGULAR, whole), ui.p(CONTROL), whole, Look.LIGHT, true)) studio.useWholeRecording();
			ui.tip(say("video.whole.tip"));
			form.next();
		}
		if (studio.rows().isAlone()) form.trouble(new Trouble(say("row.only.on"), say("video.all_rows")));

		form.y += ui.p(8);
		// The size, as one of the usual ones or as two numbers.
		form.name(say("video.shape"));
		float fx = form.field(), fw = form.right() - fx;
		Size same = SIZES.stream().filter(one -> one.width == now.width() && one.height == now.height()).findFirst().orElse(null);
		List<String> names = new ArrayList<>();
		for (Size one : SIZES) names.add(name(one));
		int picked = ui.choose("size", fx, form.y, fw, ui.p(CONTROL), same == null ? say("video.size.own") : name(same), names);
		if (picked >= 0) desk.export(size(SIZES.get(picked).width, SIZES.get(picked).height));
		form.next();
		float each = (fw - ui.p(24)) / 2;
		side(ui, desk, "width", fx, form.y, each, now.width());
		ui.textCentered(Font.REGULAR, fx + each, ui.p(24), form.middle(), DETAIL, "×");
		side(ui, desk, "height", fx + each + ui.p(24), form.y, each, now.height());
		form.next();

		form.name(say("video.fps"));
		float numbers = ui.p(96), segments = fw - numbers - ui.p(8);
		String[] rates = RATES.stream().map(one -> Times.number(one, 0)).toArray(String[]::new);
		int rate = ui.segments("fps", fx, form.y, segments, ui.p(CONTROL), RATES.indexOf(now.fps()), rates);
		if (rate >= 0) desk.export(one("fps", new JsonPrimitive(RATES.get(rate))));
		Change fps = ui.number("fpsown", form.right() - numbers, form.y, numbers, ui.p(CONTROL), "", now.fps(), Times.number(now.fps(), 3), "1", "1000", (from, pixels) -> Math.clamp(Math.rint(from + pixels / 4), 1, 240), text -> between(Times.parseNumber(text), 1, 1000));
		ui.tip(say("video.fps.tip"));
		change(desk, fps, value -> one("fps", new JsonPrimitive(value)));
		form.next();

		form.line();
		form.name(say("video.format"));
		List<String> formats = FORMATS.stream().map(one -> say("video.format." + one)).toList();
		int format = ui.choose("format", fx, form.y, fw, ui.p(CONTROL), say("video.format." + now.format()), formats);
		if (format >= 0) desk.export(one("format", new JsonPrimitive(FORMATS.get(format))));
		form.next();

		form.name(say("video.quality"));
		boolean pictures = now.format().equals("png_sequence"), auto = now.bitrateMbps() == null;
		if (pictures) {
			ui.text(Font.SMALL, fx, form.middle(), DETAIL, ui.fit(Font.SMALL, say("video.quality.png"), fw));
		} else {
			int way = ui.segments("quality", fx, form.y, auto ? fw : segments, ui.p(CONTROL), auto ? 0 : 1, say("video.quality.auto"), say("video.quality.own"));
			ui.tip(say("video.quality.tip"));
			if (way == 0 && !auto) desk.export(one("bitrate_mbps", JsonNull.INSTANCE));
			if (way == 1 && auto) desk.export(one("bitrate_mbps", new JsonPrimitive(automatic(scene))));
			if (!auto) {
				double rateNow = Objects.requireNonNull(now.bitrateMbps());
				Change mbps = ui.number("mbps", form.right() - numbers, form.y, numbers, ui.p(CONTROL), "", rateNow, Times.number(rateNow, 1) + " Mbps", "0.1", "2000", (from, pixels) -> Math.clamp(Math.rint(from + pixels / 4), 1, 1000), text -> between(Times.parseNumber(text.replaceAll("[^0-9.,]", "")), 0.1, 2000));
				change(desk, mbps, value -> one("bitrate_mbps", new JsonPrimitive(value)));
			}
		}
		form.next();

		form.line();
		form.name(say("video.shows"));
		float half = fw / 2;
		if (form.toggle("hud", fx, say("video.hud"), now.showHud())) desk.export(one("show_hud", new JsonPrimitive(!now.showHud())));
		if (form.toggle("hand", fx + half, say("video.hand"), now.showHand())) desk.export(one("show_hand", new JsonPrimitive(!now.showHand())));
		form.y += ui.p(30);
		if (form.toggle("tags", fx, say("video.tags"), now.showNametags())) desk.export(one("show_nametags", new JsonPrimitive(!now.showNametags())));
		form.next();
		form.name(say("video.sound"));
		if (form.toggle("audio", fx, say("video.audio"), now.audio())) desk.export(one("audio", new JsonPrimitive(!now.audio())));
		if (form.toggle("music", fx + half, say("video.music"), now.gameMusic())) desk.export(one("game_music", new JsonPrimitive(!now.gameMusic())));
		form.next();

		form.line();
		form.name(say("video.folder"));
		Path folder = videos.folder();
		String open = say("video.folder.open"), other = say("video.folder.other");
		float ow = ui.p(CONTROL), cw = ui.buttonWidth(Font.SMALL, other), room = fw - ow - cw - ui.p(16);
		boolean moves = Editor.preferences().isChanging();
		if (Editor.preferences().isChanging("exports_dir")) ui.text(Font.SMALL, fx, form.middle(), DETAIL, say("settings.changing"));
		else if (folder != null) {
			ui.text(Font.SMALL, fx, form.middle(), TEXT, Form.path(ui, Font.SMALL, folder.toString(), room));
			if (ui.button("folder", form.right() - ow - cw - ui.p(6), form.y, ow, ui.p(CONTROL), Ui.Sign.FOLDER, Look.QUIET, true)) Outside.show(folder);
			ui.tip(open + "\n" + folder);
		}
		if (ui.button("elsewhere", form.right() - cw, form.y + ui.p(2), cw, ui.p(28), other, Look.PLAIN, !moves)) {
			trouble = null;
			said = "";
			SettingsWindow.pickFolder("exports_dir", folder, left -> said = left, this::failed);
		}
		form.next();
		form.words(say("video.busy"));
		form.words(say("video.ffmpeg"));
		return form.y;
	}

	private static String name(Size one) {
		return one.width + "×" + one.height + "  " + say("video.size." + one.name);
	}

	/** Where somebody begins who sets the quality by hand: at what would have come by itself. */
	private static double automatic(Scene scene) {
		double mbps = scene.automaticMbps();
		return Double.isNaN(mbps) ? 40 : Math.max(1, Math.rint(mbps));
	}

	private static double between(double value, double least, double most) {
		return value >= least && value <= most ? value : Double.NaN;
	}

	private void side(Ui ui, Desk desk, String name, float x, float y, float w, int now) {
		Change change = ui.number(name, x, y, w, ui.p(CONTROL), say("video." + name), now, Integer.toString(now), "2", "16384", (from, pixels) -> Math.clamp(Math.rint(from / 2 + pixels) * 2, 2, 16_384), text -> {
			double value = between(Times.parseNumber(text), 2, 16_384);
			return Double.isNaN(value) ? value : Math.max(2, Math.rint(value / 2) * 2);
		});
		ui.tip(say("video.side.tip"));
		change(desk, change, value -> one(name, new JsonPrimitive((int) value)));
	}

	private interface Setting {
		JsonObject of(double value);
	}

	private static void change(Desk desk, @Nullable Change change, Setting setting) {
		if (change == null) return;
		desk.drag(null);
		if (change.phase() == Phase.DONE) desk.export(setting.of(change.value()));
		else if (change.phase() == Phase.DRAGS) desk.drag(scene -> scene.withExport(setting.of(change.value())));
	}

	// ---- the start

	private void failed(Throwable why) {
		trouble = Trouble.of(why);
	}

	private void start(Ui ui, Desk desk, Scene scene, float x, float y, float w) {
		boolean on = scene.seconds() > 0 && wanted == null && !starting;
		if (ui.button("start", x, y, w, ui.p(40), say(wanted != null || starting ? "video.starting" : "video.start"), Look.PRIMARY, on)) {
			trouble = null;
			wanted = scene.id();
		}
		if (wanted == null) return;
		if (!wanted.equals(scene.id())) wanted = null;
		// The video is of the scene as the core has it, so all edits go first.
		else if (!desk.isBusy()) {
			wanted = null;
			starting = true;
			videos.start(scene.id()).whenComplete((_, failure) -> {
				starting = false;
				if (failure != null) failed(failure);
			});
		}
	}

	// ---- all videos

	/** Gives how high it wants to be at least. */
	private float list(Ui ui, Studio studio, float x, float y, float w, float h) {
		ui.text(Font.BOLD, x, y + ui.p(10), INK, say("videos"));
		float begin = ui.beginScroll("videos", x, y + ui.p(32), w, h - ui.p(32)), top = begin, room = w - ui.p(12);
		if (trouble != null) {
			Form form = new Form(ui, x, top, room, 0);
			form.trouble(trouble);
			top = form.y + ui.p(4);
		}
		if (!said.isEmpty()) top = ui.paragraph(Font.SMALL, x, top, room, DETAIL, said) + ui.p(8);
		String deleted = gone.text();
		if (deleted != null) {
			String back = say("deleted.restore");
			float bw = ui.buttonWidth(Font.SMALL, back);
			ui.text(Font.SMALL, x, top + ui.p(13), DETAIL, ui.fit(Font.SMALL, deleted, room - bw - ui.p(16)));
			if (ui.button("restorevideo", x + room - bw, top, bw, ui.p(26), back)) gone.restore(this::failed);
			top += ui.p(38);
		}
		List<Facts.ExportJob> all = videos.all();
		if (all.isEmpty()) top = ui.paragraph(Font.SMALL, x, top, room, DETAIL, videos.isKnown() ? say("videos.none") : Form.waiting());
		// The button at the right of a row is a little higher than its picture, and must not be cut.
		top += ui.p(5);
		for (Facts.ExportJob one : all) {
			ui.enter(one.id().toString());
			top = row(ui, studio, one, x, top, room) + ui.p(20);
			ui.leave();
		}
		menu(ui, studio);
		ui.endScroll(top);
		return ui.p(32) + Math.min(top - begin, ui.p(300));
	}

	private static String name(Studio studio, Facts.ExportJob job) {
		List<Shelf.Card> scenes = studio.shelf().scenes();
		if (scenes != null) for (Shelf.Card one : scenes) if (one.id().equals(job.sceneId())) return one.name();
		// It is of another recording, or the scene is gone.
		return job.name();
	}

	/** A small picture, what it is, how far it is, and what one most likely wants now. Everything else is in a menu. */
	private float row(Ui ui, Studio studio, Facts.ExportJob job, float x, float y, float w) {
		float pw = ui.p(112), ph = ui.p(63), tx = x + pw + ui.p(14), tw = x + w - tx, more = ui.p(28), begin = y;
		studio.drawPicture(ui, job.sceneId(), x, y, pw, ph, 4);
		boolean goes = job.state() == Facts.JobState.QUEUED || job.state() == Facts.JobState.RUNNING, over = job.state() == Facts.JobState.DONE;
		if (over && !job.outputPaths().isEmpty()) {
			// The first thing that anybody wants with a video that is done.
			if (ui.hit("watch", x, y, pw, ph)) Outside.watch(Path.of(job.outputPaths().getFirst()));
			boolean at = ui.hovered;
			if (at) ui.pointer(Ui.Pointer.HAND);
			ui.tip(say("video.watch"));
			ui.list().addCircleFilled(x + pw / 2, y + ph / 2, ui.p(15), alpha(GRAY_25, at ? 235 : 170));
			ui.sign(Ui.Sign.PLAY, x + pw / 2, y + ph / 2, WHITE);
		}
		ui.text(Font.BOLD, tx, y + ui.p(9), INK, ui.fit(Font.BOLD, name(studio, job), tw - (over ? 2 : 1) * more - ui.p(4)));
		if (over && !job.outputPaths().isEmpty()) {
			if (ui.button("show", x + w - 2 * more, y - ui.p(5), more, more, Ui.Sign.FOLDER, Look.QUIET, true)) Outside.show(Path.of(job.outputPaths().getFirst()));
			ui.tip(say("video.show") + "\n" + String.join("\n", job.outputPaths()));
		}
		if (ui.button("more", x + w - more, y - ui.p(5), more, more, Ui.Sign.MORE, Look.QUIET, true)) {
			menu = job.id();
			ui.open("videomenu", x + w - more, y + ui.p(26));
		}
		String ai = job.requestedBy().aiName(), text = (ai != null ? say("video.by", ai) + "  " : "") + state(job) + "  ·  " + Say.ago(job.createdAt());
		y = ui.paragraph(Font.SMALL, tx, y + ui.p(22), tw, ai != null && !over ? ORANGE_1000 : DETAIL, text) + ui.p(4);
		if (!over) {
			double part = goes && job.framesDone() == 0 && videos.getting() >= 0 ? videos.getting() : job.progress();
			ui.rect(tx, y, tw, ui.p(4), GRAY_300, 2);
			if (part > 0) ui.rect(tx, y, (float) Math.max(ui.p(4), tw * part), ui.p(4), job.state() == Facts.JobState.FAILED ? YELLOW_1000 : BLUE_900, 2);
			y += ui.p(12);
		}
		boolean noFfmpeg = lacksFfmpeg(job);
		if (job.state() == Facts.JobState.FAILED && job.error() != null) {
			y = ui.paragraph(Font.SMALL, tx, y, tw, YELLOW_1100, job.error().message());
			y = ui.paragraph(Font.SMALL, tx, y, tw, DETAIL, job.error().hint()) + ui.p(6);
		}
		if (job.note() != null && !job.note().isBlank()) y = ui.paragraph(Font.SMALL, tx, y, tw, DETAIL, job.note()) + ui.p(6);
		Row row;
		if (job.id().equals(asks)) {
			y = ui.paragraph(Font.SMALL, tx, y, tw, TEXT, say("video.cancel.sure")) + ui.p(6);
			row = new Row(ui, tx, y);
			if (row.button("cancel.yes")) {
				asks = null;
				tell("cancel", job);
			}
			if (row.button("cancel.no")) asks = null;
		} else {
			row = new Row(ui, tx, y);
			if (goes && row.button("pause")) tell("pause", job);
			if (noFfmpeg) {
				if (row.button("ffmpeg.pick")) SettingsWindow.pickFfmpeg(() -> tell("resume", job), this::failed);
				if (row.button("ffmpeg.get")) Outside.hands.open(FFMPEG);
			} else if ((job.state() == Facts.JobState.PAUSED || job.state() == Facts.JobState.FAILED) && row.button("resume")) {
				tell("resume", job);
			}
		}
		return Math.max(begin + ph, row.isEmpty() ? y : y + ui.p(26));
	}

	/** Whose menu is open. */
	private @Nullable UUID menu;

	private static boolean lacksFfmpeg(Facts.ExportJob job) {
		return job.error() != null && job.error().error().equals("ffmpeg_unavailable");
	}

	private void menu(Ui ui, Studio studio) {
		Facts.ExportJob job = videos.all().stream().filter(one -> one.id().equals(menu)).findFirst().orElse(null);
		if (job == null) return;
		List<String> all = job.state() == Facts.JobState.DONE ? List.of("delete") : lacksFfmpeg(job) ? List.of("cancel", "resume") : List.of("cancel");
		float w = ui.p(180);
		if (!ui.beginPopup("videomenu", w, ui.menuHeight(all.size()))) return;
		for (int i = 0; i < all.size(); i++) {
			if (!ui.item(i, w, say("video." + all.get(i)), "", true)) continue;
			switch (all.get(i)) {
				case "delete" -> delete(job, name(studio, job));
				case "resume" -> tell("resume", job);
				default -> asks = job.id();
			}
		}
		ui.endPopup();
	}

	/** Small buttons beside each other. */
	private static final class Row {
		private final Ui ui;
		private final float y, left;
		private float x;

		boolean isEmpty() {
			return x == left;
		}

		Row(Ui ui, float x, float y) {
			this.ui = ui;
			this.x = left = x;
			this.y = y;
		}

		boolean button(String what) {
			String text = say("video." + what);
			float w = ui.buttonWidth(Font.SMALL, text) - ui.p(4);
			boolean used = ui.button(what, x, y, w, ui.p(26), text);
			x += w + ui.p(6);
			return used;
		}
	}

	private void delete(Facts.ExportJob job, String name) {
		trouble = null;
		said = "";
		videos.delete(job.id()).whenComplete((done, failure) -> {
			if (failure != null) {
				failed(failure);
				return;
			}
			if (done.item() != null) gone.add(new Studio.Gone(name, done.item()));
			if (!done.kept().isEmpty()) said = say("video.kept", String.valueOf(Path.of(done.kept().getFirst()).getFileName()), done.kept().getFirst());
		});
	}

	private void tell(String what, Facts.ExportJob job) {
		trouble = null;
		said = "";
		videos.tell(what, job.id()).whenComplete((_, failure) -> {
			if (failure != null) failed(failure);
		});
	}

	private String state(Facts.ExportJob job) {
		return switch (job.state()) {
			case QUEUED, RUNNING -> job.framesDone() > 0 ? say("video.running", Form.percent(job.progress()), job.framesDone(), job.framesTotal())
					: videos.getting() >= 0 ? say("video.getting", Form.percent(videos.getting())) : say(job.state() == Facts.JobState.QUEUED ? "video.queued" : "video.begins");
			case PAUSED -> say(job.pauseReason() == Facts.PauseReason.TAKEN_OVER ? "video.paused.mine" : "video.paused", Form.percent(job.progress()));
			case FAILED -> say("video.failed", Form.percent(job.progress()));
			case DONE -> job.outputPaths().isEmpty() ? say("video.done") : say("video.done") + "  " + Path.of(job.outputPaths().getFirst()).getFileName();
			case CANCELLED -> "";
		};
	}
}
