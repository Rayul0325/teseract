package teseract.editor;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.input.PreeditEvent;
import org.jspecify.annotations.Nullable;
import teseract.editor.model.Kind;
import teseract.editor.model.Scene;
import teseract.editor.model.Scene.Key;
import teseract.editor.model.Scene.Track;
import teseract.editor.ui.Host;
import teseract.link.Facts;

/** Uses the editor as people do: with the mouse and the keys, at the places where things are on the screen. */
public final class EditorHands {
	private final ClientGameTestContext context;

	private static final java.util.regex.Pattern FIELDS = java.util.regex.Pattern.compile("v\\d|t|way.*|slope\\d|reach\\d|handle\\d|shape.*|curve\\d|color\\d|enabled|up|trackname");

	/** Set it where something is meant to go wrong. */
	public boolean expectsTrouble;

	public EditorHands(ClientGameTestContext context) {
		this.context = context;
	}

	// ---- looking

	public <T> T look(Function<Studio, T> at) {
		return context.computeOnClient(_ -> at.apply(Objects.requireNonNull(Editor.current(), "the editor is not open").studio()));
	}

	public boolean isOpen() {
		return context.computeOnClient(game -> Editor.current() != null && game.gui.screen() == Editor.current());
	}

	public boolean isAtRecordings() {
		return context.computeOnClient(game -> game.gui.screen() instanceof RecordingsScreen screen && screen.shelf().recordings() != null);
	}

	/** What the list of recordings says at the bottom, and which one is picked in it. */
	public String said() {
		return context.computeOnClient(game -> game.gui.screen() instanceof RecordingsScreen screen ? screen.said() : "");
	}

	public @Nullable UUID picked() {
		return context.computeOnClient(game -> game.gui.screen() instanceof RecordingsScreen screen ? screen.picked() : null);
	}

	/** The files that are on their way in. */
	public List<String> arrivals() {
		return context.computeOnClient(game -> game.gui.screen() instanceof RecordingsScreen screen ? screen.arrivals() : List.of());
	}

	/** As if somebody dropped files on the window. */
	public void drop(java.nio.file.Path... files) {
		context.runOnClient(game -> game.gui.screen().onFilesDrop(List.of(files)));
	}

	public List<Facts.RecordingInfo> recordings() {
		return context.computeOnClient(game -> game.gui.screen() instanceof RecordingsScreen screen && screen.shelf().recordings() != null ? screen.shelf().recordings() : List.of());
	}

	public Scene scene() {
		return Objects.requireNonNull(look(Studio::scene), "no scene");
	}

	/** Seconds of the keyframes of the first track of a kind. */
	public List<Double> times(Kind kind) {
		Track track = scene().first(kind);
		return track == null ? List.of() : track.keys().stream().map(Key::t).toList();
	}

	public @Nullable String turn() {
		return look(TurnBar::says);
	}

	public void until(String what, BooleanSupplier fine) {
		long end = System.nanoTime() + 40_000_000_000L;
		int ticks = 0;
		while (!fine.getAsBoolean()) {
			ticks++;
			if (System.nanoTime() > end) throw new AssertionError("waited in vain for " + ticks + " ticks: " + what + (context.computeOnClient(_ -> Editor.current() != null) ? "; " + state() : ""));
			context.waitTick();
			pause(4);
		}
	}

	private String state() {
		return look(studio -> "note " + studio.note() + ", scene " + studio.scene() + ", view " + studio.view() + ", shown " + studio.isShown() + ", at " + studio.clock().time() + ", world " + (studio.replay() == null ? "none" : studio.replay().time() + " " + studio.replay().isShown()) + ", " + net.minecraft.client.Minecraft.getInstance().getFps() + " fps");
	}

	/** Until every edit has come back from the core. */
	public void settled() {
		context.waitTick();
		until("the core has everything", () -> look(studio -> studio.desk() != null && studio.scene() != null && !studio.desk().isBusy()));
		String trouble = look(studio -> studio.note() != null && studio.note().problem() ? studio.note().text() + " " + studio.note().hint() : null);
		if (trouble != null && !expectsTrouble) throw new AssertionError("the core refused something: " + trouble);
		context.waitTicks(2);
	}

	/** Until the picture is that of the playhead. */
	public void shown() {
		settled();
		until("the picture", () -> look(Studio::isShown));
		context.waitTicks(3);
	}

	public static void pause(long millis) {
		try {
			Thread.sleep(millis);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	/** So that the core and ImGui take two things for two things. */
	public void breath() {
		pause(330);
		context.waitTick();
	}

	// ---- the mouse

	private Map<String, float[]> spots() {
		return context.computeOnClient(_ -> Map.copyOf(Objects.requireNonNull(Host.get()).ui().spots()));
	}

	/** The places of all that can be used, by name. */
	public Map<String, float[]> places() {
		return spots();
	}

	public java.util.Set<String> names() {
		return spots().keySet();
	}

	/** Pixels for each unit of the editor, which depends on the screen. */
	public float scale() {
		return context.computeOnClient(_ -> Objects.requireNonNull(Host.get()).scale());
	}

	/** Of the window, in pixels. */
	public int[] size() {
		return context.computeOnClient(game -> new int[] {game.getWindow().getWidth(), game.getWindow().getHeight()});
	}

	/** Must be said before anything is looked for. */
	public void ready() {
		spots();
		context.waitTicks(2);
	}

	public boolean has(String spot) {
		return spots().containsKey(spot);
	}

	public float[] spot(String name) {
		float[][] found = {null};
		try {
			until("the button " + name, () -> (found[0] = spots().get(name)) != null);
		} catch (AssertionError e) {
			throw new AssertionError(e.getMessage() + ". There are " + new java.util.TreeSet<>(spots().keySet()), e);
		}
		return found[0];
	}

	public void to(double x, double y) {
		mouse = new double[] {x, y};
		context.getInput().setCursorPos(x, y);
		context.waitTick();
	}

	public void clickAt(double x, double y, int button) {
		to(x, y);
		context.getInput().holdMouse(button);
		context.waitTicks(2);
		context.getInput().releaseMouse(button);
		context.waitTicks(2);
	}

	public void click(String spot) {
		float[] at = FIELDS.matcher(spot).matches() ? field(spot) : spot(spot);
		clickAt(at[0] + at[2] / 2, at[1] + at[3] / 2, 1);
	}

	/** A double click, quick enough to count as one. */
	public void twice(String spot) {
		float[] at = spot(spot);
		to(at[0] + at[2] / 2, at[1] + at[3] / 2);
		for (int i = 0; i < 2; i++) {
			context.getInput().holdMouse(1);
			context.waitTick();
			context.getInput().releaseMouse(1);
			context.waitTick();
		}
	}

	/** Turns the wheel there, with Control held down if it is wanted. */
	public void wheel(double x, double y, double notches, boolean control) {
		to(x, y);
		context.waitTicks(1);
		if (control) context.getInput().holdControl();
		context.waitTicks(1);
		context.getInput().scroll(notches);
		context.waitTicks(2);
		if (control) context.getInput().releaseControl();
		context.waitTicks(1);
	}

	/** Clicks the name of a track, after turning the wheel over the names until it is seen. */
	public void track(UUID id) {
		float[] lanes = lanes();
		to(100, (lanes[3] + lanes[4]) / 2);
		for (int i = 0; i < 40; i++) {
			float[] at = spots().get(id + "/header");
			if (at != null && at[3] > lanes[5] * 0.8F) {
				// Beside the buttons.
				clickAt(at[0] + 60 * scale(), at[1] + at[3] / 2, 1);
				return;
			}
			context.getInput().scroll(i < 20 ? 1 : -1);
			context.waitTicks(2);
		}
		throw new AssertionError("the track " + id + " does not come into view");
	}

	/** Where a field on the right side is, after turning the wheel until it is seen. */
	public float[] field(String name) {
		for (int i = 0; i < 40; i++) {
			float[] at = spot(name), list = spot("scroll values");
			boolean above = at[1] < list[1], below = at[1] + at[3] > list[1] + list[3];
			if (!above && !below) return at;
			// Beside the fields, where nothing else takes the wheel.
			to(list[0] + 4, list[1] + list[3] / 2);
			context.getInput().scroll(above ? 1 : -1);
			context.waitTicks(2);
		}
		throw new AssertionError(name + " does not come into view");
	}

	/** Clicks the card of a scene, after turning the wheel until it is seen. */
	public void card(String scene, int button) {
		for (int i = 0; i < 40; i++) {
			float[] at = spot("card" + scene), list = spot("scroll list");
			boolean above = at[1] < list[1], below = at[1] + at[3] > list[1] + list[3] + 1;
			if (!above && !below) {
				clickAt(at[0] + at[2] * 0.6, at[1] + at[3] * 0.4, button);
				return;
			}
			to(list[0] + list[2] / 2, list[1] + list[3] / 2);
			context.getInput().scroll(above ? 1 : -1);
			context.waitTicks(2);
		}
		throw new AssertionError("the scene " + scene + " does not come into view");
	}

	/** Line {@code i} of the menu that is open. */
	public void item(int i) {
		click("item" + i);
	}

	public void drag(double x0, double y0, double x1, double y1) {
		dragOnly(x0, y0, x1, y1);
		drop();
	}

	/** Holds on at the end. */
	public void dragOnly(double x0, double y0, double x1, double y1) {
		to(x0, y0);
		context.getInput().holdMouse(1);
		context.waitTicks(2);
		for (int i = 1; i <= 8; i++) to(x0 + (x1 - x0) * i / 8, y0 + (y1 - y0) * i / 8);
	}

	private double[] mouse = {0, 0};

	/** Where the mouse was put last. */
	public double[] mouse() {
		return mouse;
	}

	public void drop() {
		context.getInput().releaseMouse(1);
		context.waitTicks(2);
	}

	/** Where a keyframe is. */
	public float[] key(UUID id) {
		return Objects.requireNonNull(context.computeOnClient(_ -> Editor.current().timeline().where(Editor.current().studio(), id)), "the keyframe is not on the screen");
	}

	/** Where a moment is on the ruler. */
	public float[] ruler(double seconds) {
		return context.computeOnClient(_ -> new float[] {Editor.current().studio().axis().x(seconds), Editor.current().timeline().places()[2] + 14});
	}

	/** The place of the lanes: left, right, ruler, upper and lower edge, height of one. */
	public float[] lanes() {
		return context.computeOnClient(_ -> Editor.current().timeline().places());
	}

	public Layout.Box picture() {
		return context.computeOnClient(_ -> Editor.current().view().box());
	}

	/** Left, upper edge, width and height of the picture. */
	public int[] pictureBox() {
		Layout.Box box = picture();
		return new int[] {box.x(), box.y(), box.w(), box.h()};
	}

	/** Where a keyframe is in the picture, or null if one cannot see it there. */
	public float @org.jspecify.annotations.Nullable [] keyInPicture(UUID id) {
		return context.computeOnClient(_ -> Editor.current().view().where(id));
	}

	/** Where a handle ("in", "out") or an arrow ("x", "y", "z") of the picked keyframe is in the picture, or null. */
	public float @org.jspecify.annotations.Nullable [] gripInPicture(String name) {
		return context.computeOnClient(_ -> Editor.current().view().grip(name));
	}

	/** What a follow or an orbit is about at the playhead: in the world, and on the screen (null if it is behind the camera). */
	public double[] poi() {
		return context.computeOnClient(_ -> {
			var poi = java.util.Objects.requireNonNull(Editor.current().view().poiNow(), "a POI");
			return new double[] {poi.x, poi.y, poi.z};
		});
	}

	public float @org.jspecify.annotations.Nullable [] poiInPicture() {
		return context.computeOnClient(_ -> Editor.current().view().poiSeen());
	}

	/** How large a block looks as far away as this keyframe is. */
	public double pixelsOfABlock(UUID key) {
		return context.computeOnClient(_ -> Editor.current().view().pixels(Editor.current().studio(), key));
	}

	/** As if the mouse held the last keyframe of this kind at another value. Null lets go without a change. */
	public void holdsLast(teseract.editor.model.Kind kind, @org.jspecify.annotations.Nullable Double value) {
		look(studio -> {
			var track = java.util.Objects.requireNonNull(studio.scene().first(kind));
			if (value == null) studio.desk().drag(null);
			else studio.desk().hold(java.util.List.of(teseract.editor.model.Desk.Put.change(track, track.keys().getLast().with(new teseract.editor.model.Value(value)))));
			return 0;
		});
	}

	/** Roll and FOV of the small camera that is drawn for this moment. */
	public double[] lensInPicture(double at) {
		return context.computeOnClient(_ -> {
			var lens = java.util.Objects.requireNonNull(Editor.current().view().lens(Editor.current().studio(), at));
			return new double[] {lens.roll(), lens.fov()};
		});
	}

	public boolean isFlying() {
		return context.computeOnClient(_ -> Editor.current().view().isFlying());
	}

	/** Holds the picture, moves the mouse and holds a key meanwhile. */
	public void fly(double right, double down, int key, int ticks) {
		Layout.Box box = picture();
		to(box.x() + box.w() / 2.0, box.y() + box.h() / 2.0);
		context.getInput().holdMouse(1);
		context.waitTicks(2);
		for (int i = 0; i < 6; i++) {
			context.getInput().moveCursor(right / 6, down / 6);
			context.waitTick();
		}
		if (key != 0) {
			context.getInput().holdKey(key);
			for (int i = 0; i < ticks; i++) {
				context.waitTick();
				pause(10);
			}
			context.getInput().releaseKey(key);
		}
		context.getInput().releaseMouse(1);
		context.waitTicks(2);
	}

	/** Goes to a moment by a click on the ruler. */
	public void go(double seconds) {
		float[] at = ruler(seconds);
		clickAt(at[0], at[1], 1);
		shown();
	}

	// ---- keys

	public void press(int key) {
		context.getInput().pressKey(key);
		context.waitTick();
	}

	/** The key is held until it repeats a few times. */
	public void hold(int key) {
		press(key);
		for (int i = 0; i < 5; i++) {
			context.runOnClient(game -> game.gui.screen().keyPressed(new net.minecraft.client.input.KeyEvent(key, 0, 0, true)));
			context.waitTick();
		}
	}

	public void command(int key) {
		context.getInput().holdControl();
		press(key);
		context.getInput().releaseControl();
		context.waitTick();
	}

	/** What was seen while the time went by: so many seconds of real and of video time, how often the world leapt, for how many seconds the picture stood because of it, and the time between one frame and the next, in ms. */
	public record Watched(double real, double video, int leaps, double waited, double[] frames) {
		public double part(double of) {
			double[] sorted = frames.clone();
			java.util.Arrays.sort(sorted);
			return sorted.length == 0 ? 0 : sorted[(int) Math.min(sorted.length - 1, of * sorted.length)];
		}
	}

	/** Watches for so many ticks. */
	public Watched watch(int ticks) {
		List<Double> frames = new java.util.ArrayList<>();
		java.util.function.DoubleConsumer[] old = {null};
		double[] from = look(studio -> {
			old[0] = studio.beforeFrames(seconds -> {
				frames.add(seconds * 1000);
				old[0].accept(seconds);
			});
			return new double[] {System.nanoTime() / 1e9, studio.clock().time(), studio.leaps(), studio.waited()};
		});
		context.waitTicks(ticks);
		return look(studio -> {
			studio.beforeFrames(old[0]);
			return new Watched(System.nanoTime() / 1e9 - from[0], studio.clock().time() - from[1], studio.leaps() - (int) from[2], studio.waited() - from[3], frames.stream().skip(1).mapToDouble(one -> one).toArray());
		});
	}

	public void type(String text) {
		context.getInput().typeChars(text);
		context.waitTick();
	}

	/** What an input method shows while it puts letters together, or null when it is done. */
	public void compose(@Nullable String letters) {
		context.runOnClient(game -> game.gui.screen().preeditUpdated(letters == null ? null : new PreeditEvent(letters, letters.length(), List.of(letters), 0)));
		context.waitTick();
	}

	// ---- the state of things

	/** The middle of the creature that is easiest to click in the picture, or null. */
	public double @Nullable [] creature() {
		return context.computeOnClient(game -> {
			Studio studio = Editor.current().studio();
			Layout.Box box = Editor.current().view().box();
			Eye eye = Eye.of(game.gameRenderer.mainCamera(), studio.aspect(), box);
			double[] best = null;
			double least = Double.MAX_VALUE;
			for (net.minecraft.world.entity.Entity one : game.level.entitiesForRendering()) {
				if (!(one instanceof net.minecraft.world.entity.LivingEntity) || one == game.player) continue;
				var middle = one.getBoundingBox().getCenter();
				float[] at = eye.see(middle.x, middle.y, middle.z);
				double far = middle.distanceTo(eye.at());
				if (at == null || !box.has(at[0], at[1]) || far > least || far < 2) continue;
				least = far;
				best = new double[] {at[0], at[1]};
			}
			return best;
		});
	}

	public void compact(boolean on) {
		context.runOnClient(_ -> EditorScreen.compact(on));
		context.waitTicks(2);
	}

	/** How high each row of the wide timeline is, in units. */
	public static void rowHeight(double units) {
		TimelineView.height(false, units);
	}

	public static int complaints() {
		return Host.complaints();
	}

	/** How long taking each picture of a recording has held up the game, and at last how long the slowest copy to the memory took, in milliseconds. */
	public static java.util.List<Double> pictureMillis() {
		return java.util.stream.Stream.concat(RecordingPictures.spent.stream(), java.util.stream.Stream.of(teseract.editor.ui.Picture.slowest)).map(one -> Math.round(one / 1e4) / 100.0).toList();
	}

	/** Whether this recording has a picture of its own. */
	public static boolean hasPicture(UUID recording) {
		return java.nio.file.Files.isRegularFile(RecordingPictures.file(recording));
	}

	/** Nanoseconds that the last frame took to build. */
	public static long built() {
		return UiScreen.built;
	}

	public static long fontNanos() {
		return Objects.requireNonNull(Host.get()).fontNanos();
	}

	/** As if the native file did not load on this computer, while {@code then} runs. Changes back what belongs to one game only once. */
	public void withoutImGui(Runnable then) {
		Object[] before = new Object[1];
		context.runOnClient(_ -> before[0] = set("host", null));
		context.runOnClient(_ -> set("broken", new UnsatisfiedLinkError("a test")));
		try {
			then.run();
		} finally {
			context.runOnClient(_ -> {
				set("host", before[0]);
				set("broken", null);
			});
		}
	}

	private static @Nullable Object set(String name, @Nullable Object value) {
		try {
			var field = Host.class.getDeclaredField(name);
			field.setAccessible(true);
			Object before = field.get(null);
			field.set(null, value);
			return before;
		} catch (ReflectiveOperationException e) {
			throw new AssertionError(e);
		}
	}

	/** What a field says that did not take a number, or null. */
	public @Nullable String refused() {
		return context.computeOnClient(_ -> Objects.requireNonNull(Host.get()).ui().refused());
	}

	/** Every text that had no room since this was asked for the last time. */
	public java.util.Set<String> cuts() {
		return context.computeOnClient(_ -> Objects.requireNonNull(Host.get()).ui().cuts());
	}

	/** Opens a window of the menu, with the mouse. */
	public void window(String id) {
		click("menu");
		int at = context.computeOnClient(game -> OpenWindow.names(game.gui.screen() instanceof EditorScreen).indexOf(id)) + (isOpen() ? EditorScreen.isCompact() ? 7 : 4 : 0);
		item(at);
		until("the window " + id, () -> has("close") && !has("item0"));
		context.waitTicks(3);
	}

	/** Whether somebody looks around without the editor. */
	public boolean isInside() {
		return context.computeOnClient(game -> game.gui.screen() == null && Editor.current() != null && Editor.current().studio().isInside());
	}

	/** As the mouse does it in the game. A window that is not in front, as in tests, gets no mouse. */
	public void look(double right, double down) {
		context.runOnClient(game -> {
			try {
				for (String one : new String[] {"accumulatedDX", "accumulatedDY"}) {
					var moved = net.minecraft.client.MouseHandler.class.getDeclaredField(one);
					moved.setAccessible(true);
					moved.setDouble(game.mouseHandler, one.endsWith("X") ? right : down);
				}
				var turn = net.minecraft.client.MouseHandler.class.getDeclaredMethod("turnPlayer", double.class);
				turn.setAccessible(true);
				turn.invoke(game.mouseHandler, 0.05);
				for (String one : new String[] {"accumulatedDX", "accumulatedDY"}) {
					var moved = net.minecraft.client.MouseHandler.class.getDeclaredField(one);
					moved.setAccessible(true);
					moved.setDouble(game.mouseHandler, 0);
				}
			} catch (ReflectiveOperationException e) {
				throw new AssertionError(e);
			}
		});
		context.waitTicks(2);
	}

	/** For use on the game's thread. */
	public static boolean isFolded(String group) {
		return Editor.folds().isFolded(group);
	}

	public static void fold(String group, boolean on) {
		Editor.folds().fold(group, on);
	}

	/** Takes these entries out of what the scene hides and shows. */
	public static void show(String... entries) {
		Objects.requireNonNull(studio().desk()).visible(teseract.editor.model.Seen.forget(List.of(entries)));
	}

	/** For use on the game's thread. */
	public static Studio studio() {
		return Objects.requireNonNull(Editor.current()).studio();
	}

	/** The line of the menu that leads to the settings of the game. */
	public static int settingsItem() {
		return OpenWindow.names(true).size() + (EditorScreen.isCompact() ? 7 : 4);
	}

	/** Hands the scene over to an AI where none has ever been: that is a line of the menu, and no button. */
	public void handOver() {
		check(!has("turn"), "there is a button although no AI was here");
		click("menu");
		item(context.computeOnClient(_ -> settingsItem()) + 2);
	}

	private static void check(boolean fine, String what) {
		if (!fine) throw new AssertionError(what);
	}

	public static teseract.editor.model.Keys keys() {
		return Editor.keys();
	}

	/** A spot in the scroll area of this name, after turning the wheel until it is seen. */
	public float[] seen(String area, String name) {
		for (int i = 0; i < 80; i++) {
			float[] at = spot(name), list = spot("scroll " + area);
			boolean above = at[1] < list[1], below = at[1] + at[3] > list[1] + list[3];
			if (!above && !below) return at;
			to(list[0] + 3, list[1] + list[3] / 2);
			context.getInput().scroll(above ? 1 : -1);
			context.waitTicks(2);
		}
		throw new AssertionError(name + " does not come into view");
	}

	public void click(String area, String name) {
		float[] at = seen(area, name);
		clickAt(at[0] + at[2] / 2, at[1] + at[3] / 2, 1);
	}

	/** The one spot whose name ends like this. */
	public String ending(String end) {
		String[] found = {null};
		until("something that ends with " + end, () -> (found[0] = names().stream().filter(one -> one.endsWith(end)).findFirst().orElse(null)) != null);
		return found[0];
	}

	public static void close() {
		Editor.close();
	}

	/** The screen of an editor whose recording was closed comes back, and Cancel is pressed on the screen that then waits. */
	public void giveUpReturning() {
		EditorScreen old = context.computeOnClient(_ -> Objects.requireNonNull(Editor.current()));
		context.runOnClient(_ -> Editor.close());
		context.waitTicks(5);
		context.runOnClient(game -> game.gui.setScreen(old));
		boolean[] gone = {false};
		for (int i = 0; i < 5 && !gone[0]; i++) {
			context.waitTick();
			context.runOnClient(game -> {
				if (!(game.gui.screen() instanceof WaitScreen screen)) return;
				screen.onClose();
				gone[0] = true;
			});
		}
		if (!gone[0]) throw new AssertionError("no screen that waits");
	}

	/** What happens to the editor when the game closes. */
	public static void quit() {
		Editor.quit();
	}

	/** As if this world were on a server. */
	public static void shared(boolean on) {
		Editor.shared = on;
	}

	/** What happens when it cannot be drawn several times in a row. */
	public static void broke() {
		Editor.broke();
	}

	public static void toRecordings() {
		Editor.toRecordings();
	}
}
