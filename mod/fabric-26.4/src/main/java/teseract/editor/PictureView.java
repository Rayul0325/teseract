package teseract.editor;

import static teseract.editor.Say.say;
import static teseract.editor.ui.Theme.*;

import com.mojang.blaze3d.platform.InputConstants;
import imgui.ImDrawList;
import imgui.ImGui;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import teseract.editor.model.Desk;
import teseract.editor.model.Flow;
import teseract.editor.model.Keys;
import teseract.editor.model.Kind;
import teseract.editor.model.Lens;
import teseract.editor.model.Picks;
import teseract.editor.model.Scene;
import teseract.editor.model.Scene.Key;
import teseract.editor.model.Scene.Track;
import teseract.editor.model.Value;
import teseract.editor.ui.Picture;
import teseract.editor.ui.Ui;
import teseract.editor.ui.Ui.Font;
import teseract.editor.ui.Ui.Pointer;
import teseract.link.Cameras;
import teseract.link.CoreError;
import teseract.replay.Flight;
import teseract.replay.Replays;
import teseract.replay.Viewer;

/** The picture of the game, whole and never covered, and flying in it while a mouse button is held. */
final class PictureView {
	private static final double FARTHEST = 256;

	private final Minecraft game = Minecraft.getInstance();
	private boolean flying;
	private double pressX, pressY;
	private long speedShown;
	private Layout.Box box = new Layout.Box(0, 0, 1, 1);

	boolean isFlying() {
		return flying;
	}

	/** Where the picture is on the screen, for tests. */
	Layout.Box box() {
		return box;
	}

	void draw(Ui ui, Studio studio, Layout.Box in, Picture picture, boolean compact) {
		ui.panel("picture", in.x(), in.y(), in.w(), in.h(), GRAY_25);
		box = Layout.fit(in, studio.aspect(), ui.p(compact ? 0 : 8));
		CoreError none = studio.noPicture();
		if (none != null) {
			float w = Math.min(ui.p(460), in.w() - ui.p(40)), x = in.x() + (in.w() - w) / 2F, y = in.y() + in.h() / 2F - ui.p(50);
			ui.frame(box.x(), box.y(), box.w(), box.h(), GRAY_200, 0);
			y = ui.paragraph(Font.BOLD, x, y, w, INK, none.message());
			y = ui.paragraph(Font.REGULAR, x, y + ui.p(6), w, DETAIL, none.hint());
			y = ui.paragraph(Font.SMALL, x, y + ui.p(10), w, DETAIL, say("no_picture.rest"));
			if (Editor.runsOn()) ui.paragraph(Font.SMALL, x, y + ui.p(4), w, YELLOW_1100, say("world.runs"));
		} else if (picture.isThere()) {
			ui.picture(picture, box.x(), box.y(), box.w(), box.h(), 0);
			over(ui, studio);
			mouse(ui, studio);
		}
		ui.endPanel();
	}

	// ---- lines over the picture

	private void over(Ui ui, Studio studio) {
		ImDrawList d = ui.list();
		d.pushClipRect(box.x(), box.y(), box.right(), box.bottom(), true);
		Guides.over(ui, box);
		if (studio.view() != Studio.View.FREE || !Guides.showsPath()) {
			marks.clear();
			grips.clear();
		}
		if (studio.view() == Studio.View.FREE && game.level != null && Guides.showsPath()) path(ui, studio, Eye.of(game.gameRenderer.mainCamera(), studio.aspect(), box));
		if (System.nanoTime() - speedShown < 1_200_000_000L && studio.replay() != null) {
			String text = leansShown ? say("flight.lean", teseract.editor.model.Times.number(studio.lean(), 0)) : say("flight.speed", teseract.editor.model.Times.number(studio.replay().viewer().flight().speed(), 1));
			float w = ui.width(Font.SMALL, text) + ui.p(16);
			ui.rect(box.x() + (box.w() - w) / 2F, box.bottom() - ui.p(36), w, ui.p(24), alpha(GRAY_25, 190), RADIUS);
			ui.textCentered(Font.SMALL, box.x(), box.w(), box.bottom() - ui.p(24), TEXT, text);
		}
		d.popClipRect();
	}

	/** So many dots lie on the way at most. */
	private static final int DOTS = 300;

	/**
	 * The way of the scene's camera, for somebody who looks at it from outside. The dots on it lie equal times apart, as in programs for animation: far apart it is fast, close together slow. At the playhead stands how fast
	 * in numbers. The keyframes on it can be picked, and a picked one can be carried.
	 */
	private void path(Ui ui, Studio studio, Eye eye) {
		marks.clear();
		grips.clear();
		Flow flow = studio.flow();
		Scene scene = studio.scene();
		if (flow == null || scene == null || flow.count() < 2 || Double.isNaN(scene.firstKey())) return;
		// Whoever looks at other rows alone does not see the camera move, so no way is drawn either.
		if (studio.rows().isAlone() && scene.tracks().stream().noneMatch(one -> studio.rows().isSeen(one) && one.kind().placesCamera())) return;
		ImDrawList d = ui.list();
		double begins = scene.begins(), ends = Math.max(scene.ends(), begins);
		int from = flow.index(begins), to = flow.index(ends), step = Math.max(1, (to - from) / 400);
		for (int i = from + step; i <= to; i += step) {
			float[] line = flow.joins(i - step, i) ? eye.line(flow.place(i - step), flow.place(i)) : null;
			if (line != null) d.addLine(line[0], line[1], line[2], line[3], alpha(WHITE, 90), ui.p(1.5));
		}
		double beat = flow.beat(begins, ends, DOTS);
		for (int i = 0; begins + i * beat <= ends + 1e-9; i++) {
			double[] place = flow.place(begins + i * beat);
			float[] at = eye.see(place[0], place[1], place[2]);
			if (at == null) continue;
			d.addCircleFilled(at[0], at[1], ui.p(3), alpha(GRAY_25, 120));
			d.addCircleFilled(at[0], at[1], ui.p(2), WHITE);
		}
		cameras(ui, studio, scene, flow, eye);
		double t = studio.clock().time();
		playhead(ui, studio, scene, eye, t);
		double[] place = flow.place(t);
		float[] now = eye.see(place[0], place[1], place[2]);
		if (now == null) return;
		d.addCircle(now[0], now[1], ui.p(8), WHITE, 0, ui.p(1.5));
		if (t < begins || t > ends || ends - begins < 1e-6) return;
		// Above it, because the way goes on beside it. But never over a keyframe that somebody works with, nor over what surrounds it.
		String fast = say("path.speed", teseract.editor.model.Times.number(flow.speed(t), 1));
		float half = (ui.width(Font.SMALL, fast) + ui.p(12)) / 2;
		float[] own = grips.key() == null ? null : where(grips.key());
		if (own != null && Math.abs(own[0] - now[0]) < half + ui.p(50) && Math.abs(own[1] - now[1]) < ui.p(90)) return;
		// Nor over what is said about the camera under the mouse.
		if (told != null && Math.abs(told[0] - now[0]) < half + ui.p(80) && Math.abs(told[1] - now[1]) < ui.p(50)) return;
		label(ui, now[0] - half, now[1] - ui.p(26), fast);
	}

	/** A keyframe that is drawn: how near it is, and whether somebody means it now. */
	private record Shown(Track track, Key key, double ahead, boolean picked, boolean over) {
		boolean meant() {
			return picked || over;
		}
	}

	/** So many keyframes are whole cameras at most: first those that somebody means, then the nearest. The others are marks alone. */
	private static final int WHOLE = 40;
	/** The length of their edges in blocks, and between how many pixels that is kept on the screen. For the keyframes, and for the camera at the playhead. */
	private static final double[] SMALL = {0.9, 20, 60}, LARGE = {1.4, 34, 96};
	/** Nearer than this to the eye a camera would only be a few lines across the picture. */
	private static final double TOO_NEAR = 0.6;
	/** The camera of the scene at the playhead. White, blue and orange mean something else already. */
	private static final int NOW = rgb(0x4CD89B);

	private void cameras(Ui ui, Studio studio, Scene scene, Flow flow, Eye eye) {
		lenses.look(studio, scene);
		List<Shown> all = new ArrayList<>();
		for (Track track : scene.tracks()) {
			if (track.kind() != Kind.CAMERA || !studio.rows().isSeen(track)) continue;
			for (Key key : track.keys()) all.add(new Shown(track, key, eye.ahead(key.value().get(0), key.value().get(1), key.value().get(2)), studio.picks().has(key.id()), key.id().equals(overKey)));
		}
		all.sort(java.util.Comparator.comparing((Shown one) -> !one.meant()).thenComparingDouble(one -> one.ahead < 0 ? Double.MAX_VALUE : one.ahead));
		// A camera that is so small that it had to be drawn larger than it is says nothing new beside many others.
		boolean many = all.size() > WHOLE;
		Crowd whole = new Crowd(ui.p(34), ui.p(110)), small = new Crowd(ui.p(11), ui.p(12));
		int drawn = 0;
		for (Shown one : all) {
			if (drawn >= WHOLE) break;
			if (many && !one.meant() && (eye.pixels(one.ahead) * SMALL[0] < ui.p(SMALL[1]) || !whole.takes(eye, one))) continue;
			drawn++;
			Value at = one.key.value();
			// Where a camera is and looks is its own. How it leans and how wide it sees come from other rows.
			Lens then = lenses.at(flow, one.key.t());
			if (then != null) lens(ui, eye, new Lens(at.get(0), at.get(1), at.get(2), at.get(3), at.get(4), then.roll(), then.fov()), studio.aspect(), SMALL, one.picked ? BLUE_900 : one.over ? WHITE : alpha(WHITE, 170));
		}
		grips.draw(ui, studio, scene, eye);
		// Of many that lie on each other only one is drawn and can be taken. From nearer by there are more.
		// Those of a locked row come last: they cannot be taken, and must not lie over one that can.
		List<Shown> marked = !many ? all : all.stream().sorted(java.util.Comparator.comparing(one -> studio.rows().isLocked(one.track.id()))).filter(one -> small.takes(eye, one) || one.meant()).toList();
		// What somebody means lies on top.
		for (Shown one : marked.reversed()) {
			float[] at = eye.see(one.key.value().get(0), one.key.value().get(1), one.key.value().get(2));
			if (at == null) continue;
			Shapes.key(ui.list(), one.key.way(), at[0], at[1], ui.p(one.over ? 7 : one.picked ? 6 : many ? 4 : 5), one.picked ? BLUE_900 : WHITE, one.picked && one.over ? WHITE : GRAY_50);
			if (!studio.rows().isLocked(one.track.id())) marks.add(new Mark(one.key.id(), at[0], at[1]));
		}
		numbers(ui, all, flow, holds());
		lenses.send(studio, scene);
	}

	/** What is known about the camera under the mouse only by its shape: how wide it sees, and how it leans. */
	private void numbers(Ui ui, List<Shown> all, Flow flow, boolean held) {
		told = null;
		if (held) return;
		for (Shown one : all) {
			float[] at = one.over ? where(one.key.id()) : null;
			Lens then = at == null ? null : lenses.at(flow, one.key.t());
			// Rather no number than that of another moment.
			if (then == null || !lenses.isExact(flow, one.key.t())) continue;
			String text = say("path.camera", teseract.editor.model.Times.number(then.fov(), 0), teseract.editor.model.Times.number(Math.IEEEremainder(then.roll(), 360), 0));
			label(ui, at[0] - (ui.width(Font.SMALL, text) + ui.p(12)) / 2, at[1] - ui.p(42), text);
			told = at;
		}
	}

	/** Where the camera is about which something is said now. */
	private float @Nullable [] told;

	private final Lenses lenses = new Lenses();
	private @Nullable Vec3 poiNow;
	private float @Nullable [] poiSeen;

	/** The POI of the last frame, in the world and on the screen. For tests, as the next one. */
	@Nullable Vec3 poiNow() {
		return poiNow;
	}

	float @Nullable [] poiSeen() {
		return poiSeen;
	}

	double pixels(Studio studio, UUID id) {
		Value at = java.util.Objects.requireNonNull(java.util.Objects.requireNonNull(java.util.Objects.requireNonNull(studio.scene()).trackOf(id)).key(id)).value();
		Eye eye = Eye.of(game.gameRenderer.mainCamera(), studio.aspect(), box);
		return eye.pixels(eye.ahead(at.get(0), at.get(1), at.get(2)));
	}

	/** The camera of a keyframe as it is drawn, or null. For tests. */
	@Nullable Lens lens(Studio studio, double t) {
		return studio.flow() == null ? null : lenses.at(studio.flow(), t);
	}

	/** Places on the screen that keep a distance from each other. Asking takes the same time however many there are. */
	private final class Crowd {
		private final float near, beyond;
		private final java.util.Map<Long, float[]> cells = new java.util.HashMap<>();

		/** Whatever lies more than {@code beyond} outside of the picture is never one of them. */
		Crowd(float near, float beyond) {
			this.near = near;
			this.beyond = beyond;
		}

		/** Whether there is room for this keyframe. If so it is one of them from now on. */
		boolean takes(Eye eye, Shown one) {
			float[] at = eye.see(one.key.value().get(0), one.key.value().get(1), one.key.value().get(2));
			if (at == null || at[0] < box.x() - beyond || at[0] > box.right() + beyond || at[1] < box.y() - beyond || at[1] > box.bottom() + beyond) return false;
			// Two in one cell would be too near to each other, so there is one in each at most.
			double size = near / Math.sqrt(2);
			int cx = (int) Math.floor(at[0] / size), cy = (int) Math.floor(at[1] / size);
			for (int x = cx - 2; x <= cx + 2; x++) for (int y = cy - 2; y <= cy + 2; y++) {
				float[] other = cells.get(cell(x, y));
				if (other != null && Math.hypot(other[0] - at[0], other[1] - at[1]) < near) return false;
			}
			cells.put(cell(cx, cy), at);
			return true;
		}

		private static long cell(int x, int y) {
			return (long) x << 32 | y & 0xFFFFFFFFL;
		}
	}

	private static void lens(Ui ui, Eye eye, Lens lens, double aspect, double[] size, int color) {
		double[] at = {lens.x(), lens.y(), lens.z()};
		if (eye.at().distanceTo(new Vec3(at[0], at[1], at[2])) < TOO_NEAR) return;
		double pixels = eye.pixels(Math.max(TOO_NEAR, eye.ahead(at[0], at[1], at[2]))), length = Math.clamp(size[0] * pixels, ui.p(size[1]), ui.p(size[2])) / pixels;
		double[][] to = lens.corners(aspect, length);
		ImDrawList d = ui.list();
		// The far side is a pane, as if the camera were a solid thing. Whoever stands behind it sees the four edges that come from the lens, before the pane. Whoever is looked at sees the pane before them.
		boolean faces = lens.faces(to, eye.at().x, eye.at().y, eye.at().z);
		if (faces) cone(d, ui, eye, at, to, color);
		float[][] pane = new float[4][];
		boolean whole = true;
		for (int i = 0; i < 4; i++) whole &= (pane[i] = eye.see(to[i][0], to[i][1], to[i][2])) != null;
		if (whole) {
			if (faces) quad(d, pane, alpha(GRAY_25, 150));
			quad(d, pane, faded(color, faces ? 0.35 : 0.16));
		}
		for (int pass = 0; pass < 2; pass++) {
			int ink = pass == 0 ? alpha(GRAY_25, 110) : color;
			float thick = ui.p(pass == 0 ? 3 : 1.5);
			for (int i = 0; i < 4; i++) edge(d, eye, to[i], to[(i + 1) % 4], ink, thick);
			for (int i = 4; i < 7; i++) edge(d, eye, to[i], to[i == 6 ? 4 : i + 1], ink, thick);
		}
		if (!faces) cone(d, ui, eye, at, to, color);
	}

	/** The edges from the lens to the far side. A dark line lies below each, or nobody would see them before the sky. */
	private static void cone(ImDrawList d, Ui ui, Eye eye, double[] at, double[][] to, int color) {
		for (int i = 0; i < 4; i++) edge(d, eye, at, to[i], alpha(GRAY_25, 110), ui.p(3));
		for (int i = 0; i < 4; i++) edge(d, eye, at, to[i], color, ui.p(1.5));
	}

	private static void quad(ImDrawList d, float[][] at, int color) {
		d.addQuadFilled(at[0][0], at[0][1], at[1][0], at[1][1], at[2][0], at[2][1], at[3][0], at[3][1], color);
	}

	/** The same color, but only so much of it. */
	private static int faded(int color, double part) {
		return color & 0xFFFFFF | (int) ((color >>> 24) * part) << 24;
	}

	private static void edge(ImDrawList d, Eye eye, double[] a, double[] b, int color, float thick) {
		float[] line = eye.line(a, b);
		if (line != null) d.addLine(line[0], line[1], line[2], line[3], color, thick);
	}

	/** The camera of the scene as it is now, and what it follows or circles. It goes along while the scene plays. */
	private void playhead(Ui ui, Studio studio, Scene scene, Eye eye, double t) {
		Cameras.Camera now = studio.camera();
		if (now == null) return;
		Track ride = ride(studio, scene, t);
		Vec3 poi = ride == null ? null : poi(ride);
		poiNow = poi;
		poiSeen = null;
		if (poi != null) {
			double[] to = {poi.x, poi.y, poi.z};
			edge(ui.list(), eye, new double[] {now.x(), now.y(), now.z()}, to, alpha(NOW, 170), ui.p(1.5));
			float[] at = poiSeen = eye.see(to[0], to[1], to[2]);
			if (at != null) {
				ui.list().addCircle(at[0], at[1], ui.p(6), NOW, 0, ui.p(1.5));
				ui.list().addCircleFilled(at[0], at[1], ui.p(2), NOW);
				label(ui, at[0] + ui.p(12), at[1], say("path.poi"));
			}
		}
		lens(ui, eye, new Lens(now.x(), now.y(), now.z(), now.yaw(), now.pitch(), now.roll(), now.fov()), studio.aspect(), LARGE, NOW);
	}

	/** The row that takes the camera along with somebody, or around something, at this moment. */
	private static @Nullable Track ride(Studio studio, Scene scene, double t) {
		for (Track one : scene.tracks()) if (one.enabled() && one.kind().hasTarget() && studio.rows().isSeen(one) && one.keys().size() > 1 && one.keys().getFirst().t() <= t && t <= one.keys().getLast().t()) return one;
		return null;
	}

	/** Where that is in the world now. Null if whoever it is about is not there. */
	private @Nullable Vec3 poi(Track ride) {
		var settings = ride.settings();
		if (settings.get("center") instanceof com.google.gson.JsonArray center) return new Vec3(center.get(0).getAsDouble(), center.get(1).getAsDouble(), center.get(2).getAsDouble());
		if (game.level == null || !(settings.get("target_uuid") instanceof com.google.gson.JsonPrimitive who)) return null;
		String anchor = settings.get("anchor") instanceof com.google.gson.JsonPrimitive at ? at.getAsString() : "body";
		for (Entity one : game.level.entitiesForRendering()) {
			if (!one.getUUID().toString().equals(who.getAsString())) continue;
			double up = anchor.equals("root") ? 0 : anchor.equals("head") ? one.getEyeHeight() : one.getBbHeight() / 2;
			return one.getPosition(game.getDeltaTracker().getGameTimeDeltaPartialTick(true)).add(0, up, 0);
		}
		return null;
	}

	static void label(Ui ui, float x, float middle, String text) {
		float w = ui.width(Font.SMALL, text) + ui.p(12);
		ui.rect(x, middle - ui.p(10), w, ui.p(20), alpha(GRAY_25, 190), 4);
		ui.text(Font.SMALL, x + ui.p(6), middle, TEXT, text);
	}

	/** A keyframe of the camera, where it is on the screen. */
	private final Grips grips = new Grips();

	/** Where a grip of the picked keyframe is in the picture, or null. For tests. */
	float @Nullable [] grip(String name) {
		return grips.where(name);
	}

	private record Mark(UUID key, float x, float y) {}

	/** Those of the last frame. */
	private final List<Mark> marks = new ArrayList<>();
	private @Nullable UUID overKey;

	/** Where a keyframe is in the picture, or null. For tests. */
	float @Nullable [] where(UUID key) {
		for (Mark one : marks) if (one.key.equals(key)) return new float[] {one.x, one.y};
		return null;
	}

	/** How far the mouse is from the keyframe under it, or without end if there is none. */
	private double keyDistance(Ui ui) {
		UUID key = keyAt(ui, ui.mouseX(), ui.mouseY());
		float[] at = key == null ? null : where(key);
		return at == null ? Double.POSITIVE_INFINITY : Math.hypot(at[0] - ui.mouseX(), at[1] - ui.mouseY());
	}

	private @Nullable UUID keyAt(Ui ui, float x, float y) {
		double least = ui.p(11);
		UUID best = null;
		for (Mark one : marks) {
			double far = Math.hypot(one.x - x, one.y - y);
			if (far <= least) {
				least = far;
				best = one.key;
			}
		}
		return best;
	}

	/**
	 * A keyframe that the mouse holds. {@code picked}: it was picked before. Only then it can be carried; otherwise whoever pulls looks around, as everywhere else in the picture. So nobody sends a camera off who only
	 * wanted to turn. {@code place} is where it was, {@code dx} and {@code dy} how far beside it the mouse has taken it.
	 */
	private record Held(UUID key, boolean picked, Vec3 place, float x, float y, float dx, float dy) {}

	private @Nullable Held held;
	private boolean carries;
	private List<Desk.Put> last = List.of();

	/** Escape. False if nothing was held. */
	boolean escape(Studio studio) {
		if (!holds()) return false;
		let(studio);
		return true;
	}

	/** Whether the mouse holds a keyframe in the picture. */
	boolean holds() {
		return held != null || grips.holds();
	}

	/** A key while the mouse holds a keyframe. As long as it is not carried, a key that flies says that somebody only happened to press on it. No other key does anything: the camera must not change under what is carried. */
	void keyWhileHeld(net.minecraft.client.input.KeyEvent event, Keys.@Nullable Action action) {
		Held now = held;
		if (now == null || carries || action != Keys.Action.LEAN_LEFT && action != Keys.Action.LEAN_RIGHT && (action != null || !moves(event))) return;
		held = null;
		begin(now.x, now.y);
	}

	private void let(Studio studio) {
		held = null;
		carries = false;
		last = List.of();
		grips.let(studio);
	}

	private void hold(Studio studio, UUID id, float x, float y) {
		Scene scene = studio.scene();
		Track track = scene == null ? null : scene.trackOf(id);
		Key key = track == null ? null : track.key(id);
		float[] at = where(id);
		if (key == null || at == null) return;
		held = new Held(id, studio.picks().has(id), new Vec3(key.value().get(0), key.value().get(1), key.value().get(2)), x, y, at[0] - x, at[1] - y);
	}

	/** What the mouse does with the keyframe that it holds: a click picks it, a pull carries it and all other picked ones along. They stay as far from this camera as they were, and look where they looked. */
	private void carry(Ui ui, Studio studio, Held now) {
		boolean holds = ImGui.isMouseDown(0);
		float mx = ui.mouseX(), my = ui.mouseY();
		if (studio.view() != Studio.View.FREE) {
			// The place comes from the camera on the screen, and that is another one now.
			let(studio);
			return;
		}
		if (!carries && Math.hypot(mx - now.x, my - now.y) >= ui.p(4)) {
			if (!now.picked) {
				held = null;
				begin(now.x, now.y);
				return;
			}
			carries = true;
		}
		Desk desk = studio.desk();
		if (!carries || desk == null) {
			if (holds) return;
			if (ui.shift) studio.picks().toggle(now.key);
			else studio.picks().only(List.of(now.key));
			held = null;
			return;
		}
		ui.pointer(Pointer.HAND);
		desk.drag(null);
		Scene scene = desk.scene();
		if (scene == null || scene.trackOf(now.key) == null) {
			let(studio);
			return;
		}
		Vec3 to = Eye.of(game.gameRenderer.mainCamera(), studio.aspect(), box).beside(mx + now.dx, my + now.dy, now.place);
		if (to != null) last = moved(studio, scene, to.subtract(now.place));
		List<Desk.Put> all = last;
		if (!holds) {
			let(studio);
			if (!all.isEmpty()) desk.put(all).exceptionally(_ -> List.of());
			return;
		}
		desk.hold(all);
		if (to != null) label(ui, mx + ui.p(16), my - ui.p(16), say("path.moved", teseract.editor.model.Times.number(to.distanceTo(now.place), 1)));
	}

	static List<Desk.Put> moved(Studio studio, Scene scene, Vec3 by) {
		List<Desk.Put> all = new ArrayList<>();
		for (Picks.Picked one : studio.picks().in(scene)) {
			if (one.track().kind() != Kind.CAMERA || !studio.rows().isSeen(one.track()) || studio.rows().isLocked(one.track().id())) continue;
			Value value = one.key().value();
			double[] step = {by.x, by.y, by.z};
			for (int i = 0; i < 3; i++) if (step[i] != 0) value = value.with(i, Kind.CAMERA.fields.get(i).tidy(value.get(i) + step[i]));
			all.add(Desk.Put.change(one.track(), one.key().with(value)));
		}
		return all;
	}

	// ---- the mouse

	private void mouse(Ui ui, Studio studio) {
		Consumer<Studio.Target> picking = studio.picking();
		ui.hit("game", box.x(), box.y(), box.w(), box.h());
		if (picking != null) {
			Entity over = ui.hovered ? under(studio, ui.mouseX(), ui.mouseY()) : null;
			ui.pointer(Pointer.CROSS);
			if (over != null) outline(ui, studio, over);
			if (ImGui.isItemActivated() && over != null) studio.picked(new Studio.Target(over.getUUID(), name(over), over.position().distanceTo(game.gameRenderer.mainCamera().position())));
			return;
		}
		boolean right = ui.hovered && ImGui.isMouseClicked(1), left = ImGui.isItemActivated();
		if (held != null) {
			carry(ui, studio, held);
			return;
		}
		if (grips.holds()) {
			grips.pull(ui, studio, Eye.of(game.gameRenderer.mainCamera(), studio.aspect(), box));
			return;
		}
		boolean hides = studio.isHiding();
		boolean takes = ui.hovered && !flying && !hides && studio.view() == Studio.View.FREE;
		if (!takes) grips.leave();
		else if (grips.overHandle(ui, keyDistance(ui)) || keyAt(ui, ui.mouseX(), ui.mouseY()) == null && grips.overArrow(ui, grips.key() == null ? null : where(grips.key()))) {
			overKey = null;
			ui.pointer(Pointer.HAND);
			if (left) grips.press(ui, Eye.of(game.gameRenderer.mainCamera(), studio.aspect(), box));
			if (left) return;
		}
		overKey = takes && !grips.isOver() ? keyAt(ui, ui.mouseX(), ui.mouseY()) : null;
		if (overKey != null) {
			ui.pointer(Pointer.HAND);
			boolean picked = studio.picks().has(overKey);
			ui.tip(say(picked ? "path.key.picked.tip" : "path.key.tip") + (picked && grips.isStraight(overKey) ? "\n" + say("path.key.straight") : ""));
			if (left) {
				hold(studio, overKey, ui.mouseX(), ui.mouseY());
				return;
			}
		}
		if (hides && !flying) {
			// The left button picks what to hide, and the right one still looks around.
			hide(ui, studio, left);
			left = false;
		}
		if ((left || right) && !flying) begin(ui.mouseX(), ui.mouseY());
		if (flying && !ImGui.isMouseDown(0) && !ImGui.isMouseDown(1)) end();
	}

	private void hide(Ui ui, Studio studio, boolean clicked) {
		if (!ui.hovered) return;
		ui.pointer(Pointer.CROSS);
		Eye eye = Eye.of(game.gameRenderer.mainCamera(), studio.aspect(), box);
		Entity who = under(studio, ui.mouseX(), ui.mouseY());
		double far = who == null ? 0 : body(who, game.getDeltaTracker().getGameTimeDeltaPartialTick(true)).inflate(0.1).clip(eye.at(), eye.at().add(eye.through(ui.mouseX(), ui.mouseY()).scale(FARTHEST))).map(at -> at.distanceTo(eye.at())).orElse(0.0);
		HidePick.Found found = HidePick.under(eye, ui.mouseX(), ui.mouseY(), FARTHEST, who, far);
		if (found == null) return;
		if (found.who() != null) outline(ui, studio, found.who());
		else outline(ui, studio, HidePick.box(found), HidePick.name(found));
		if (clicked) HidePick.ask(ui, found);
	}

	private int flights;

	/** How often somebody has really moved the camera. */
	int flights() {
		return flights;
	}

	private boolean moved;

	private void moves(Studio studio) {
		if (!moved) flights++;
		// Whoever flies has understood how. What this view is good for matters more now.
		if (!moved && studio.note() != null && studio.note().text().equals(say("flight.how"))) studio.forgetNote();
		moved = true;
		studio.seeFree();
	}

	private void begin(double x, double y) {
		moved = false;
		flying = true;
		var window = game.getWindow();
		pressX = x * window.getScreenWidth() / window.getWidth();
		pressY = y * window.getScreenHeight() / window.getHeight();
		org.lwjgl.sdl.SDLMouse.SDL_SetWindowRelativeMouseMode(window.handle(), true);
	}

	/** Lets go of the mouse, also when the screen goes away. */
	void end() {
		if (!flying) return;
		flying = false;
		// The pointer is back where it was taken.
		InputConstants.releaseMouse(game.getWindow(), pressX, pressY);
	}

	/** The mouse was moved while a button is held. The camera only becomes a free one when somebody really moves it. */
	void turn(Studio studio, double right, double down) {
		if (studio.replay() == null || right == 0 && down == 0) return;
		moves(studio);
		Options options = game.options;
		// The same feeling as in the game.
		double usual = options.sensitivity().get() * 0.6 + 0.2, by = usual * usual * usual * 8 * 0.15;
		studio.replay().viewer().flight().turn(right * by * (options.invertMouseX().get() ? -1 : 1), down * by * (options.invertMouseY().get() ? -1 : 1));
	}

	/** Before every frame. {@code seconds} have passed since the last one. */
	void fly(Studio studio, double seconds) {
		studio.flies(flying);
		if (!flying || studio.replay() == null) return;
		if (!game.isWindowActive() && !Boolean.getBoolean("teseract.test.windowless")) {
			end();
			return;
		}
		Options keys = game.options;
		double forward = axis(keys.keyUp, keys.keyDown), left = axis(keys.keyLeft, keys.keyRight), up = axis(keys.keyJump, keys.keyShift);
		lean(studio, seconds);
		if (forward == 0 && left == 0 && up == 0) return;
		moves(studio);
		studio.replay().viewer().flight().fly(forward, left, up, Math.min(seconds, 0.1));
	}

	/** Whether the mouse is on the picture. */
	boolean isOver(Ui ui) {
		return box.has(ui.mouseX(), ui.mouseY());
	}

	/** Whether this key does something to the flight itself, as it is set in the game or here. Then it does nothing else while somebody flies. */
	boolean flies(int key) {
		Options keys = game.options;
		for (KeyMapping one : new KeyMapping[] {keys.keyUp, keys.keyDown, keys.keyLeft, keys.keyRight, keys.keyJump, keys.keyShift, keys.keySprint}) {
			InputConstants.Key bound = KeyMappingHelper.getBoundKeyOf(one);
			if (bound.getType() == InputConstants.Type.KEYBOARD && bound != InputConstants.UNKNOWN && bound.getValue() == key) return true;
		}
		return Editor.keys().of(Keys.Action.LEAN_LEFT).getFirst().key() == key || Editor.keys().of(Keys.Action.LEAN_RIGHT).getFirst().key() == key;
	}

	/** Whether this key moves the camera while somebody flies. */
	boolean moves(net.minecraft.client.input.KeyEvent event) {
		// With one of these held it is meant for something else, such as saving.
		if (UiScreen.command(event) || UiScreen.alt()) return false;
		Options keys = game.options;
		for (KeyMapping one : new KeyMapping[] {keys.keyUp, keys.keyDown, keys.keyLeft, keys.keyRight}) if (one.matches(event)) return true;
		return false;
	}

	/** While a screen is open the game does not look after its keys. */
	private static double axis(KeyMapping more, KeyMapping less) {
		boolean a = isDown(more), b = isDown(less);
		return a == b ? 0 : a ? 1 : -1;
	}

	private static boolean isDown(KeyMapping key) {
		InputConstants.Key bound = KeyMappingHelper.getBoundKeyOf(key);
		return bound.getType() == InputConstants.Type.KEYBOARD && bound != InputConstants.UNKNOWN && InputConstants.isKeyDown(bound.getValue());
	}

	void wheel(Studio studio, double steps) {
		if (studio.replay() == null) return;
		Flight flight = studio.replay().viewer().flight();
		flight.faster(steps);
		speedShown = System.nanoTime();
		leansShown = false;
	}

	/** Degrees in a second, and so long it rests when it comes upright. */
	private static final double LEANS = 35;
	private static final long RESTS = 300_000_000L;
	private boolean leansShown;
	private long uprightAt;

	/** Two keys lean the camera to its sides. On its way it stops for a moment where it is upright, so that one finds back. */
	private void lean(Studio studio, double seconds) {
		boolean toLeft = isDown(Keys.Action.LEAN_LEFT), toRight = isDown(Keys.Action.LEAN_RIGHT);
		if (toLeft == toRight || System.nanoTime() - uprightAt < RESTS) return;
		moves(studio);
		double before = studio.lean(), now = before + (toRight ? 1 : -1) * LEANS * Math.min(seconds, 0.1);
		if (before != 0 && before * now <= 0) {
			now = 0;
			uprightAt = System.nanoTime();
		}
		studio.replay().viewer().flight().lean(now);
		speedShown = System.nanoTime();
		leansShown = true;
	}

	/** Where the same key moves the camera already, it does only that. */
	private boolean isDown(Keys.Action action) {
		Options keys = game.options;
		int key = Editor.keys().of(action).getFirst().key();
		for (KeyMapping one : new KeyMapping[] {keys.keyUp, keys.keyDown, keys.keyLeft, keys.keyRight, keys.keyJump, keys.keyShift}) if (KeyMappingHelper.getBoundKeyOf(one).getValue() == key) return false;
		return InputConstants.isKeyDown(key);
	}

	// ---- who is under the mouse

	private @Nullable Entity under(Studio studio, float x, float y) {
		if (game.level == null || !Replays.isOn()) return null;
		Eye eye = Eye.of(game.gameRenderer.mainCamera(), studio.aspect(), box);
		Vec3 from = eye.at(), to = from.add(eye.through(x, y).scale(FARTHEST));
		Entity best = null;
		double least = Double.MAX_VALUE;
		float partial = game.getDeltaTracker().getGameTimeDeltaPartialTick(true);
		for (Entity one : game.level.entitiesForRendering()) {
			if (one == game.player || !one.isAlive() || studio.isHiding() && teseract.hide.Hide.hides(one)) continue;
			AABB body = body(one, partial).inflate(0.1);
			if (body.contains(from)) continue;
			Vec3 hit = body.clip(from, to).orElse(null);
			if (hit == null || hit.distanceToSqr(from) >= least) continue;
			least = hit.distanceToSqr(from);
			best = one;
		}
		return best;
	}

	private static String name(Entity one) {
		return one.getDisplayName().getString();
	}

	private static AABB body(Entity one, float partial) {
		Vec3 now = one.getPosition(partial);
		return one.getBoundingBox().move(now.subtract(one.position()));
	}

	private void outline(Ui ui, Studio studio, Entity who) {
		outline(ui, studio, body(who, game.getDeltaTracker().getGameTimeDeltaPartialTick(true)), name(who));
	}

	private void outline(Ui ui, Studio studio, AABB body, String name) {
		Eye eye = Eye.of(game.gameRenderer.mainCamera(), studio.aspect(), box);
		float x0 = Float.MAX_VALUE, y0 = Float.MAX_VALUE, x1 = -Float.MAX_VALUE, y1 = -Float.MAX_VALUE;
		for (int i = 0; i < 8; i++) {
			float[] at = eye.see((i & 1) == 0 ? body.minX : body.maxX, (i & 2) == 0 ? body.minY : body.maxY, (i & 4) == 0 ? body.minZ : body.maxZ);
			if (at == null) return;
			x0 = Math.min(x0, at[0]);
			y0 = Math.min(y0, at[1]);
			x1 = Math.max(x1, at[0]);
			y1 = Math.max(y1, at[1]);
		}
		ImDrawList d = ui.list();
		d.pushClipRect(box.x(), box.y(), box.right(), box.bottom(), true);
		d.addRect(x0, y0, x1, y1, BLUE_900, 0, 0, ui.p(2));
		float w = ui.width(Font.SMALL, name) + ui.p(12);
		ui.rect(x0, y0 - ui.p(22), w, ui.p(20), BLUE_800, 2);
		ui.text(Font.SMALL, x0 + ui.p(6), y0 - ui.p(12), WHITE, name);
		d.popClipRect();
	}

	/** Whether somebody with this view of the recording shows the screen of the player, so that it belongs to the picture. */
	static boolean hasScreen(@Nullable Studio studio) {
		if (studio == null || studio.replay() == null) return false;
		return studio.replay().viewer().showsScreen();
	}
}
