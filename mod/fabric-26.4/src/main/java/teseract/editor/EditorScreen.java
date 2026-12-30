package teseract.editor;

import static teseract.editor.Say.say;
import static teseract.editor.ui.Theme.*;

import imgui.ImGui;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;
import org.jspecify.annotations.Nullable;
import teseract.editor.model.Desk;
import teseract.editor.model.Keys.Action;
import teseract.editor.model.Scene;
import teseract.editor.ui.Picture;
import teseract.editor.ui.Ui;
import teseract.editor.ui.Ui.Font;
import teseract.editor.ui.Ui.Look;
import teseract.editor.ui.Ui.Sign;
import teseract.replay.ReplayMenus;
import teseract.replay.Replays;

/** The editor. It only draws the {@link Studio} and tells it what the user does. */
public final class EditorScreen extends UiScreen {
	private static boolean compact;
	/** How high the timeline is in each of the two layouts, in units, or 0 for the usual height. */
	private static final double[] heights = {0, 0};

	/** With less room than this the left side shows nothing useful beside the guide. */
	private static final int LEFT_LEAST = 104;

	private final Studio studio;
	private final Picture picture = new Picture();
	private final PictureView view = new PictureView();
	private final TimelineView timeline = new TimelineView();
	private final TurnBar turn = new TurnBar();
	private final ScenePanel scenes = new ScenePanel();
	private final Inspector inspector = new Inspector();
	private Layout layout = Layout.of(1280, 720, 1, false, 0, 0);
	private final OpenWindow window = new OpenWindow();
	private boolean sizing;

	EditorScreen(Studio studio) {
		super(net.minecraft.network.chat.Component.translatable("teseract.editor.title"));
		this.studio = studio;
		studio.beforeFrames(seconds -> view.fly(studio, seconds));
	}

	public Studio studio() {
		return studio;
	}

	private @Nullable String windowBefore;
	private @Nullable Question question;

	/** Nothing else can be done until it is answered. Null takes it back. */
	void ask(@Nullable Question one) {
		question = one;
	}

	/** The recording is closed now. What was open can be opened once more: {@link #place}. */
	void leaves() {
		windowBefore = window.id();
		question = null;
		window.close();
	}

	Editor.Place place(RecordingsScreen back) {
		java.util.UUID scene = studio.last();
		return new Editor.Place(studio.info(), scene, scene == null ? 0 : studio.stood(scene), windowBefore, back);
	}

	@Override
	public void added() {
		super.added();
		Inside.end(studio);
		studio.tellAgain();
	}

	/** Something that helps, beside the picture. */
	public interface Card {
		boolean isOn(EditorScreen screen);

		/** How much room it needs at this width, in pixels. */
		float height(Ui ui, float w);

		void draw(Ui ui, EditorScreen screen, Layout.Box box);
	}

	private static @Nullable Card card;

	/** There is one at most. */
	public static void card(@Nullable Card one) {
		card = one;
	}

	/** How often somebody has flown the camera here. */
	public int flights() {
		return view.flights();
	}

	// ---- for tests, which look where to put the mouse

	Layout layout() {
		return layout;
	}

	TimelineView timeline() {
		return timeline;
	}

	PictureView view() {
		return view;
	}

	public static boolean isCompact() {
		return compact;
	}

	public static void compact(boolean on) {
		compact = on;
	}

	// ---- around the game's own drawing

	private static @Nullable EditorScreen shown() {
		return Minecraft.getInstance().gui.screen() instanceof EditorScreen screen ? screen : null;
	}

	/** The world is drawn, and not even the hand lies over it. */
	public static void worldDrawn() {
		RecordingPictures.drawn(Minecraft.getInstance());
	}

	/** The world is drawn, with the hand, and the menus are not. */
	public static void beforeMenus() {
		RecordingPictures.warm(Minecraft.getInstance());
		if (!UiScreen.isUsed()) return;
		EditorScreen screen = shown();
		if (screen != null && screen.studio.replay() != null && !PictureView.hasScreen(screen.studio)) screen.take();
	}

	/** Where the screen of the recorded player belongs to the video, it belongs to this picture as well. Nothing else is there: the editor has not drawn yet. */
	public static void afterMenus() {
		if (!UiScreen.isUsed()) return;
		EditorScreen screen = shown();
		if (screen != null && screen.studio.replay() != null && PictureView.hasScreen(screen.studio)) screen.take();
		UiScreen.drawShown();
		Inside.drawn();
		if (screen != null) Guides.drawn();
	}

	private void take() {
		if (!studio.isLeaping() || !picture.isThere()) picture.take(minecraft.gameRenderer.mainRenderTarget());
		studio.pictured(picture, Math.round(Studio.THUMB * host().scale()));
	}

	/** A key went down anywhere in the game. True if the game must not hear of it yet. */
	public static boolean pressed(KeyEvent event) {
		return Guides.pressed(event);
	}

	/** The mouse was moved. True if it turns the camera. */
	public static boolean turned(double right, double down) {
		if (!UiScreen.isUsed()) return false;
		EditorScreen screen = shown();
		if (screen == null || !screen.view.isFlying()) return false;
		screen.view.turn(screen.studio, right, down);
		return true;
	}

	@Override
	public void removed() {
		view.end();
		view.escape(studio);
		timeline.escape(studio);
		Guides.left();
		if (studio.desk() != null) studio.desk().frame();
		super.removed();
	}

	/** The recording is closed for good. */
	void dispose() {
		picture.close();
	}

	// ---- drawing

	@Override
	protected void draw(Ui ui) {
		Scene scene = studio.scene();
		if (studio.desk() != null) studio.desk().frame();
		layout = Layout.of((int) ui.width(), (int) ui.height(), host().scale(), compact, high(ui), rows(scene), band);
		Layout.Box left = layout.left(), middle = layout.picture(), beside = null;
		boolean guided = card != null && card.isOn(this);
		if (guided || hasSide(scene)) {
			// Nothing ever lies over the picture.
			if (compact) {
				int w = Math.min(ui.p(270), middle.w() / 3);
				beside = new Layout.Box(middle.x(), middle.y(), w, middle.h());
				middle = new Layout.Box(middle.x() + w, middle.y(), middle.w() - w, middle.h());
			} else {
				int h = Math.min((int) card.height(ui, left.w()), left.h());
				// Whoever is guided needs the whole card, and has one scene. The list comes back with more room, or after the guide.
				if (left.h() - h < ui.p(LEFT_LEAST)) h = left.h();
				beside = new Layout.Box(left.x(), left.bottom() - h, left.w(), h);
				left = new Layout.Box(left.x(), left.y(), left.w(), left.h() - h);
			}
		}
		view.draw(ui, studio, middle, picture, compact);
		if (beside != null && guided) card.draw(ui, this, beside);
		else if (beside != null) side(ui, beside);
		if (!compact) {
			top(ui, layout.top());
			if (!left.isEmpty()) scenes.draw(ui, studio, left);
			inspector.draw(ui, studio, layout.right());
		}
		timeline.draw(ui, studio, layout.timeline(), compact);
		turn.draw(ui, studio, this, layout.turn(), compact);
		edge(ui);
		over(ui);
		Guides.built();
	}

	/** The compact layout has the inspector beside the picture only when it is wanted: when somebody asks for it, or picks something, as long as they have not sent it away. */
	private boolean sideOpen, sideShown;
	private static final String SIDE = "side";

	/** Never while the mouse holds something: the picture must not change its size below it. */
	private boolean hasSide(@Nullable Scene scene) {
		if (!compact || scene == null) return false;
		if (studio.isLookWanted()) sideOpen = true;
		if (!isHeld()) sideShown = sideOpen || !Editor.folds().isFolded(SIDE) && !studio.picks().keys().isEmpty();
		return sideShown;
	}

	private void side(boolean on) {
		sideOpen = on;
		Editor.folds().fold(SIDE, !on);
	}

	private void side(Ui ui, Layout.Box box) {
		int head = ui.p(40);
		ui.panel("side", box.x(), box.y(), box.w(), head, GRAY_50);
		float size = ui.p(28);
		ui.text(Font.BOLD, box.x() + ui.p(16), box.y() + ui.p(22), INK, ui.fit(Font.BOLD, say("inspector"), box.w() - ui.p(56)));
		if (ui.button("closeside", box.right() - size - ui.p(8), box.y() + ui.p(8), size, size, Sign.CLOSE, Look.QUIET, true)) side(false);
		ui.tip(say("inspector.close"));
		ui.endPanel();
		inspector.draw(ui, studio, new Layout.Box(box.x(), box.y() + head, box.w(), box.h() - head));
	}

	/** How high the timeline should be, in units, or 0 for the usual height. A graph needs more room than a few rows do, unless somebody has chosen the height. */
	private double high(Ui ui) {
		double chosen = heights[compact ? 1 : 0];
		return chosen > 0 || compact || studio.graph() == null ? chosen : ui.height() / host().scale() * 0.45;
	}

	private double band = Layout.TURN_NOBODY;
	private int rows = 3;
	private @Nullable UUID rowsOf;

	/**
	 * How many tracks the timeline makes room for. That, and the height of the line that says who edits (it is low as long as nobody does, or no AI was ever there), never change while somebody drags or types, or has just
	 * done so: nothing may move away from below the mouse, whatever an AI does in the meantime. Another scene is another thing.
	 */
	private int rows(@Nullable Scene scene) {
		UUID now = scene == null ? null : scene.id();
		if (isHeld() || isBusy() && java.util.Objects.equals(now, rowsOf)) return rows;
		rowsOf = now;
		rows = scene == null ? 3 : scene.tracks().size();
		band = scene == null || !studio.isShared() || Say.ai(scene.turn()) == null && !Say.isMine(scene.turn()) ? Layout.TURN_NOBODY : Layout.TURN;
		return rows;
	}

	private void top(Ui ui, Layout.Box box) {
		ui.panel("top", box.x(), box.y(), box.w(), box.h(), GRAY_50);
		ui.rect(box.x(), box.bottom() - ui.p(2), box.w(), ui.p(2), GRAY_25, 0);
		float middle = box.y() + ui.p(24), h = ui.p(CONTROL), x = box.x() + ui.p(8);
		String back = say("recordings");
		float bw = ui.signedWidth(Font.REGULAR, back);
		if (ui.button("back", x, middle - h / 2, bw, h, Sign.LEFT, back, Look.QUIET, true)) Editor.toRecordings();
		ui.tip(say("recordings.tip"));
		x += bw + ui.p(8);

		// From the right: what is needed most is at the edge.
		float right = box.right() - ui.p(16);
		String video = say("video.make");
		float vw = ui.buttonWidth(Font.BOLD, video) + ui.p(8);
		if (ui.button("video", right - vw, middle - h / 2, vw, h, video, Look.PRIMARY, true)) show(EditorWindows.VIDEO);
		right -= vw + ui.p(8);
		// The camera comes before everything else that is here.
		right = tools(ui, right, middle, h, true, x + viewsWidth(ui, false, true) + ui.p(8));

		float from = layout.picture().x();
		String name = studio.info().name();
		boolean narrow = ui.width() / host().scale() < 1500;
		// Over the picture, or further to the left where there is less room.
		from = Math.max(x, Math.min(from, right - viewsWidth(ui, false, true) - ui.p(16)));
		float viewRight = views(ui, Math.max(from + ui.p(8), x), right - ui.p(8), middle, h, false);
		if (x + ui.p(48) < from) ui.text(Font.BOLD, x, middle, INK, ui.fit(Font.BOLD, name, Math.max(0, from - x)));
		else if (!narrow && viewRight + ui.p(60) < right) ui.text(Font.SMALL, viewRight + ui.p(16), middle, DETAIL, ui.fit(Font.SMALL, name, right - viewRight - ui.p(32)));
		ui.endPanel();
	}

	/** From where the recording is seen, and the button that keeps the present view. Gives where it ends. */
	private float views(Ui ui, float x, float right, float middle, float h, boolean small) {
		String put = say("camera.put");
		float sw = viewWidth(ui, small), pw = ui.signedWidth(Font.REGULAR, put), y = middle - h / 2;
		boolean on = studio.replay() != null && studio.scene() != null, both = x + viewsWidth(ui, small, true) <= right;
		if (!both && x + pw > right) return x;
		if (both) {
			String key = Say.key(Action.VIEW);
			int now = studio.view() == Studio.View.SCENE ? 0 : studio.view() == Studio.View.FREE ? 1 : -1;
			int to = ui.segments("view", x, y, 2 * sw, h, now, new String[] {say("view.scene"), say("view.free")}, new String[] {say("view.scene.tip", key), say("view.free.tip", key, Say.key(Action.LEAN_LEFT), Say.key(Action.LEAN_RIGHT))}, on);
			if (to == 0) studio.seeScene();
			if (to == 1) studio.seeFree();
			x += 2 * sw + ui.p(8);
		}
		if (ui.button("put", x, y, pw, h, Sign.CAMERA, put, Look.PLAIN, on)) studio.putCamera();
		ui.tip(say("camera.put.tip", Say.key(Action.CAMERA)) + (view.flies(Editor.keys().of(Action.CAMERA).getFirst().key()) ? "\n" + say("camera.put.flies") : ""));
		x += pw + ui.p(4);
		if (x + Guides.width(ui) > right) return x - ui.p(4);
		Guides.button(ui, x, y, h, on);
		return x + Guides.width(ui);
	}

	private static float viewWidth(Ui ui, boolean small) {
		return Math.max(ui.width(Font.BOLD, say("view.scene")), ui.width(Font.BOLD, say("view.free"))) + ui.p(small ? 18 : 24);
	}

	/** What {@link #views} needs. {@code both}: with the switch, and not only the button for the camera. */
	private static float viewsWidth(Ui ui, boolean small, boolean both) {
		return ui.signedWidth(Font.REGULAR, say("camera.put")) + (both ? 2 * viewWidth(ui, small) + ui.p(12) + Guides.width(ui) : 0);
	}

	/**
	 * Undo, redo, the menu and the button for the other layout. They are drawn from the right to the left. Gives where they begin. Left of {@code least} is something more important. Where there is
	 * too little room, first the words about the undo go, then the button for the layout and the redo, which are in the menu as well.
	 */
	private float tools(Ui ui, float right, float middle, float h, boolean wide, float least) {
		Scene scene = studio.scene();
		Desk desk = studio.desk();
		boolean undoes = desk != null && desk.canUndo(), redoes = desk != null && desk.canRedo();
		Scene.Step undo = desk == null ? null : desk.undoable(), redo = desk == null ? null : desk.redoable();
		float y = middle - h / 2;
		String menu = say("menu");
		float mw = ui.buttonWidth(Font.REGULAR, menu);
		right -= mw;
		if (ui.button("menu", right, y, mw, h, menu, Look.QUIET, true)) ui.open("mainmenu", right, y + h + ui.p(4));
		menu(ui);
		String other = say(compact ? "layout.wide" : "layout.compact");
		float ow = ui.buttonWidth(Font.REGULAR, other), sign = ui.p(34);
		float room = right - least - 2 * sign - ui.p(8);
		boolean switches = room >= ow;
		if (switches) {
			room -= ow;
			right -= ow;
			if (ui.button("layout", right, y, ow, h, other, Look.QUIET, true)) compact = !compact;
			ui.tip(say(compact ? "layout.wide.tip" : "layout.compact.tip", Say.key(Action.LAYOUT)));
		}
		right -= ui.p(8);
		if (wide || redoes) {
			right -= sign;
			if (ui.button("redo", right, y, sign, h, Sign.REDO, Look.QUIET, redoes) && desk != null) desk.redo();
			ui.tip(say("redo") + (redo == null ? "" : ": " + Say.step(redo, scene)) + "  (" + Say.key(Action.REDO) + ")");
		} else {
			room += sign;
		}
		// Says what will be undone, so nobody has to try it to find out. Three letters of it say nothing, and the tip has it as well.
		float words = Math.min(ui.p(ui.width() / host().scale() < 1500 ? 120 : 200), room - ui.p(wide ? 12 : 300));
		String what = undo == null || !undoes || words < ui.p(70) ? "" : ui.fit(Font.SMALL, Say.step(undo, scene), words);
		float uw = what.isEmpty() ? sign : ui.width(Font.SMALL, what) + ui.p(46);
		right -= uw;
		if (ui.button("undo", right, y, uw, h, "", Look.QUIET, undoes) && desk != null) desk.undo();
		ui.tip(say("undo") + (undo == null ? "" : ": " + Say.step(undo, scene)) + "  (" + Say.key(Action.UNDO) + ")");
		ui.sign(Sign.UNDO, right + sign / 2, middle, undoes ? TEXT : GRAY_500);
		ui.text(Font.SMALL, right + ui.p(34), middle, DETAIL, what);
		return right;
	}

	/** The compact layout has them in the line of the turn, between {@code least} and {@code right}. Gives where they begin. */
	float compactButtons(Ui ui, float least, float right, float middle, float h) {
		float need = viewsWidth(ui, true, true), left = tools(ui, right, middle, h, false, least + need + ui.p(8)) - ui.p(8);
		if (left - need < least) need = viewsWidth(ui, true, false);
		if (left - need < least) return left;
		views(ui, left - need, left, middle, h, true);
		return left - need;
	}

	private void menu(Ui ui) {
		float w = ui.p(240);
		List<String> all = OpenWindow.names(true);
		Desk desk = studio.desk();
		// Once an AI was there, the line below the picture has the button.
		boolean alone = studio.scene() != null && !studio.isShared();
		if (!ui.beginPopup("mainmenu", w, ui.menuHeight(all.size() + (compact ? 10 : 7) + (alone ? 1 : 0)))) return;
		int i = 0;
		if (compact) {
			// Here is no room for buttons of their own.
			if (ui.item(i++, w, say("track.add"), "", studio.scene() != null)) ui.open(AddMenu.ID, ui.popupX(), ui.popupY());
			if (ui.item(i++, w, say(desk != null && desk.isEarlierAiTurn() ? "undo_ai.earlier" : "undo_ai"), "", desk != null && desk.canUndoAiTurn())) studio.undoAiTurn();
			if (ui.item(i++, w, say("inspector"), "", studio.scene() != null)) side(!sideShown);
		}
		if (ui.item(i++, w, say("redo"), Say.key(Action.REDO), desk != null && desk.canRedo()) && desk != null) desk.redo();
		if (ui.item(i++, w, say("recordings"), "", true)) Editor.toRecordings();
		if (ui.item(i++, w, say(compact ? "layout.wide" : "layout.compact"), Say.key(Action.LAYOUT), true)) compact = !compact;
		if (ui.item(i++, w, say("hide"), Say.key(Action.HIDE), studio.replay() != null)) Replays.afterFrame(() -> Inside.enter(this));
		for (String id : all) if (ui.item(i++, w, say("window." + id), "", true)) show(id);
		if (ui.item(i++, w, say("game_settings"), "", true)) Replays.afterFrame(this::toGameSettings);
		if (ui.item(i++, w, say("guides"), Say.key(Action.GUIDES), studio.replay() != null)) ui.open(Guides.ID, ui.popupX(), ui.popupY());
		if (alone) {
			if (ui.item(i++, w, say("turn.give"), "", true)) {
				if (desk != null && Say.isMine(studio.scene().turn())) desk.release();
				studio.say(say("turn.how"), say("turn.how.hint"), false);
			}
			ui.tip(say("turn.how") + " " + say("turn.how.hint"));
		}
		if (ui.item(i, w, say("close"), "", true)) Editor.close();
		ui.endPopup();
	}

	/** The moment waits, and all else is as it was when the user comes back. */
	private void toGameSettings() {
		studio.clock().pause();
		ReplayMenus.settings(this);
	}

	/** Opens a window of the menu. */
	public void show(String id) {
		window.open(id, studio);
	}

	/** The name of the open window, or null. */
	public @Nullable String window() {
		return window.id();
	}

	/** The upper edge of the line of the turn can be pulled, to give the timeline more or less room. */
	private void edge(Ui ui) {
		Layout.Box box = layout.turn();
		int reach = ui.p(3);
		ui.panelAbove("edge", box.x(), box.y() - reach, box.w(), 2 * reach, 0);
		ui.hit("pull", box.x(), box.y() - reach, box.w(), 2 * reach);
		if (ui.hovered || ui.held) ui.pointer(Ui.Pointer.UPDOWN);
		if (ui.held && Math.abs(ImGui.getMouseDragDeltaY(0)) > ui.p(2)) sizing = true;
		if (sizing) heights[compact ? 1 : 0] = Math.max(1, (ui.height() - ui.mouseY() - box.h()) / host().scale());
		if (ui.hovered && ImGui.isMouseDoubleClicked(0)) heights[compact ? 1 : 0] = 0;
		if (!ui.held) sizing = false;
		ui.endPanel();
	}

	private void over(Ui ui) {
		window.draw(ui);
		if (question != null) question.draw(ui);
		ui.panelAbove("popups", 0, 0, 1, 1, 0);
		TargetPicker.draw(ui, studio);
		Guides.draw(ui, studio);
		KindPicker.draw(ui, studio);
		HidePick.draw(ui, studio);
		ui.endPanel();
	}

	// ---- keys

	@Override
	protected void wheel(double x, double y) {
		if (view.isFlying()) view.wheel(studio, y);
		else super.wheel(x, y);
		if (!view.isFlying() && y != 0 && studio.replay() != null && !ui().hasPopup() && window.id() == null && question == null && view.isOver(ui())) howToFly();
	}

	@Override
	protected boolean key(KeyEvent event) {
		if (view.isFlying()) {
			inFlight(event);
			return true;
		}
		if (question != null) return true;
		if (window.key(event)) return true;
		Action action = Editor.keys().find(Say.pressed(event));
		if (view.holds()) {
			view.keyWhileHeld(event, action);
			return true;
		}
		// It takes the window away as well, and brings it back.
		if (window.isOpen() && action != Action.HIDE) return true;
		if (action == null || action == Action.LEAN_LEFT || action == Action.LEAN_RIGHT) {
			// In the game these keys move without a button. Here they do so while the picture is held, and nobody can know that.
			if (!event.repeat() && studio.replay() != null && (action != null || view.moves(event))) howToFly();
			return action != null;
		}
		if (event.repeat() && !action.repeats) return true;
		Desk desk = studio.desk();
		switch (action) {
			case PLAY, STOP, BACK, FORWARD, FIVE_BACK, FIVE_FORWARD, SECOND_BACK, SECOND_FORWARD, KEY_BEFORE, KEY_AFTER, MARKER_BEFORE, MARKER_AFTER, GO_IN, GO_OUT, START, END -> studio.time(action);
			case SLOWER, FASTER, SHUTTLE_BACK, SHUTTLE_ON, SLOW_BACK, SLOW_ON -> {
				studio.time(action);
				// The wide layout has it beside the time.
				if (compact) studio.say(say("pace.now", Say.pace(studio.speed())), "", false);
			}
			case TICK_BACK, TICK_FORWARD -> {
				studio.time(action);
				// The wide layout has it below the names of the tracks.
				if (compact && studio.tick() >= 0) studio.say(say("tick.now", studio.tick()), "", false);
			}
			case CAMERA -> studio.putCamera();
			case VIEW -> {
				if (studio.view() == Studio.View.SCENE) studio.seeFree();
				else studio.seeScene();
			}
			case MARK_IN, MARK_OUT, CLEAR_IN, CLEAR_OUT, CLEAR_BOTH, MARKER -> studio.marks(action);
			case EXPORT -> show(EditorWindows.VIDEO);
			case UNDO -> {
				if (desk != null) desk.undo();
			}
			case REDO -> {
				if (desk != null) desk.redo();
			}
			case COPY -> studio.copyPicked();
			case CUT -> {
				studio.copyPicked();
				if (!studio.picks().keys().isEmpty()) studio.removePicked();
			}
			case PASTE -> studio.paste();
			case ALL -> studio.pickAll();
			case DELETE -> studio.removePicked();
			case ZOOM_IN -> studio.axis().zoom(1.4, studio.clock().time());
			case ZOOM_OUT -> studio.axis().zoom(1 / 1.4, studio.clock().time());
			case ZOOM_ALL -> studio.axis().whole();
			case LAYOUT -> compact = !compact;
			case HIDE -> Inside.enter(this);
			case GUIDES -> Guides.toggle(studio);
			// They do something only while somebody flies, and then no key gets here.
			case LEAN_LEFT, LEAN_RIGHT -> {}
			case ZOOM_PICKED -> studio.zoomToPicked();
			case NUDGE_BACK -> studio.nudge(-1);
			case NUDGE_FORWARD -> studio.nudge(1);
			case NUDGE_FAR_BACK -> studio.nudge(-5);
			case NUDGE_FAR_FORWARD -> studio.nudge(5);
		}
		return true;
	}

	/** How one flies, for somebody who tries it as in another program. */
	private void howToFly() {
		// What went wrong is worth more.
		if (studio.note() != null && studio.note().problem()) return;
		studio.say(say("flight.how"), say("flight.how.hint", Say.key(Action.HIDE)), false);
	}

	/** While somebody flies, the keys fly. Besides them only that works which nobody wants to let go of the picture for: the keyframe is of the very moment in which its key goes down, and the flight goes on. */
	private void inFlight(KeyEvent event) {
		if (event.isEscape()) {
			view.end();
			return;
		}
		if (event.repeat() || view.flies(event.key())) return;
		Action action = Editor.keys().inFlight(Say.pressed(event), holdsMore() ? null : teseract.editor.model.Keys.Combo.of(event.key(), event.keycode(), false, false, false));
		if (action == Action.CAMERA) studio.putCamera();
		else if (action == Action.GUIDES) Guides.toggle(studio);
	}

	/** Gives up one thing after the other. When nothing is left, the menu opens, and there the editor can be closed. */
	@Override
	protected void escape() {
		if (question != null) {
			question.answer(false);
			return;
		}
		if (timeline.escape(studio) || view.escape(studio)) return;
		if (studio.picking() != null) studio.pick(null);
		else if (studio.isHiding()) studio.hiding(false);
		else if (window.escape()) return;
		// Before what is picked: that is the same in the rows as in the graph.
		else if (!compact && studio.graph() != null) studio.closeGraph();
		else if (!studio.picks().keys().isEmpty() || studio.picks().track() != null) studio.picks().clear();
		else if (compact) ui().open("mainmenu", ui().width() - ui().p(260), layout.turn().y());
		else ui().open("mainmenu", ui().width() - ui().p(260), layout.top().bottom());
	}
}
