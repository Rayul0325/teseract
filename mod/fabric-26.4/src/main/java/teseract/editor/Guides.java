package teseract.editor;

import static teseract.editor.Say.say;
import static teseract.editor.ui.Theme.*;

import com.google.gson.JsonPrimitive;
import com.mojang.blaze3d.platform.InputConstants;
import imgui.ImDrawList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;
import org.jspecify.annotations.Nullable;
import teseract.editor.model.Keys.Action;
import teseract.editor.model.Preferences;
import teseract.editor.ui.Ui;
import teseract.editor.ui.Ui.Font;
import teseract.editor.ui.Ui.Look;
import teseract.editor.ui.Ui.Sign;
import teseract.replay.Replays;

/**
 * Lines over the picture of the editor that help to place things: thirds, the middle, and what another shape of video would keep. They are settings of the program and belong to no scene. The editor draws them with
 * everything else of its own, after it has taken the picture of the game, so no video, preview or picture of a scene can have them; for a screenshot one frame is drawn without them.
 */
final class Guides {
	private Guides() {}

	static final String ID = "guides";
	private static final String LINES = "composition_lines", FRAME = "frame_lines", NONE = "none";
	static final List<String> COMPOSITIONS = List.of(NONE, "thirds", "center", "both"), FRAMES = List.of(NONE, "16:9", "9:16", "1:1", "4:5", "4:3", "2.39:1");

	/** What the key brings back. */
	private static String lines = "thirds", frame = NONE;
	/** Its name among what somebody has folded away: the cameras of the scene and their way, seen from outside. */
	private static final String PATH = "path";

	static boolean showsPath() {
		return !bare && !Editor.folds().isFolded(PATH);
	}

	private static String now(String key) {
		String now = Editor.preferences().text(key);
		return now == null ? NONE : now;
	}

	static boolean areOn() {
		return !now(LINES).equals(NONE) || !now(FRAME).equals(NONE);
	}

	/** Whether the last press of the key took lines away, and whether it was the key that hid the cameras. */
	private static boolean linesToo, pathByKey;

	/** Hides all of them, or shows what was there before. Whoever sees the scene's cameras from outside hides those as well. */
	static void toggle(Studio studio) {
		boolean outside = studio.view() == Studio.View.FREE, path = outside && !Editor.folds().isFolded(PATH);
		if (areOn() || path) {
			linesToo = areOn();
			if (linesToo) {
				lines = now(LINES);
				frame = now(FRAME);
			}
			if (path) {
				Editor.folds().fold(PATH, true);
				pathByKey = true;
			}
			set(studio, LINES, NONE);
			set(studio, FRAME, NONE);
			return;
		}
		// Whoever had switched the cameras off keeps them off. If nothing else would come, they do.
		if (outside && (pathByKey || !linesToo)) {
			Editor.folds().fold(PATH, false);
			pathByKey = false;
		}
		if (outside && !linesToo) return;
		set(studio, LINES, lines);
		set(studio, FRAME, frame);
	}

	private static void set(Studio studio, String key, String value) {
		Preferences all = Editor.preferences();
		if (now(key).equals(value)) return;
		all.set(key, new JsonPrimitive(value)).whenComplete((_, failure) -> {
			if (failure != null) studio.failed(failure);
		});
	}

	// ---- the switch

	/** So wide is the button, in pixels. */
	static float width(Ui ui) {
		return ui.p(32);
	}

	static void button(Ui ui, float x, float y, float h, boolean usable) {
		if (ui.button("guides", x, y, width(ui), h, Sign.GRID, areOn() ? Look.PICKED : Look.QUIET, usable)) ui.open(ID, x, y + h + ui.p(4));
		ui.tip(say("guides.tip", Say.key(Action.GUIDES)));
	}

	/** Once in every frame, for when it is open. It stays open while somebody tries what fits. */
	static void draw(Ui ui, Studio studio) {
		float w = ui.p(320), row = ui.p(28), shape = ui.p(58);
		if (!ui.beginPopup(ID, w, ui.p(240))) return;
		float x = ui.popupX() + ui.p(14), y = ui.popupY() + ui.p(10), wide = w - ui.p(28);
		ui.text(Font.BOLD, x, y + ui.p(10), INK, say("guides.lines"));
		y += ui.p(28);
		int picked = ui.segments("lines", x, y, wide, row, COMPOSITIONS.indexOf(now(LINES)), COMPOSITIONS.stream().map(one -> say("guides.lines." + one)).toArray(String[]::new));
		if (picked >= 0) set(studio, LINES, COMPOSITIONS.get(picked));
		y += row + ui.p(14);
		ui.text(Font.BOLD, x, y + ui.p(10), INK, say("guides.frame"));
		y += ui.p(28);
		float each = wide / FRAMES.size();
		for (int i = 0; i < FRAMES.size(); i++) {
			String one = FRAMES.get(i);
			boolean on = one.equals(now(FRAME));
			float bx = x + i * each, middle = bx + each / 2;
			if (ui.button("frame" + one, bx, y, each - ui.p(2), shape, "", on ? Look.PICKED : Look.FAINT, true)) set(studio, FRAME, one);
			ui.tip(say(one.equals(NONE) ? "guides.frame.none.tip" : "guides.frame.tip", one));
			int ink = on ? INK : DETAIL;
			if (i > 0) {
				Layout.Box box = Layout.fit(new Layout.Box(Math.round(middle - ui.p(13)), Math.round(y + ui.p(6)), ui.p(26), ui.p(26)), aspect(one), 0);
				ui.frame(box.x(), box.y(), box.w(), box.h(), ink, 1);
			}
			ui.textCentered(Font.SMALL, bx, each - ui.p(2), y + ui.p(i > 0 ? 45 : 29), ink, i > 0 ? one : say("guides.lines.none"));
		}
		y += shape + ui.p(12);
		ui.text(Font.REGULAR, x, y + ui.p(12), TEXT, ui.fit(Font.REGULAR, say("guides.path"), wide - ui.p(40)));
		boolean path = !Editor.folds().isFolded(PATH);
		if (ui.toggle("path", x + wide - ui.p(28), y + ui.p(12), path)) {
			Editor.folds().fold(PATH, path);
			pathByKey = false;
		}
		ui.tip(say("guides.path.tip"));
		y += ui.p(34);
		ui.text(Font.SMALL, x, y + ui.p(8), DETAIL, ui.fit(Font.SMALL, say("guides.never"), wide));
		ui.endPopup();
	}

	/** Width divided by height, of a name like "2.39:1". */
	static double aspect(String name) {
		int colon = name.indexOf(':');
		return Double.parseDouble(name.substring(0, colon)) / Double.parseDouble(name.substring(colon + 1));
	}

	/** The part of the picture that a video of this shape would keep: as high or as wide as the picture, in its middle. */
	static Layout.Box kept(Layout.Box picture, String frame) {
		return frame.equals(NONE) ? picture : Layout.fit(picture, aspect(frame), 0);
	}

	// ---- over the picture

	static void over(Ui ui, Layout.Box box) {
		if (bare || !areOn()) return;
		Layout.Box in = kept(box, now(FRAME));
		int dark = alpha(GRAY_25, 165);
		if (in.x() > box.x()) {
			ui.rect(box.x(), box.y(), in.x() - box.x(), box.h(), dark, 0);
			ui.rect(in.right(), box.y(), box.right() - in.right(), box.h(), dark, 0);
		}
		if (in.y() > box.y()) {
			ui.rect(box.x(), box.y(), box.w(), in.y() - box.y(), dark, 0);
			ui.rect(box.x(), in.bottom(), box.w(), box.bottom() - in.bottom(), dark, 0);
		}
		if (!in.equals(box)) ui.frame(in.x(), in.y(), in.w(), in.h(), alpha(WHITE, 200), 0);
		String lines = now(LINES);
		// The thirds go with the frame: that is the picture somebody will see.
		if (lines.equals("thirds") || lines.equals("both")) for (int i = 1; i < 3; i++) {
			line(ui, in.x() + in.w() * i / 3F, in.y(), in.x() + in.w() * i / 3F, in.bottom());
			line(ui, in.x(), in.y() + in.h() * i / 3F, in.right(), in.y() + in.h() * i / 3F);
		}
		if (lines.equals("center") || lines.equals("both")) {
			float x = in.x() + in.w() / 2F, y = in.y() + in.h() / 2F, r = Math.min(in.w(), in.h()) * 0.06F;
			line(ui, x - r, y, x + r, y);
			line(ui, x, y - r, x, y + r);
		}
	}

	/** White with a dark edge, so that it is seen on snow and at night. */
	private static void line(Ui ui, float x0, float y0, float x1, float y1) {
		ImDrawList d = ui.list();
		x0 = Math.round(x0) + 0.5F;
		y0 = Math.round(y0) + 0.5F;
		x1 = Math.round(x1) + 0.5F;
		y1 = Math.round(y1) + 0.5F;
		d.addLine(x0, y0, x1, y1, alpha(GRAY_25, 90), ui.p(3));
		d.addLine(x0, y0, x1, y1, alpha(WHITE, 170), Math.max(1, ui.p(1)));
	}

	// ---- screenshots

	private static boolean bare;
	private static @Nullable KeyEvent picture;

	/** A key went down in the editor. True if it was the one for screenshots and has to wait for a frame without lines. */
	public static boolean pressed(KeyEvent event) {
		Minecraft game = Minecraft.getInstance();
		if (bare || event.repeat() || !(game.gui.screen() instanceof EditorScreen screen) || !game.options.keyScreenshot.matches(event) || !areOn() && !(screen.studio().view() == Studio.View.FREE && showsPath())) return false;
		picture = event;
		bare = true;
		return true;
	}

	/** After every frame that was drawn with the editor. */
	static void drawn() {
		KeyEvent wanted = picture;
		if (wanted == null || !built) return;
		picture = null;
		bare = built = false;
		Replays.afterFrame(() -> Minecraft.getInstance().handleGlobalKeyPress(InputConstants.getKey(wanted), wanted.hasControlDownWithQuirk()));
	}

	/** The editor goes away before that frame came. */
	static void left() {
		picture = null;
		bare = built = false;
	}

	private static boolean built;

	/** The editor has built a frame. */
	static void built() {
		built = bare;
	}
}
