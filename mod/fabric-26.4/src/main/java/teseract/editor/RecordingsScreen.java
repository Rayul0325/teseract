package teseract.editor;

import static teseract.editor.Say.say;
import static teseract.editor.ui.Theme.*;

import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.InputConstants;
import imgui.ImGui;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;
import teseract.core.Core;
import teseract.core.CoreTexts;
import teseract.core.Corner;
import teseract.editor.model.Arrivals;
import teseract.editor.model.Problems;
import teseract.editor.model.Scene;
import teseract.editor.model.Shelf;
import teseract.editor.model.Times;
import teseract.editor.ui.Picture;
import teseract.editor.ui.Ui;
import teseract.editor.ui.Ui.Font;
import teseract.editor.ui.Ui.Look;
import teseract.editor.ui.Ui.Sign;
import teseract.editor.windows.Outside;
import teseract.link.Facts;
import teseract.preview.Thumbnails;

/** All recordings, and beside them the scenes of the one that is picked. From here the editor is opened. */
public final class RecordingsScreen extends UiScreen {
	/** A card is at least so wide, and below its picture is so much room for the words. */
	private static final double CARD = 290, LARGEST = 760, WORDS = 68, GAP = 16;

	private final @Nullable Screen back;
	private final Shelf shelf = new Shelf(new CoreTools(), this::changed);
	private final ScenePictures pictures = new ScenePictures();
	private final RecordingPictures.Shown shown = new RecordingPictures.Shown(), large = new RecordingPictures.Shown();
	/** How many are beside each other. */
	private int columns = 1;
	private @Nullable UUID picked, asked;
	/** It has just come in, and is picked as soon as it is in the list. */
	private @Nullable UUID awaited;
	private final Deleted gone = new Deleted();

	Deleted deleted() {
		return gone;
	}
	/** After a deletion nothing is picked by itself: the next press would be about something that nobody has chosen. */
	private boolean picksNone;
	private final OpenWindow window = new OpenWindow();
	/** What was brought in from here, until its end was told. */
	private static final java.util.Set<UUID> BROUGHT = new java.util.HashSet<>();
	private final Arrivals arrivals = new Arrivals(new CoreTools(), BROUGHT, this::arrived);
	private String said = "", hint = "";
	private boolean opening, scrollTo;

	/** {@code back} is the screen to come back to, null for the game. */
	RecordingsScreen(@Nullable Screen back) {
		super(Component.translatable("teseract.editor.recordings"));
		this.back = back;
		shelf.refreshRecordings();
	}

	/** What the user should know about the folders, above the list. Gives where it ends. */
	private float problems(Ui ui, float y, float w) {
		for (Problems.Problem one : Editor.problems().unseen()) {
			ui.enter("problem");
			float x = ui.p(24), room = w - 2 * x;
			float end = ui.paragraph(Font.REGULAR, x, y + ui.p(12), room, YELLOW_1100, one.message()) + ui.p(2);
			end = ui.paragraph(Font.SMALL, x, end, room, DETAIL, one.hint()) + ui.p(8);
			String again = say("problem.again"), settings = say("window.settings"), away = say("problem.away");
			if (one.there() && one.setting() != null) {
				float bw = ui.buttonWidth(Font.BOLD, again);
				if (ui.button("again", x, end, bw, ui.p(28), Editor.preferences().isChanging() ? say("settings.changing") : again, Look.PRIMARY, !Editor.preferences().isChanging())) again(one);
				x += bw + ui.p(8);
			}
			float sw = ui.buttonWidth(Font.SMALL, settings);
			if (ui.button("settings", x, end, sw, ui.p(28), settings)) show(EditorWindows.SETTINGS);
			if (ui.button("away", x + sw + ui.p(8), end, ui.buttonWidth(Font.SMALL, away), ui.p(28), away, Look.QUIET, true)) Editor.problems().putAway(one);
			ui.leave();
			y = end + ui.p(40);
			ui.across(0, y, w, GRAY_200);
			// One after the other. More at once would leave no room for the list.
			break;
		}
		return y;
	}

	private void again(Problems.Problem one) {
		Editor.preferences().set(java.util.Objects.requireNonNull(one.setting()), new com.google.gson.JsonPrimitive(java.util.Objects.requireNonNull(one.folder()))).whenComplete((_, failure) -> {
			if (failure != null) failed(failure);
			shelf.refreshRecordings();
		});
	}

	/** The recordings of other mods that are on their way, one line for each. Gives where it ends. */
	private float arrivals(Ui ui, float y, float w) {
		arrivals.look(System.nanoTime());
		List<Arrivals.Arrival> all = arrivals.all();
		// More than a few would leave no room for the list. They have their turn.
		for (Arrivals.Arrival one : all.subList(0, Math.min(3, all.size()))) {
			ui.enter("arrival" + one.id());
			float h = ui.p(40), mid = y + h / 2, x = ui.p(24), room = w - 2 * x;
			String cancel = say("import.cancel");
			float cw = ui.buttonWidth(Font.SMALL, cancel), bar = ui.p(200), bx = x + room - cw - ui.p(12) - bar;
			String text = one.waits() ? say("import.waits", one.fileName()) : say("import.runs", one.fileName(), Math.round(100 * one.progress()));
			ui.text(Font.REGULAR, x, mid, TEXT, ui.fit(Font.REGULAR, text, bx - x - ui.p(12)));
			ui.rect(bx, mid - ui.p(2), bar, ui.p(4), GRAY_200, 2);
			if (one.progress() > 0) ui.rect(bx, mid - ui.p(2), (float) (bar * one.progress()), ui.p(4), BLUE_900, 2);
			if (ui.button("cancel", x + room - cw, mid - ui.p(14), cw, ui.p(28), cancel)) arrivals.cancel(one.id(), this::failed);
			ui.leave();
			y += h;
			ui.across(0, y, w, GRAY_200);
		}
		return y;
	}

	private void arrived(Arrivals.End end) {
		switch (end) {
			case Arrivals.Arrived(UUID id) -> {
				awaited = id;
				shelf.refreshRecordings();
			}
			case Arrivals.Failed(String file, String message, String hint) -> tell(file + ": " + message, hint);
			case Arrivals.Lost(UUID id) when shelf.recording(id) != null -> pick(id);
			case Arrivals.Lost _ -> tell(say("import.lost"), say("import.lost.hint"));
		}
	}

	private void bring() {
		java.nio.file.Path usual = minecraft.gameDirectory.toPath().toAbsolutePath().resolve("flashback").resolve("replays");
		Outside.pickFile(java.nio.file.Files.isDirectory(usual) ? usual : null, path -> {
			if (path != null) bring(path);
		});
	}

	private void bring(String path) {
		said = "";
		// Several may be dropped at once, so it says which one.
		arrivals.bring(path, why -> {
			CoreTexts.Words words = CoreTexts.of(why);
			tell(java.nio.file.Path.of(path).getFileName() + ": " + words.message().getString(), words.hint().getString());
		});
	}

	/** Files that somebody dropped on the window. */
	@Override
	public void onFilesDrop(List<java.nio.file.Path> files) {
		files.forEach(one -> bring(one.toAbsolutePath().toString()));
	}

	Shelf shelf() {
		return shelf;
	}

	@Nullable UUID picked() {
		return picked;
	}

	/** The files that are on their way in, for tests. */
	List<String> arrivals() {
		return arrivals.all().stream().map(Arrivals.Arrival::fileName).toList();
	}

	/** What stands at the bottom, for tests. */
	String said() {
		return said;
	}

	void libraryChanged(Facts.Library what) {
		if (what == Facts.Library.RECORDINGS) shelf.refreshRecordings();
		if (what == Facts.Library.SCENES) shelf.refreshScenes();
	}

	void turnChanged(UUID scene, Facts.Turn turn) {
		shelf.turn(scene, turn);
	}

	void linked() {
		shelf.linked();
		arrivals.linked();
	}

	@Override
	public void added() {
		opening = false;
		Corner.Line unsaid = Editor.unsaid();
		if (unsaid != null) tell(unsaid.text().getString(), unsaid.hint() == null ? "" : unsaid.hint().getString());
		Editor.problems().refresh();
		// Coming back from a recording, its scenes may be others.
		shelf.linked();
	}

	@Override
	public void removed() {
		super.removed();
		pictures.close();
		shown.close();
		large.close();
	}

	private void changed() {
		List<Facts.RecordingInfo> all = shelf.recordings();
		if (all == null) return;
		if (awaited != null && shelf.recording(awaited) != null) {
			pick(awaited);
			scrollTo = true;
			awaited = null;
		}
		if (picked != null && shelf.recording(picked) == null) picked = null;
		if (picked == null && !picksNone && !all.isEmpty()) pick(all.getFirst().id());
	}

	private void pick(UUID id) {
		picksNone = false;
		picked = id;
		shelf.open(id);
		if (!id.equals(asked)) Thumbnails.load(id).exceptionally(_ -> 0);
		asked = id;
	}

	void failed(Throwable why) {
		CoreTexts.Words words = CoreTexts.of(why);
		tell(words.message().getString(), words.hint().getString());
		opening = false;
	}

	void tell(String text, String hint) {
		said = text;
		this.hint = hint;
	}

	// ---- drawing

	@Override
	protected void draw(Ui ui) {
		float w = ui.width(), h = ui.height(), top = ui.p(56), side = Math.min(ui.p(420), w * 0.36F), foot = ui.p(40);
		ui.panel("recordings", 0, 0, w, h, GRAY_50);
		ui.text(Font.TITLE, ui.p(24), top / 2, INK, say("recordings"));
		if (Editor.runsOn()) ui.text(Font.SMALL, ui.p(44) + ui.width(Font.TITLE, say("recordings")), top / 2, YELLOW_1100, ui.fit(Font.SMALL, say("world.runs"), w * 0.55F));
		String close = say(minecraft.level != null ? "back.game" : "back.title");
		float cw = ui.buttonWidth(Font.REGULAR, close);
		if (ui.button("close", w - cw - ui.p(16), ui.p(12), cw, ui.p(CONTROL), close, Look.QUIET, true)) leave();
		String menu = say("menu");
		float mw = ui.buttonWidth(Font.REGULAR, menu), mx = w - cw - mw - ui.p(24);
		if (ui.button("menu", mx, ui.p(12), mw, ui.p(CONTROL), menu, Look.QUIET, true)) ui.open("mainmenu", mx, ui.p(14) + ui.p(CONTROL));
		menu(ui);
		String bring = say("import");
		float iw = ui.buttonWidth(Font.REGULAR, bring);
		if (ui.button("import", mx - iw - ui.p(8), ui.p(12), iw, ui.p(CONTROL), bring, Look.QUIET, Core.client().isConnected())) bring();
		ui.tip(say("import.tip"));
		ui.rect(0, top - ui.p(2), w, ui.p(2), GRAY_25, 0);
		List<Facts.RecordingInfo> all = shelf.recordings();
		// As long as the list itself says what is wrong, once is enough.
		if (all != null) top = arrivals(ui, problems(ui, top, w), w);
		if (all == null) {
			boolean broken = shelf.problem() != null;
			float y = ui.paragraph(Font.REGULAR, ui.p(24), top + ui.p(20), w - ui.p(48), DETAIL, broken ? CoreTexts.of(shelf.problem()).message().getString() : say("loading"));
			if (broken) ui.paragraph(Font.SMALL, ui.p(24), y + ui.p(4), w - ui.p(48), DETAIL, CoreTexts.of(shelf.problem()).hint().getString());
		} else if (all.isEmpty()) {
			float each = Math.min(ui.p(460), w - ui.p(48)), x = (w - each) / 2, y = Math.max(top + ui.p(20), (top + h) / 2 - ui.p(70));
			ui.sign(Sign.FILM, x + ui.p(10), y, DETAIL);
			y = ui.paragraph(Font.TITLE, x, y + ui.p(24), each, INK, say(Editor.problems().all().stream().anyMatch(one -> "recordings_dir".equals(one.setting())) ? "recordings.none.here" : "recordings.none"));
			ui.paragraph(Font.REGULAR, x, y + ui.p(8), each, DETAIL, say("recordings.none.hint", teseract.record.RecordKeys.START.getTranslatedKeyMessage().getString()));
		} else {
			list(ui, all, 0, top, w - side, h - top - foot);
			Facts.RecordingInfo about = picked == null ? null : shelf.recording(picked);
			ui.rect(w - side, top, ui.p(2), h - top, GRAY_25, 0);
			if (about != null) details(ui, about, w - side + ui.p(2), top, side - ui.p(2), h - top);
		}
		foot(ui, h - foot, all == null || all.isEmpty() ? w : w - side, foot);
		ui.endPanel();
		window.draw(ui);
	}

	private void menu(Ui ui) {
		List<String> all = OpenWindow.names(false);
		float w = ui.p(200);
		if (!ui.beginPopup("mainmenu", w, ui.menuHeight(all.size()))) return;
		for (int i = 0; i < all.size(); i++) if (ui.item(i, w, say("window." + all.get(i)), "", true)) show(all.get(i));
		ui.endPopup();
	}

	/** Opens a window of the menu. */
	public void show(String id) {
		window.open(id, null);
	}

	private void list(Ui ui, List<Facts.RecordingInfo> all, float x, float y, float w, float h) {
		float gap = ui.p(GAP), edge = ui.p(24), room = w - 2 * edge + gap;
		// A few are larger, and stand in the middle if they cannot fill the width.
		columns = Math.max(1, Math.min((int) (room / (ui.p(CARD) + gap)), all.size()));
		float each = Math.min(ui.p(LARGEST), Math.round(room / columns - gap)), high = Math.round(each * 9 / 16) + ui.p(WORDS) + gap, top = ui.beginScroll("list", x, y, w, h) + ui.p(20);
		float begin = Math.round(x + edge + (room - columns * (each + gap)) / 2);
		for (int i = 0; i < all.size(); i++) card(ui, all.get(i), begin + i % columns * (each + gap), top + i / columns * high, each, y, y + h);
		ui.endScroll(top + (all.size() + columns - 1) / columns * high + ui.p(4));
	}

	/** One recording: a picture of it, and below that its name, how long it is and when it was made. */
	private void card(Ui ui, Facts.RecordingInfo one, float x, float y, float w, float from, float to) {
		boolean on = one.id().equals(picked), live = isLive(one);
		float ph = Math.round(w * 9 / 16), h = ph + ui.p(WORDS), up = y + ph + ui.p(20), down = up + ui.p(22);
		if (on && scrollTo) {
			ImGui.setCursorScreenPos(x, y);
			ImGui.dummy(w, h);
			ImGui.setScrollHereY(0.5F);
			scrollTo = false;
		}
		if (y > to || y + h < from) return;
		if (ui.hitBelow(one.id().toString(), x, y, w, h)) pick(one.id());
		boolean over = ui.hovered;
		if (over && ImGui.isMouseDoubleClicked(0)) open(one);
		if (one.state() == Facts.RecordingState.RECOVERED && over) ui.tip(say("state.recovered.tip"));
		Picture picture = shown.of(one.id(), Math.round(w));
		if (picture == null) placeholder(ui, x, y, w, ph);
		else ui.cover(picture, x, y, w, ph, ROUND, WHITE);
		float lit = ui.way("lit" + one.id(), over && !on);
		if (on) ui.ring(x, y, w, ph, BLUE_900, ROUND);
		else if (lit > 0) ui.frame(x, y, w, ph, alpha(GRAY_800, Math.round(200 * lit)), ROUND);
		String state = switch (one.state()) {
			case RECORDING -> say("state.recording");
			case PAUSED -> say("state.paused");
			case RECOVERED -> say("state.recovered");
			default -> isOurs(one) ? "" : say("state.other_version");
		};
		if (!state.isEmpty()) {
			// On the picture, on a dark ground of its own, so that it can be read whatever is there.
			float sw = ui.width(Font.SMALL, state) + ui.p(live ? 28 : 16);
			ui.rect(x + ui.p(8), y + ui.p(8), sw, ui.p(22), alpha(GRAY_25, 215), 4);
			if (live) ui.list().addCircleFilled(x + ui.p(18), y + ui.p(19), ui.p(4), one.state() == Facts.RecordingState.RECORDING ? RED_1000 : GRAY_700);
			ui.text(Font.SMALL, x + ui.p(live ? 28 : 16), y + ui.p(19), live ? INK : YELLOW_1100, state);
		}
		String field = "name" + one.id(), length = Times.length(one.durationTicks() / 20.0);
		String typed = ui.typed(field, x, up - ui.p(14), w, ui.p(28), Font.REGULAR);
		if (typed != null && !typed.isBlank() && !typed.strip().equals(one.name())) rename(one, typed.strip());
		if (!ui.isTyping(field)) ui.text(Font.BOLD, x + ui.p(2), up, on ? INK : TEXT, ui.fit(Font.BOLD, one.name(), w - ui.p(4)));
		ui.textRight(Font.SMALL, x + w - ui.p(2), down, DETAIL, length);
		ui.text(Font.SMALL, x + ui.p(2), down, DETAIL, ui.fit(Font.SMALL, Say.dateAndTime(one.createdAt()), w - ui.width(Font.SMALL, length) - ui.p(16)));
	}

	private static void placeholder(Ui ui, float x, float y, float w, float h) {
		ui.rect(x, y, w, h, GRAY_100, ROUND);
		ui.sign(Sign.FILM, x + w / 2, y + h / 2, GRAY_500);
	}

	private static boolean isLive(Facts.RecordingInfo one) {
		return one.state() == Facts.RecordingState.RECORDING || one.state() == Facts.RecordingState.PAUSED;
	}

	/** Only a hint for the list. Whether it can be played says the core. */
	private static boolean isOurs(Facts.RecordingInfo one) {
		return one.adapter().equals(Core.ADAPTER);
	}

	private void details(Ui ui, Facts.RecordingInfo one, float x, float y, float w, float h) {
		// In a low window the picture gives way, so that some scenes are left.
		float px = x + ui.p(20), pw = w - ui.p(40), top = y + ui.p(20), ph = Math.round(Math.min(pw * 9 / 16, h * 0.32F));
		boolean live = isLive(one);
		Picture picture = large.of(one.id(), Math.round(pw));
		if (picture == null) placeholder(ui, px, top, pw, ph);
		else ui.cover(picture, px, top, pw, ph, ROUND, WHITE);
		top += ph + ui.p(24);
		ui.text(Font.TITLE, px, top, INK, ui.fit(Font.TITLE, one.name(), pw));
		if (ui.isOver(px, top - ui.p(12), pw, ui.p(24)) && ui.width(Font.TITLE, one.name()) > pw) ui.tip(one.name());
		top += ui.p(24);
		String where = one.serverAddress() != null ? one.serverAddress() : say(one.worldKind() == Facts.WorldKind.MULTIPLAYER ? "world.server" : "world.own");
		ui.text(Font.SMALL, px, top, DETAIL, ui.fit(Font.SMALL, Times.length(one.durationTicks() / 20.0) + "  ·  " + where + "  ·  " + one.mcVersion(), pw));
		top += ui.p(20);
		Facts.ImportedFrom from = one.importedFrom();
		if (from != null) {
			List<Facts.NotBrought> without = from.without() == null ? List.of() : from.without();
			ui.text(Font.SMALL, px, top, without.isEmpty() ? DETAIL : YELLOW_1100, ui.fit(Font.SMALL, say(without.isEmpty() ? "import.from" : "import.from.without"), pw));
			StringBuilder tip = new StringBuilder(from.fileName());
			for (Facts.NotBrought some : without) tip.append('\n').append(say("import.without." + some.what().name().toLowerCase(java.util.Locale.ROOT), some.what() == Facts.LeftBehind.END ? some.count() / 20 : some.count()));
			if (ui.isOver(px, top - ui.p(10), pw, ui.p(20))) ui.tip(tip.toString());
			top += ui.p(20);
		}
		float each = ui.p(36), ow = pw - 2 * (each + ui.p(4));
		if (ui.button("open", px, top, ow, each, say(opening ? "opening" : "open"), Look.PRIMARY, !opening && !live)) open(one);
		if (live) ui.tip(say("state.recording.tip"));
		if (ui.button("rename", px + ow + ui.p(4), top, each, each, Sign.EDIT, Look.QUIET, true)) {
			ui.type("name" + one.id(), one.name());
			scrollTo = true;
		}
		ui.tip(say("rename"));
		if (ui.button("delete", px + ow + each + ui.p(8), top, each, each, Sign.DELETE, Look.QUIET, !live)) delete(one);
		ui.tip(say(live ? "state.recording.tip" : "delete.tip"));
		top += ui.p(56);
		ui.across(px, top, pw, GRAY_200);
		List<Shelf.Card> scenes = shelf.scenes();
		ui.text(Font.BOLD, px, top + ui.p(22), INK, say("scenes"));
		top += ui.p(40);
		if (scenes == null) {
			ui.text(Font.SMALL, px, top + ui.p(8), DETAIL, say("loading"));
			return;
		}
		if (scenes.isEmpty()) {
			ui.paragraph(Font.SMALL, px, top, pw, DETAIL, say("scenes.none"));
			return;
		}
		float ly = ui.beginScroll("scenes", x, top, w, y + h - top);
		for (Shelf.Card card : scenes) {
			float ch = ui.p(66), tw = ui.p(Studio.THUMB), th = tw * 9 / 16, tx = px + tw + ui.p(12);
			if (ui.hit(card.id().toString(), px - ui.p(8), ly, pw + ui.p(16), ch - ui.p(4)) && !live) open(one, card.id());
			float lit = ui.way("lit" + card.id(), ui.hovered);
			if (lit > 0) ui.rect(px - ui.p(8), ly, pw + ui.p(16), ch - ui.p(4), mix(GRAY_50, GRAY_100, lit), RADIUS);
			ScenePictures.draw(ui, pictures.of(card.id(), Math.round(tw)), picture, px, ly + (ch - ui.p(4) - th) / 2, tw, th, 4);
			Scene all = shelf.details(card.id());
			String length = Say.length(all);
			float mid = ly + (ch - ui.p(4)) / 2;
			ui.text(Font.REGULAR, tx, mid - ui.p(11), TEXT, ui.fit(Font.REGULAR, card.name(), px + pw - tx - ui.width(Font.SMALL, length) - ui.p(8)));
			ui.textRight(Font.SMALL, px + pw, mid - ui.p(11), DETAIL, length);
			if (all != null && all.seconds() == 0) ui.tip(Say.lengthTip(all));
			ui.text(Font.SMALL, tx, mid + ui.p(12), Say.ai(card.turn()) != null ? ORANGE_1000 : Say.saysMine(card.turn(), all) ? BLUE_1000 : DETAIL, ui.fit(Font.SMALL, Say.state(card.turn(), all), px + pw - tx));
			ly += ch;
		}
		ui.endScroll(ly);
	}

	/** What was just done, or what went wrong. */
	private void foot(Ui ui, float y, float w, float h) {
		float mid = y + h / 2, x = ui.p(24);
		boolean lost = !Core.client().isConnected() && shelf.recordings() != null;
		if (!said.isEmpty()) {
			ui.text(Font.SMALL, x, mid, YELLOW_1100, ui.fit(Font.SMALL, said + "  " + hint, w - 2 * x));
			ui.hit("said", x, y, w - 2 * x, h);
			ui.tip(said + " " + hint);
		} else if (lost) {
			ui.text(Font.SMALL, x, mid, YELLOW_1100, ui.fit(Font.SMALL, say("link.lost") + "  " + say("link.lost.hint"), w - 2 * x));
		} else if (gone.text() != null) {
			String undo = say("deleted.restore");
			float bw = ui.buttonWidth(Font.SMALL, undo);
			String text = ui.fit(Font.SMALL, String.valueOf(gone.text()), w - 2 * x - bw - ui.p(8));
			ui.text(Font.SMALL, x, mid, DETAIL, text);
			if (ui.button("restore", x + ui.width(Font.SMALL, text) + ui.p(8), mid - ui.p(13), bw, ui.p(26), undo)) {
				gone.restore(this::failed);
			}
		}
	}

	// ---- what the buttons do

	private void open(Facts.RecordingInfo one) {
		open(one, null);
	}

	private void open(Facts.RecordingInfo one, @Nullable UUID scene) {
		if (opening || one.state() == Facts.RecordingState.RECORDING || one.state() == Facts.RecordingState.PAUSED) return;
		opening = true;
		said = "";
		Editor.open(one, scene, this, this::failed);
	}

	private void rename(Facts.RecordingInfo one, String name) {
		JsonObject args = new JsonObject();
		args.addProperty("recording_id", one.id().toString());
		args.addProperty("name", name);
		said = "";
		new CoreTools().call("recording_rename", args).whenComplete((_, failure) -> {
			if (failure != null) failed(failure);
		});
	}

	/** Nobody is asked: it goes to the trash, and one click brings it back. */
	private void delete(Facts.RecordingInfo one) {
		picked = null;
		picksNone = true;
		JsonObject args = new JsonObject();
		args.addProperty("recording_id", one.id().toString());
		said = "";
		new CoreTools().call("recording_delete", args).whenComplete((answer, failure) -> {
			if (failure != null) failed(failure);
			else gone.add(new Studio.Gone(one.name(), Trash.item(answer)));
		});
	}

	private void leave() {
		// The world from which this was opened may have been left for a recording.
		minecraft.gui.setScreen(minecraft.level == null ? new TitleScreen() : back);
	}

	// ---- keys

	@Override
	protected boolean key(KeyEvent event) {
		if (window.key(event) || window.isOpen()) return true;
		List<Facts.RecordingInfo> all = shelf.recordings();
		Facts.RecordingInfo now = picked == null ? null : shelf.recording(picked);
		if (all == null || all.isEmpty()) return false;
		int step = switch (event.key()) {
			case InputConstants.KEY_LEFT -> -1;
			case InputConstants.KEY_RIGHT -> 1;
			case InputConstants.KEY_UP -> -columns;
			case InputConstants.KEY_DOWN -> columns;
			default -> 0;
		};
		boolean walks = step != 0;
		if (now == null) {
			if (!walks) return false;
			pick(all.getFirst().id());
			return true;
		}
		// A key that is held opens or deletes only once.
		if (event.repeat() && !walks) return true;
		int at = all.indexOf(now);
		if (walks) {
			// Above the first row there is nothing. Below a row that is not full is the last one.
			int to = at + step < 0 ? step == -1 ? 0 : at : Math.min(at + step, all.size() - 1);
			pick(all.get(to).id());
			scrollTo = true;
			return true;
		}
		switch (event.key()) {
			case InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER -> open(now);
			case InputConstants.KEY_DELETE, InputConstants.KEY_BACKSPACE -> delete(now);
			default -> {
				return false;
			}
		}
		return true;
	}

	@Override
	protected void escape() {
		if (!window.escape()) leave();
	}
}
