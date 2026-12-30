package teseract.editor.ui;

import static teseract.editor.ui.Theme.*;

import imgui.ImDrawList;
import imgui.ImFont;
import imgui.ImGui;
import imgui.flag.ImGuiHoveredFlags;
import imgui.flag.ImGuiPopupFlags;
import imgui.flag.ImGuiStyleVar;
import imgui.flag.ImGuiWindowFlags;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import teseract.editor.model.Field;
import teseract.editor.model.Line;
import teseract.editor.model.Slide;

/**
 * Buttons, fields and texts, in the looks of {@link Theme}. Places are in pixels; {@link #p} turns the units of the design into them. Everything is said anew in every frame, and
 * answers at once whether it was used.
 */
public final class Ui {
	public enum Font { TITLE, REGULAR, BOLD, SMALL }

	/** Signs that everybody knows from other programs, from Spectrum 2. They are letters of a font of their own: see {@code scripts/make-icons.py}, which has them in the same order. */
	public enum Sign {
		PLAY, PAUSE, STEP_BACK, STEP_ON, UNDO, REDO, MORE, LEFT, RIGHT, DOWN, CLOSE, DELETE, EDIT, FOLDER, FILM, IMAGE, ADD, EYE, PLACE, SETTINGS, ALERT, DONE, PAUSED, CLOCK, CAMERA, FIRST_MOMENT, LAST_MOMENT, EYE_OFF, LOCK, UNLOCKED, GRID;

		static final int FIRST = 0xE000;
		private final String letter = String.valueOf((char) (FIRST + ordinal()));
	}

	/** How a button looks. */
	public enum Look { PLAIN, PRIMARY, LIGHT, QUIET, FAINT, PICKED, DANGER }

	/** What the mouse pointer should look like. */
	public enum Pointer { ARROW, HAND, TEXT, SIDEWAYS, UPDOWN, CROSS }

	private static final int PANEL = ImGuiWindowFlags.NoDecoration | ImGuiWindowFlags.NoMove | ImGuiWindowFlags.NoSavedSettings | ImGuiWindowFlags.NoNav | ImGuiWindowFlags.NoBringToFrontOnFocus
			| ImGuiWindowFlags.NoFocusOnAppearing | ImGuiWindowFlags.NoScrollWithMouse;
	private static final int POPUP = ImGuiWindowFlags.NoDecoration | ImGuiWindowFlags.NoMove | ImGuiWindowFlags.NoSavedSettings | ImGuiWindowFlags.NoNav;

	private final Letters letters;
	private @Nullable ImFont title, regular, bold, small, signs, smallSigns;
	private int titleLine, line, smallLine, sign, smallSign;
	private float scale = 1;
	private float width, height, mouseX, mouseY;
	/** Where the next shapes go. */
	private @Nullable ImDrawList list;

	/** About the last thing that was drawn: the mouse is over it, or holds it. */
	public boolean hovered, held;
	/** Keys that are held down. */
	public boolean shift, control, alt;
	private Pointer pointer = Pointer.ARROW;

	private @Nullable Typing typing;
	private boolean typingSeen, enter, wasAnyPopup, closePopup, popupSeen;
	private @Nullable String opens;
	private float opensX, opensY;
	private @Nullable Pull pull;
	private boolean dropsPull;
	private @Nullable String tip;
	private long blink;

	/** Somebody types in a field. */
	private static final class Typing {
		final String id, before, about;
		final Line line;
		float x, y, h;

		Typing(String id, String about, String text) {
			this.id = id;
			this.about = about;
			before = text;
			line = new Line(text);
		}
	}

	/** Somebody drags a number. */
	private static final class Pull {
		final String id, about;
		final double from;
		final float x;
		double pixels;
		boolean moved;
		/** For a slider: where the knob was taken, and whether it jumped there because the mouse was pressed beside it. */
		double place;
		boolean jumped;

		Pull(String id, String about, double from, float x) {
			this.id = id;
			this.about = about;
			this.from = from;
			this.x = x;
		}
	}

	/** What somebody does to a number: drags it, has let go or typed it, or gave up. {@code from} is what it was before. */
	public record Change(double value, double from, boolean typed, Phase phase) {
		/** How much more it is than before. */
		public double by() {
			return value - from;
		}
	}

	public enum Phase { DRAGS, DONE, DROPPED }

	Ui(Letters letters) {
		this.letters = letters;
	}

	/** {@code sizes} are the heights of the lines, in this order. */
	void fonts(ImFont title, ImFont regular, ImFont bold, ImFont small, ImFont signs, ImFont smallSigns, int[] sizes, float scale) {
		this.title = title;
		this.regular = regular;
		this.bold = bold;
		this.small = small;
		this.signs = signs;
		this.smallSigns = smallSigns;
		titleLine = sizes[0];
		line = sizes[1];
		smallLine = sizes[2];
		sign = sizes[3];
		smallSign = sizes[4];
		widths.clear();
		this.scale = scale;
	}

	// ---- a frame

	void begin(float width, float height) {
		this.width = width;
		this.height = height;
		mouseX = ImGui.getMousePosX();
		mouseY = ImGui.getMousePosY();
		pointer = Pointer.ARROW;
		tip = null;
		typingSeen = false;
		grabs = false;
		if (!ImGui.isMouseDown(0) && !ImGui.isMouseReleased(0)) dropped = false;
		if (spots != null) spots.clear();
		inside.clear();
		scopes.clear();
		scope = 0;
		fade = 1;
		passed = Motion.isStill() ? 1 : ImGui.getIO().getDeltaTime() / MOVES;
		ImGui.pushFont(regular, line);
	}

	void end() {
		if (refused != null) showTip(refused.text, refused.x, refused.y);
		else if (tip != null) showTip(tip, mouseX() + p(12), mouseY() + p(20));
		if (refused != null && System.nanoTime() > refused.until) refused = null;
		ImGui.popFont();
		if (!typingSeen) typing = null;
		if (pull != null && !ImGui.isMouseDown(0)) pull = null;
		enter = false;
		dropsPull = false;
		boolean any = ImGui.isPopupOpen("", ImGuiPopupFlags.AnyPopup);
		// Only a popup that was there has heard that it should close.
		if (!any || popupSeen) closePopup = false;
		popupSeen = false;
		wasAnyPopup = any;
	}

	/** So long something takes to get from one look to another, in seconds. */
	private static final float MOVES = 0.1F;
	/** The part of that which has passed since the last frame. */
	private float passed;
	/** What is on its way or has arrived, from 0 to 1. What rests at 0 is not here. */
	private final java.util.HashMap<Integer, Float> ways = new java.util.HashMap<>();
	/** How much of everything that is drawn can be seen. */
	private float fade = 1;

	/** The system asks for less movement. */
	public boolean isStill() {
		return Motion.isStill();
	}

	/** From 0 to 1 while {@code on} is true, and back again: calm, in a tenth of a second, or at once if the system asks for less movement. */
	public float way(String id, boolean on) {
		return way(id, ' ', on);
	}

	/** {@code what} tells several of the same thing apart. */
	private float way(String id, char what, boolean on) {
		// Nearly always nothing moves.
		if (!on && ways.isEmpty()) return 0;
		int key = (scope * 31 + id.hashCode()) * 31 + what;
		Float at = ways.get(key);
		if (at == null && !on) return 0;
		float now = Math.clamp((at == null ? 0 : at) + (on ? passed : -passed), 0, 1);
		if (now <= 0) ways.remove(key);
		else ways.put(key, now);
		// Fast at first, and then it settles.
		return 1 - (1 - now) * (1 - now);
	}

	/** The same for something that has begun at this time of {@link System#nanoTime}. */
	public float since(long begun) {
		float now = Motion.isStill() ? 1 : Math.clamp((System.nanoTime() - begun) / (MOVES * 1e9F), 0, 1);
		return 1 - (1 - now) * (1 - now);
	}

	/** Everything until the next call can be seen only so far, from 0 to 1. */
	public void fade(float part) {
		fade = part;
	}

	private int seen(int color) {
		return fade >= 1 ? color : color & 0xFFFFFF | Math.round((color >>> 24) * fade) << 24;
	}

	/** Nobody types or drags any more. */
	void forget() {
		ways.clear();
		refused = null;
		typing = null;
		pull = null;
		opens = null;
		closePopup = enter = wasAnyPopup = false;
	}

	public Pointer pointer() {
		return pointer;
	}

	public void pointer(Pointer pointer) {
		this.pointer = pointer;
	}

	/** Pixels for so many units. */
	public int p(double units) {
		return (int) Math.round(units * scale);
	}

	public float width() {
		return width;
	}

	public float height() {
		return height;
	}

	/** Where the mouse was when this frame began. It is kept here because ImGui may only be asked within a frame: anywhere else, such as in what a key or the wheel does, the game would be gone. */
	public float mouseX() {
		return mouseX;
	}

	public float mouseY() {
		return mouseY;
	}

	public boolean isOver(float x, float y, float w, float h) {
		return mouseX() >= x && mouseX() < x + w && mouseY() >= y && mouseY() < y + h;
	}

	public ImDrawList list() {
		return java.util.Objects.requireNonNull(list);
	}

	// ---- places

	/** A part of the screen with a background of its own. End it with {@link #endPanel}. */
	public void panel(String id, float x, float y, float w, float h, int color) {
		panel(id, x, y, w, h, color, PANEL);
	}

	/** The same for something that lies over the other panels. */
	public void panelAbove(String id, float x, float y, float w, float h, int color) {
		// ImGui puts windows that never come to the front behind all others.
		panel(id, x, y, w, h, color, PANEL & ~ImGuiWindowFlags.NoBringToFrontOnFocus);
	}

	/** The next panel comes before all others, also before one that was clicked last. Not in every frame: it takes away what is held elsewhere. */
	public void nextToFront() {
		ImGui.setNextWindowFocus();
	}

	private void panel(String id, float x, float y, float w, float h, int color, int flags) {
		ImGui.setNextWindowPos(x, y);
		ImGui.setNextWindowSize(Math.max(1, w), Math.max(1, h));
		ImGui.begin(id, flags | ImGuiWindowFlags.NoBackground);
		list = ImGui.getWindowDrawList();
		if (color != 0) rect(x, y, w, h, color, 0);
	}

	public void endPanel() {
		ImGui.end();
	}

	private final List<ImDrawList> outer = new ArrayList<>();
	private float scrollTop;

	/** Whether lists that are drawn from now on go to their top. */
	public void toTop(boolean wanted) {
		toTop = wanted;
	}

	private boolean toTop;

	/** A part of a panel whose contents can be longer than it. Gives the y at which the contents begin. */
	public float beginScroll(String id, float x, float y, float w, float h) {
		if (spots != null) spots.put("scroll " + id, new float[] {x, y, w, h});
		ImGui.setCursorScreenPos(x, y);
		if (toTop) ImGui.setNextWindowScroll(0, 0);
		ImGui.beginChild(id, Math.max(1, w), Math.max(1, h), 0, ImGuiWindowFlags.NoSavedSettings | ImGuiWindowFlags.NoNav | ImGuiWindowFlags.NoBackground);
		outer.add(list());
		list = ImGui.getWindowDrawList();
		return scrollTop = y - ImGui.getScrollY();
	}

	/** {@code bottom} is the y at which the contents end. */
	public void endScroll(float bottom) {
		ImGui.setCursorScreenPos(ImGui.getWindowPosX(), scrollTop);
		ImGui.dummy(1, Math.max(1, bottom - scrollTop));
		ImGui.endChild();
		list = outer.removeLast();
	}

	// ---- shapes and texts

	public void rect(float x, float y, float w, float h, int color, double radius) {
		list().addRectFilled(x, y, x + w, y + h, seen(color), (float) (radius * scale));
	}

	public void frame(float x, float y, float w, float h, int color, double radius) {
		list().addRect(x + 0.5F, y + 0.5F, x + w - 0.5F, y + h - 0.5F, seen(color), (float) (radius * scale), 0, Math.max(1, p(1)));
	}

	/** A frame around something, so far away that it does not lie on it. Around what is picked or typed in. */
	public void ring(float x, float y, float w, float h, int color, double radius) {
		int thick = Math.max(2, p(2));
		float out = thick / 2F + p(1);
		list().addRect(x - out, y - out, x + w + out, y + h + out, seen(color), (float) (radius * scale) + out, 0, thick);
	}

	/** The soft edge of something that lies over everything else. */
	public void shadow(float x, float y, float w, float h, double radius) {
		for (int i = 1; i <= 6; i++) list().addRectFilled(x - p(2 * i), y - p(2 * i) + p(4), x + w + p(2 * i), y + h + p(2 * i) + p(4), seen(alpha(0, 16)), (float) (radius * scale) + p(2 * i));
	}

	/** A well-known sign, with its middle here. */
	public void sign(Sign what, float x, float y, int color) {
		sign(list(), what, x, y, color, false);
	}

	public void smallSign(Sign what, float x, float y, int color) {
		sign(list(), what, x, y, color, true);
	}

	private void sign(ImDrawList to, Sign what, float x, float y, int color, boolean isSmall) {
		int size = isSmall ? smallSign : sign;
		to.addText(java.util.Objects.requireNonNull(isSmall ? smallSigns : signs), size, Math.round(x - size / 2F), Math.round(y - size / 2F), seen(color), what.letter);
	}

	/** A line that lies on whole pixels. */
	public void across(float x, float y, float w, int color) {
		rect(x, y, w, Math.max(1, p(1)), color, 0);
	}

	public void down(float x, float y, float h, int color) {
		rect(x, y, Math.max(1, p(1)), h, color, 0);
	}

	public void picture(Picture picture, float x, float y, float w, float h, double radius) {
		list().addImageRounded(Paint.picture(picture), x, y, x + w, y + h, 0, 1, 1, 0, seen(WHITE), (float) (radius * scale));
	}

	/** A small picture of a block, as in the inventory. */
	public void block(net.minecraft.world.level.block.state.BlockState state, float x, float y, float size) {
		Block.draw(this, state, x, y, size);
	}

	/** Four corners on the screen, and where they are on the sheet of all blocks. */
	void sprite(float[] at, float[] uv, int color) {
		list().addImageQuad(Paint.BLOCKS, at[0], at[1], at[2], at[3], at[4], at[5], at[6], at[7], uv[0], uv[1], uv[2], uv[3], uv[4], uv[5], uv[6], uv[7], seen(color));
	}

	/** The middle of a picture, cut so that it fills this place, and as dark as {@code tint} makes it. */
	public void cover(Picture picture, float x, float y, float w, float h, double radius, int tint) {
		float shape = picture.shape(), wanted = w / h, across = shape > wanted ? (1 - wanted / shape) / 2 : 0, up = shape < wanted ? (1 - shape / wanted) / 2 : 0;
		list().addImageRounded(Paint.picture(picture), x, y, x + w, y + h, across, 1 - up, 1 - across, up, seen(tint), (float) (radius * scale));
	}

	private ImFont face(Font font) {
		return java.util.Objects.requireNonNull(switch (font) {
			case TITLE -> title;
			case REGULAR -> regular;
			case BOLD -> bold;
			case SMALL -> small;
		});
	}

	/** Pixels from the upper to the lower edge of a line. */
	public int line(Font font) {
		return font == Font.SMALL ? smallLine : font == Font.TITLE ? titleLine : line;
	}

	/** The same texts are measured in every frame. */
	private final java.util.Map<Font, java.util.Map<String, Float>> widths = new java.util.EnumMap<>(Font.class);
	private static final int MOST_WIDTHS = 2000;

	public float width(Font font, String text) {
		if (text.isEmpty()) return 0;
		java.util.Map<String, Float> known = widths.computeIfAbsent(font, _ -> new java.util.HashMap<>());
		Float now = known.get(text);
		if (now != null) return now;
		boolean isNew = letters.see(text);
		float w = face(font).calcTextSizeAX(line(font), Float.MAX_VALUE, 0, text);
		if (known.size() >= MOST_WIDTHS) known.clear();
		// Letters that are not on the sheet yet have another width.
		if (!isNew) known.put(text, w);
		return w;
	}

	/** One line of text. {@code middle} is the y of its middle. */
	public void text(Font font, float x, float middle, int color, String text) {
		text(list(), font, x, middle, color, text);
	}

	public void text(ImDrawList to, Font font, float x, float middle, int color, String text) {
		if (text.isEmpty()) return;
		letters.see(text);
		to.addText(face(font), line(font), Math.round(x), Math.round(middle - line(font) / 2F), seen(color), text);
	}

	public void textRight(Font font, float right, float middle, int color, String text) {
		text(font, right - width(font, text), middle, color, text);
	}

	public void textCentered(Font font, float x, float w, float middle, int color, String text) {
		text(font, x + (w - width(font, text)) / 2, middle, color, text);
	}

	/** The text, or as much of it as fits, with dots. */
	public String fit(Font font, String text, float most) {
		if (width(font, text) <= most) return text;
		int low = 0, high = text.length();
		while (low < high) {
			int mid = (low + high + 1) / 2;
			if (width(font, text.substring(0, mid) + "…") <= most) low = mid;
			else high = mid - 1;
		}
		if (cuts != null) cuts.add(text);
		return text.substring(0, low).stripTrailing() + "…";
	}

	private java.util.@Nullable Set<String> cuts;

	/** For tests: every text that had no room since this was asked for the last time. */
	public java.util.Set<String> cuts() {
		java.util.Set<String> all = cuts == null ? java.util.Set.of() : cuts;
		cuts = new java.util.HashSet<>();
		return all;
	}

	/** Breaks a text between words, and a word only if it is longer than a line, as a path can be. */
	public List<String> lines(Font font, String text, float most) {
		return lines(text, one -> width(font, one) <= most);
	}

	static List<String> lines(String text, java.util.function.Predicate<String> fits) {
		List<String> all = new ArrayList<>();
		for (String part : text.split("\n")) {
			String now = "";
			for (String word : part.split(" ")) {
				String longer = now.isEmpty() ? word : now + " " + word;
				if (fits.test(longer)) {
					now = longer;
					continue;
				}
				if (!now.isEmpty()) all.add(now);
				while (!fits.test(word)) {
					int end = 1;
					while (end < word.length() && fits.test(word.substring(0, end + 1))) end++;
					if (end < word.length() && Character.isLowSurrogate(word.charAt(end)) && end > 1) end--;
					if (end >= word.length()) break;
					all.add(word.substring(0, end));
					word = word.substring(end);
				}
				now = word;
			}
			all.add(now);
		}
		return all;
	}

	/** Several lines, from {@code y} down. Gives the y below them. */
	public float paragraph(Font font, float x, float y, float most, int color, String text) {
		int step = line(font) + p(4);
		for (String one : lines(font, text, most)) {
			text(font, x, y + step / 2F, color, one);
			y += step;
		}
		return y;
	}

	// ---- things to click

	/** Everything until {@link #leave} has names of its own, so that the same button can be there for many things. */
	public void enter(String name) {
		ImGui.pushID(name);
		scopes.addLast(scope);
		scope = scope * 31 + name.hashCode();
		if (spots != null) inside.add(name);
	}

	/** A number for where we are, as ImGui has one, but without asking it. */
	private int scope;
	private final java.util.ArrayDeque<Integer> scopes = new java.util.ArrayDeque<>();

	public void leave() {
		ImGui.popID();
		scope = scopes.removeLast();
		if (spots != null) inside.removeLast();
	}

	/** What the fields are about that are drawn now. */
	private String about = "";

	/**
	 * Everything until {@link #endAbout} is about this thing, such as a keyframe. If another one takes its place while a field of it is held or typed in, that is given up and never goes on
	 * with the other one. The names for tests stay the same.
	 */
	public void about(Object thing) {
		about = thing.toString();
		ImGui.pushID(about);
	}

	public void endAbout() {
		about = "";
		ImGui.popID();
	}

	/** For tests, which click where people do: the places of everything in the last frame, by name. Null, and free, for everybody else. */
	private java.util.@Nullable Map<String, float[]> spots;
	private final List<String> inside = new ArrayList<>();

	public java.util.Map<String, float[]> spots() {
		if (spots == null) spots = new java.util.HashMap<>();
		return spots;
	}

	/** Something that can be clicked, without any looks. True when the mouse was let go over it. */
	public boolean hit(String id, float x, float y, float w, float h) {
		if (spots != null) spots.put(String.join("/", inside) + (inside.isEmpty() ? "" : "/") + id, new float[] {x, y, w, h});
		ImGui.setCursorScreenPos(x, y);
		boolean used = ImGui.invisibleButton(id, Math.max(1, w), Math.max(1, h));
		hovered = ImGui.isItemHovered();
		held = ImGui.isItemActive();
		return used;
	}

	/** The same for something with other buttons on it, which come later. */
	public boolean hitBelow(String id, float x, float y, float w, float h) {
		ImGui.setNextItemAllowOverlap();
		return hit(id, x, y, w, h);
	}

	/** Explains the last thing when the mouse rests on it. */
	public void tip(String text) {
		if (ImGui.isItemHovered(ImGuiHoveredFlags.DelayNormal | ImGuiHoveredFlags.Stationary) && pull == null) tip = tip == null ? text : tip + "\n" + text;
	}

	/** Says beside a field why it did not take what somebody typed, or not all of it. */
	private static final class Refused {
		final String id, about, text;
		final long until = System.nanoTime() + 7_000_000_000L;
		float x, y;

		Refused(String id, String about, String text) {
			this.id = id;
			this.about = about;
			this.text = text;
		}
	}

	/** The words for it, which come from outside: here nobody knows the language. */
	public interface Limits {
		String between(String least, String most);

		/** Something that cannot be read. {@code example} is how it is written. */
		String unreadable(String example);
	}

	/** Set once, by whoever has the words. */
	public static @Nullable Limits limits;

	private @Nullable Refused refused;

	private void refuse(String id, @Nullable String least, @Nullable String most, String example, float x, float y) {
		if (limits == null) return;
		refused = new Refused(id, about, least == null || most == null ? limits.unreadable(example) : limits.between(least, most));
		refused.x = x;
		refused.y = y;
	}

	/** What is said now about a field that did not take something, or null. */
	public @Nullable String refused() {
		return refused == null ? null : refused.text;
	}

	private void showTip(String text, float left, float under) {
		float most = p(280);
		List<String> lines = lines(Font.SMALL, text, most);
		float w = 0;
		for (String one : lines) w = Math.max(w, width(Font.SMALL, one));
		int step = smallLine + p(4), pad = p(8);
		float tw = w + 2 * pad, th = lines.size() * step + 2 * pad - p(4);
		float x = Math.clamp(left, pad, Math.max(pad, width - tw - pad)), y = under;
		if (y + th > height) y = under - th - p(28);
		ImDrawList top = ImGui.getForegroundDrawList();
		top.addRectFilled(x, y, x + tw, y + th, GRAY_200, (float) (RADIUS * scale));
		top.addRect(x + 0.5F, y + 0.5F, x + tw - 0.5F, y + th - 0.5F, GRAY_400, (float) (RADIUS * scale));
		for (int i = 0; i < lines.size(); i++) text(top, Font.SMALL, x + pad, y + pad + i * step + (step - p(4)) / 2F, INK, lines.get(i));
	}

	/** The shape of a button without anything on it. Gives the color for that. */
	private int body(String id, float x, float y, float w, float h, Look look, boolean on) {
		boolean down = held && hovered && on;
		float over = way(id, '~', hovered && on);
		int back = switch (look) {
			case PLAIN -> !on ? GRAY_75 : down ? GRAY_300 : mix(GRAY_100, GRAY_200, over);
			case PRIMARY -> !on ? GRAY_100 : down ? BLUE_700 : mix(BLUE_800, BLUE_700, over);
			case DANGER -> !on ? GRAY_100 : down ? RED_700 : mix(RED_800, RED_700, over);
			case LIGHT -> down ? GRAY_800 : mix(GRAY_900, WHITE, over);
			case QUIET, FAINT -> down ? GRAY_300 : over <= 0 ? 0 : alpha(GRAY_200, Math.round(255 * over));
			case PICKED -> mix(GRAY_300, GRAY_400, over);
		};
		// What is held down goes in a little.
		int in = down ? Math.max(1, p(1)) : 0;
		if (back != 0) rect(x + in, y + in, w - 2 * in, h - 2 * in, back, RADIUS);
		return !on ? GRAY_500 : switch (look) {
			case PRIMARY, DANGER -> WHITE;
			case LIGHT -> GRAY_25;
			case PICKED -> INK;
			case FAINT -> mix(DETAIL, INK, over);
			case QUIET, PLAIN -> mix(TEXT, INK, over);
		};
	}

	public boolean button(String id, float x, float y, float w, float h, String label, Look look, boolean on) {
		boolean used = hit(id, x, y, w, h) && on;
		int ink = body(id, x, y, w, h, look, on);
		Font font = look == Look.PRIMARY || look == Look.DANGER || look == Look.LIGHT || look == Look.PICKED ? Font.BOLD : h <= p(28) ? Font.SMALL : Font.REGULAR;
		textCentered(font, x, w, y + h / 2, ink, fit(font, label, w - p(8)));
		return used;
	}

	/** One with a sign instead of words. Always say with {@link #tip} what it does. */
	public boolean button(String id, float x, float y, float w, float h, Sign what, Look look, boolean on) {
		boolean used = hit(id, x, y, w, h) && on;
		sign(list(), what, x + w / 2, y + h / 2, body(id, x, y, w, h, look, on), h < p(28));
		return used;
	}

	/** One with a sign before the words. */
	public boolean button(String id, float x, float y, float w, float h, Sign what, String label, Look look, boolean on) {
		boolean used = hit(id, x, y, w, h) && on;
		int ink = body(id, x, y, w, h, look, on);
		Font font = look == Look.PRIMARY ? Font.BOLD : h <= p(28) ? Font.SMALL : Font.REGULAR;
		String text = fit(font, label, w - p(38));
		float all = smallSign + p(6) + width(font, text), left = x + (w - all) / 2;
		sign(list(), what, left + smallSign / 2F, y + h / 2, ink, true);
		text(font, left + smallSign + p(6), y + h / 2, ink, text);
		return used;
	}

	public boolean button(String id, float x, float y, float w, float h, String label) {
		return button(id, x, y, w, h, label, Look.PLAIN, true);
	}

	/** How wide a button is that shows all of this. */
	public float buttonWidth(Font font, String label) {
		return width(font, label) + p(24);
	}

	/** The same with a sign before the words. */
	public float signedWidth(Font font, String label) {
		return width(font, label) + smallSign + p(30);
	}

	/** On or off. True when it was changed. */
	public boolean toggle(String id, float x, float middle, boolean on) {
		int w = p(28), h = p(16);
		boolean used = hit(id, x, middle - h / 2F, w, h);
		float there = way(id, '=', on), over = way(id, '~', hovered);
		rect(x, middle - h / 2F, w, h, mix(mix(GRAY_400, GRAY_500, over), mix(BLUE_800, BLUE_900, over), there), 8);
		float knob = x + h / 2F + (w - h) * there;
		list().addCircleFilled(knob, middle, h / 2F - p(2), seen(WHITE));
		return used;
	}

	/** One of a few. Gives the one that was clicked, or -1. */
	public int segments(String id, float x, float y, float w, float h, int now, String... all) {
		return segments(id, x, y, w, h, now, all, null, true);
	}

	/** {@code tips} explain each of them. */
	public int segments(String id, float x, float y, float w, float h, int now, String[] all, String @Nullable [] tips, boolean usable) {
		int clicked = -1, in = p(2);
		float each = (w - 2 * in) / all.length;
		rect(x, y, w, h, GRAY_25, RADIUS);
		frame(x, y, w, h, GRAY_200, RADIUS);
		for (int i = 0; i < all.length; i++) {
			float left = Math.round(x + in + i * each), wide = Math.round(x + in + (i + 1) * each) - left;
			if (hit(id + i, left, y + in, wide, h - 2 * in) && usable) clicked = i;
			if (tips != null) tip(tips[i]);
			boolean on = i == now && usable;
			float over = way(id, (char) ('a' + i), hovered && !on && usable);
			if (on) rect(left, y + in, wide, h - 2 * in, GRAY_300, RADIUS - 2);
			else if (over > 0) rect(left, y + in, wide, h - 2 * in, alpha(GRAY_100, Math.round(255 * over)), RADIUS - 2);
			Font font = on ? Font.BOLD : h <= p(28) ? Font.SMALL : Font.REGULAR;
			textCentered(font, left, wide, y + h / 2, on ? INK : usable ? mix(DETAIL, INK, over) : GRAY_500, fit(font, all[i], wide - p(6)));
		}
		return clicked;
	}

	/** A small arrow, for something that opens. */
	public void arrow(float x, float middle, int color) {
		float r = p(4);
		list().addTriangleFilled(x - r, middle - r / 2, x + r, middle - r / 2, x, middle + r * 0.6F, color);
	}

	// ---- popups

	/** Opens the popup of this name in the next {@link #beginPopup}, with its upper left corner here. */
	public void open(String id, float x, float y) {
		opens = id;
		opensX = x;
		opensY = y;
	}

	private String at = "";
	private float atX, atY;

	/** True while it is open. Then draw what is in it, from {@link #popupX} and {@link #popupY} on, and call {@link #endPopup}. */
	public boolean beginPopup(String id, float w, float h) {
		if (id.equals(opens)) {
			opens = null;
			ImGui.openPopup(id);
			at = id;
			atX = opensX;
			atY = opensY;
		}
		if (!ImGui.isPopupOpen(id)) return false;
		if (id.equals(at)) {
			// Where there is no room below, it opens upwards.
			float edge = p(8), y = atY + h > height - edge ? Math.max(edge, atY - h) : atY;
			ImGui.setNextWindowPos(Math.clamp(atX, edge, Math.max(edge, width - w - edge)), y);
		}
		ImGui.setNextWindowSize(w, h);
		ImGui.pushStyleVar(ImGuiStyleVar.WindowPadding, 0, 0);
		boolean open = ImGui.beginPopup(id, POPUP);
		ImGui.popStyleVar();
		if (!open) return false;
		popupSeen = true;
		if (closePopup) ImGui.closeCurrentPopup();
		outer.add(list());
		list = ImGui.getWindowDrawList();
		if (ImGui.isWindowAppearing()) popupSince = System.nanoTime();
		popupBefore = fade;
		fade = Math.max(0.2F, since(popupSince));
		return true;
	}

	private long popupSince;
	private float popupBefore = 1;

	public float popupX() {
		return ImGui.getWindowPosX();
	}

	public float popupY() {
		return ImGui.getWindowPosY();
	}

	public void closePopup() {
		ImGui.closeCurrentPopup();
	}

	public void endPopup() {
		fade = popupBefore;
		ImGui.endPopup();
		list = outer.removeLast();
	}

	/** Whether one was open in the last frame. */
	public boolean hasPopup() {
		return wasAnyPopup || opens != null;
	}

	/** The height of a menu with so many lines. */
	public int menuHeight(int lines) {
		return lines * p(CONTROL) + p(12);
	}

	/** Line {@code i} of a menu. It closes the menu when it is used. */
	public boolean item(int i, float w, String label, String hint, boolean on) {
		int each = p(CONTROL);
		float x = popupX() + p(6), y = popupY() + p(6) + i * each;
		boolean used = hit("item" + i, x, y, w - p(12), each) && on;
		if (hovered && on) rect(x, y, w - p(12), each, held ? GRAY_300 : GRAY_200, RADIUS);
		text(Font.REGULAR, x + p(12), y + each / 2F, on ? hovered ? INK : TEXT : GRAY_500, fit(Font.REGULAR, label, w - p(44) - width(Font.SMALL, hint)));
		if (!hint.isEmpty()) textRight(Font.SMALL, x + w - p(24), y + each / 2F, on ? DETAIL : GRAY_500, hint);
		if (used) closePopup();
		return used;
	}

	/** One of many, from a list that opens. Gives the one that was picked, or -1. */
	public int choose(String id, float x, float y, float w, float h, String now, List<String> all) {
		if (hit(id, x, y, w, h)) open(id + "list", x, y + h + p(2));
		int ink = body(id, x, y, w, h, Look.PLAIN, true);
		text(Font.REGULAR, x + p(12), y + h / 2, ink, fit(Font.REGULAR, now, w - p(40)));
		smallSign(Sign.DOWN, x + w - p(16), y + h / 2, DETAIL);
		int picked = -1;
		if (beginPopup(id + "list", w, menuHeight(all.size()))) {
			for (int i = 0; i < all.size(); i++) if (item(i, w, all.get(i), "", true)) picked = i;
			endPopup();
		}
		return picked;
	}

	// ---- texts and numbers that can be changed

	/** Begins to type in the field of this name, with all of it picked. */
	public void type(String id, String text) {
		typing = new Typing(id, about, text);
		// It may be drawn only in the next frame.
		typingSeen = true;
		blink = System.nanoTime();
	}

	public boolean isTyping() {
		return typing != null;
	}

	public boolean isTyping(String id) {
		return typing != null && typing.id.equals(id) && typing.about.equals(about);
	}

	/** Where the letters go: x, y and height, for the window of the input method. Null if nobody types. */
	public float @Nullable [] typingAt() {
		return typing == null ? null : new float[] {typing.x, typing.y, typing.h};
	}

	/** Whether the last {@link #typed} was done, with a new text or without. */
	public boolean isTyped() {
		return typed;
	}

	private boolean typed;

	/**
	 * A field that is being typed in. Gives the text once it is done, with Enter or by a click somewhere else, and only if it is another one than at the beginning: whoever just looks at a
	 * field changes nothing, also if somebody else has changed it in the meantime.
	 */
	public @Nullable String typed(String id, float x, float y, float w, float h, Font font) {
		typed = false;
		Typing now = typing;
		if (now == null || !now.id.equals(id) || !now.about.equals(about)) return null;
		typingSeen = true;
		hit(id + "typed", x, y, w, h);
		if (hovered) pointer = Pointer.TEXT;
		Line line = now.line;
		float pad = p(8), room = w - 2 * pad, mid = y + h / 2;
		String shown = line.shown(), before = line.text().substring(0, line.composing().isEmpty() ? line.caret() : line.from()) + line.composing();
		float caret = width(font, before), all = width(font, shown), left = Math.min(0, Math.max(room - caret - p(2), room - Math.max(all, caret)));
		if (caret + left < 0) left = -caret;
		if (all <= room) left = 0;
		float tx = x + pad + left;
		if (held) {
			int place = 0;
			while (place < line.text().length() && mouseX() - tx > width(font, line.text().substring(0, place + 1)) - p(3)) place++;
			line.go(place, !ImGui.isMouseClicked(0));
			if (ImGui.isMouseDoubleClicked(0)) line.all();
			blink = System.nanoTime();
		}
		rect(x, y, w, h, GRAY_25, RADIUS);
		ring(x, y, w, h, BLUE_800, RADIUS);
		list().pushClipRect(x + p(4), y, x + w - p(4), y + h, true);
		if (line.composing().isEmpty() && line.from() != line.to()) {
			float from = tx + width(font, line.text().substring(0, line.from())), to = tx + width(font, line.text().substring(0, line.to()));
			rect(from, mid - line(font) / 2F, to - from, line(font), alpha(BLUE_800, 150), 0);
		}
		text(font, tx, mid, GRAY_900, shown);
		if (!line.composing().isEmpty()) {
			float from = tx + width(font, line.text().substring(0, line.from()));
			rect(from, mid + line(font) / 2F - p(1), tx + caret - from, Math.max(1, p(1)), GRAY_900, 0);
		}
		if ((System.nanoTime() - blink) / 500_000_000 % 2 == 0) rect(tx + caret, mid - line(font) / 2F, Math.max(1, p(1.5)), line(font), GRAY_900, 0);
		list().popClipRect();
		now.x = tx + caret;
		now.y = y;
		now.h = h;
		boolean elsewhere = ImGui.isMouseClicked(0) && !hovered;
		if (!enter && !elsewhere) return null;
		typing = null;
		typed = true;
		return line.text().strip().equals(now.before.strip()) ? null : line.text();
	}

	/** A field to search with: gives what stands in it, letter by letter. {@code hint} stands there while it is empty. */
	public String search(String id, float x, float y, float w, float h, String text, String hint) {
		if (isTyping(id)) {
			String now = java.util.Objects.requireNonNull(typing).line.shown();
			typed(id, x, y, w, h, Font.REGULAR);
			if (now.isEmpty()) text(Font.REGULAR, x + p(12), y + h / 2, DETAIL, fit(Font.REGULAR, hint, w - p(24)));
			return now;
		}
		if (hit(id, x, y, w, h)) type(id, text);
		if (hovered) pointer = Pointer.TEXT;
		rect(x, y, w, h, GRAY_25, RADIUS);
		frame(x, y, w, h, hovered ? GRAY_500 : GRAY_300, RADIUS);
		text(Font.REGULAR, x + p(12), y + h / 2, text.isEmpty() ? DETAIL : TEXT, fit(Font.REGULAR, text.isEmpty() ? hint : text, w - p(24)));
		return text;
	}

	/** A text that turns into a field when it is clicked. Gives the new text, or null. Nothing at all is not a name. */
	public @Nullable String name(String id, float x, float y, float w, float h, String text) {
		if (isTyping(id)) {
			String typed = typed(id, x, y, w, h, Font.REGULAR);
			return typed == null || typed.isBlank() ? null : typed.strip();
		}
		if (hit(id, x, y, w, h)) type(id, text);
		if (hovered) pointer = Pointer.TEXT;
		rect(x, y, w, h, GRAY_25, RADIUS);
		frame(x, y, w, h, hovered ? GRAY_500 : GRAY_300, RADIUS);
		text(Font.REGULAR, x + p(12), y + h / 2, TEXT, fit(Font.REGULAR, text, w - p(24)));
		return null;
	}

	/**
	 * A number that is dragged sideways or typed after a click. With shift it goes ten times as fast, with alt ten times as slowly. {@code shown} stands there instead of the number, if
	 * several keyframes have several. {@code label} stands inside of the field, or nowhere if it is empty.
	 */
	public @Nullable Change number(String id, float x, float y, float w, float h, String label, Field field, double value, @Nullable String shown) {
		boolean open = field.most() >= 1e9;
		String least = open ? null : field.show(field.least()), most = open ? null : field.show(field.most());
		return number(id, x, y, w, h, label, value, shown != null ? shown : field.show(value), least, most, (from, pixels) -> field.pulled(from, pixels), text -> {
			double raw = field.raw(text, value);
			// The nearest one that is allowed is taken, but not without a word.
			if (!Double.isNaN(raw) && field.isLimited(raw)) refuse(id, least, most, "", x, y + h + p(4));
			return Double.isNaN(raw) ? raw : field.tidy(raw);
		});
	}

	public interface Dragged {
		double to(double from, double pixels);
	}

	public interface Reads {
		/** NaN if it is none. */
		double read(String text);
	}

	/** The same for numbers that are written in another way. */
	public @Nullable Change number(String id, float x, float y, float w, float h, String label, double value, String shown, Dragged dragged, Reads reads) {
		return number(id, x, y, w, h, label, value, shown, null, null, dragged, reads);
	}

	/** {@code least} and {@code most} are what can be typed, as it is written. If somebody types something else, it is said. */
	public @Nullable Change number(String id, float x, float y, float w, float h, String label, double value, String shown, @Nullable String least, @Nullable String most, Dragged dragged, Reads reads) {
		if (isTyping(id)) {
			if (refused != null && refused.id.equals(id)) refused = null;
			String typed = typed(id, x, y, w, h, Font.REGULAR);
			double read = typed == null ? Double.NaN : reads.read(typed);
			if (typed != null && !typed.isBlank() && Double.isNaN(read)) refuse(id, least, most, shown, x, y + h + p(4));
			return Double.isNaN(read) ? null : new Change(read, value, true, Phase.DONE);
		}
		hit(id, x, y, w, h);
		if (hovered || held) pointer = Pointer.SIDEWAYS;
		boolean pulls = pull != null && pull.id.equals(id) && pull.about.equals(about);
		rect(x, y, w, h, GRAY_25, RADIUS);
		boolean wrong = refused != null && refused.id.equals(id) && refused.about.equals(about);
		frame(x, y, w, h, wrong ? YELLOW_1000 : pulls ? BLUE_900 : hovered ? GRAY_500 : GRAY_300, RADIUS);
		float used = label.isEmpty() ? 0 : width(Font.SMALL, label) + p(4);
		if (used > 0) text(Font.SMALL, x + p(8), y + h / 2, DETAIL, label);
		// Half a number would be a wrong one. Rather smaller, and then rather without what comes behind the point.
		float room = w - p(14) - used;
		Font font = width(Font.REGULAR, shown) <= room ? Font.REGULAR : Font.SMALL;
		int point = shown.indexOf('.');
		boolean whole = width(font, shown) <= room;
		String fits = whole || point < 0 ? fit(font, shown, used > 0 ? room : w - p(20)) : fit(font, shown.substring(0, point), room);
		if (!whole) tip(shown);
		if (used > 0) textRight(font, x + w - p(7), y + h / 2, GRAY_800, fits);
		else text(font, x + p(12), y + h / 2, GRAY_800, fits);
		if (ImGui.isItemActivated()) pull = new Pull(id, about, value, mouseX());
		Pull now = pull;
		if (now == null || !now.id.equals(id) || !now.about.equals(about)) return null;
		if (dropsPull) {
			pull = null;
			return new Change(now.from, now.from, false, Phase.DROPPED);
		}
		if (ImGui.isMouseDown(0)) {
			if (!now.moved && Math.abs(mouseX() - now.x) < p(3)) return null;
			// So that nothing jumps when shift is pressed on the way.
			now.pixels += (now.moved ? ImGui.getIO().getMouseDeltaX() : mouseX() - now.x) / scale * (shift ? 10 : alt ? 0.1 : 1);
			now.moved = true;
			return new Change(dragged.to(now.from, now.pixels), now.from, false, Phase.DRAGS);
		}
		pull = null;
		if (!now.moved) {
			type(id, shown);
			return null;
		}
		return new Change(dragged.to(now.from, now.pixels), now.from, false, Phase.DONE);
	}

	private boolean grabs, dropped;

	/** For things that are dragged in their own way, right after {@link #hit}. True while it is held and Escape has not given it up. */
	public boolean grabbed() {
		if (!held) return false;
		grabs = true;
		return !dropped;
	}

	/** Escape has given up what is or was held. */
	public boolean isDropped() {
		return dropped;
	}

	/**
	 * A slider for a part of the numbers. Whoever takes the knob moves it from where it is, whoever presses beside it brings it there, and all until the mouse is let go is one change, as with
	 * {@link #number}. With alt it goes slowly and without steps. A value from outside is kept: the knob is an arrow at that end, until somebody pulls it back in. {@code several}: the values are not the
	 * same, and this is only the first of them.
	 */
	public @Nullable Change slide(String id, float x, float middle, float w, Slide slide, double value, boolean several) {
		float r = p(6), h = p(24), left = x + r, room = Math.max(1, w - 2 * r);
		hit(id, x, middle - h / 2, w, h);
		boolean over = hovered || held;
		if (over) pointer = Pointer.HAND;
		Pull now = pull != null && pull.id.equals(id) && pull.about.equals(about) ? pull : null;
		double place = slide.place(value);
		int side = slide.side(value);
		float knob = left + (float) place * room, rest = left + (Double.isNaN(slide.rest()) ? 0 : (float) slide.place(slide.rest()) * room);
		rect(x, middle - p(1.5), w, p(3), GRAY_300, 1.5);
		rect(Math.min(rest, knob), middle - p(1.5), Math.abs(knob - rest), p(3), GRAY_600, 1.5);
		if (!Double.isNaN(slide.rest())) rect(rest - p(1) / 2F, middle - p(6), p(1), p(12), GRAY_500, 0);
		int color = now != null ? BLUE_900 : over ? GRAY_900 : GRAY_700;
		if (side != 0) list().addTriangleFilled(knob - side * r, middle - r, knob - side * r, middle + r, knob + side * r, middle, seen(color));
		else if (several) list().addCircle(knob, middle, r - p(1), seen(color), 0, p(2));
		else list().addCircleFilled(knob, middle, r, seen(color));
		if (ImGui.isItemActivated()) {
			pull = now = new Pull(id, about, value, mouseX());
			now.jumped = Math.abs(mouseX() - knob) > r + p(2);
			now.place = now.jumped ? (mouseX() - left) / room : place;
		}
		if (now == null) return null;
		if (dropsPull) {
			pull = null;
			return new Change(now.from, now.from, false, Phase.DROPPED);
		}
		boolean down = ImGui.isMouseDown(0);
		if (down && (now.moved || Math.abs(mouseX() - now.x) >= p(3))) {
			now.pixels += (now.moved ? ImGui.getIO().getMouseDeltaX() : mouseX() - now.x) * (alt ? 0.1 : 1);
			now.moved = true;
		}
		if (!down) pull = null;
		if (!now.moved && !now.jumped) return null;
		return new Change(slid(slide, now, room), now.from, false, down ? Phase.DRAGS : Phase.DONE);
	}

	private double slid(Slide slide, Pull now, float room) {
		double place = now.place + now.pixels / room;
		int side = slide.side(now.from);
		// Pushed further out, or not at all, it stays what it was.
		if (side < 0 && place <= 0 || side > 0 && place >= 1) return now.from;
		if (!alt && !Double.isNaN(slide.rest()) && Math.abs(place - slide.place(slide.rest())) * room < p(4)) return slide.rest();
		return slide.at(place, alt);
	}

	/** From 0 to 1. NaN if it was not touched. */
	public double slider(String id, float x, float middle, float w, double value) {
		float h = p(16), r = p(6);
		hit(id, x, middle - h / 2, w, h);
		float knob = x + r + (float) value * (w - 2 * r);
		rect(x, middle - p(1.5), w, p(3), GRAY_300, 1.5);
		list().addCircleFilled(knob, middle, r, held || hovered ? GRAY_900 : GRAY_700);
		return held ? Math.clamp((mouseX() - x - r) / (w - 2 * r), 0, 1) : Double.NaN;
	}

	// ---- keys, from the screen

	/** Escape: gives up what is typed or dragged, or closes a popup. False if there was nothing of that. */
	public boolean escape() {
		if (typing != null) {
			typing = null;
			return true;
		}
		if (pull != null && (pull.moved || pull.jumped)) {
			dropsPull = true;
			return true;
		}
		if (grabs) {
			dropped = true;
			return true;
		}
		if (hasPopup()) {
			opens = null;
			closePopup = true;
			return true;
		}
		return false;
	}

	/** For the letter that is being put together. */
	public void compose(String letters) {
		if (typing != null) typing.line.compose(letters);
		blink = System.nanoTime();
	}

	public void type(int letter) {
		if (typing != null) typing.line.type(Character.toString(letter));
		blink = System.nanoTime();
	}

	/** The text that is being typed, for the keys that move in it. Null if nobody types. */
	public @Nullable Line line() {
		blink = System.nanoTime();
		return typing == null ? null : typing.line;
	}

	public void enter() {
		enter = true;
	}
}
