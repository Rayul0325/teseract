package teseract.test;

import static com.mojang.blaze3d.platform.InputConstants.*;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.gui.screens.ConfirmScreen;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import teseract.editor.EditorHands;
import teseract.editor.model.Kind;
import teseract.editor.windows.WindowHands;
import teseract.record.RecordKeys;
import teseract.record.Recording;

/** From nothing at all to the first video, and every window of the editor, with the real core, the mouse and the keys. */
public final class WindowsTest implements FabricClientGameTest {
	private static final Logger LOG = LoggerFactory.getLogger("teseract-test");
	private static final Path PICTURES = CameraTest.PICTURES.resolve("windows");

	private EditorHands hands;
	private RealCore core;
	private WindowHands outside;
	private UUID recording;
	/** Another one, short. */
	private UUID other;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (Only.leavesOut(WindowsTest.class)) return;
		if (!RealCore.isThere()) {
			LOG.warn("RESULT {} windows: NOT CHECKED, there is no real core", ReplayTest.GRAPHICS);
			return;
		}
		hands = new EditorHands(context);
		int[] before = context.computeOnClient(game -> new int[] {game.getWindow().getWidth(), game.getWindow().getHeight()});
		EditorTest.language(context, "en_us");
		outside = context.computeOnClient(_ -> WindowHands.begin());
		// Only what spares the test a download, if there was one before. The rest is as for somebody who has just installed it.
		try (RealCore core = new RealCore(context, "show_onboarding = true\n" + Film.setting())) {
			this.core = core;
			// As the game opens for somebody who has never changed its window, on a screen that shows everything in its usual size.
			System.setProperty("teseract.editor.scale", "1");
			context.getInput().resizeWindow(SMALL[0], SMALL[1]);
			first(context);
			part("small", () -> small(context));
			System.clearProperty("teseract.editor.scale");
			context.getInput().resizeWindow(1920, 1080);
			context.waitTicks(3);
			part("camera", () -> camera(context));
			part("trash", () -> trash(context));
			part("settings", () -> settings(context));
			part("keys", () -> keys(context));
			part("jobs", () -> jobs(context));
			part("elsewhere", () -> elsewhere(context));
			part("twice", () -> twice(context));
			part("care", () -> care(context));
			part("trouble", () -> trouble(context));
			part("pictures", () -> pictures(context));
			part("out", () -> out(context));
			check(EditorHands.complaints() == 0, "Dear ImGui complained " + EditorHands.complaints() + " times");
			if (hands.isOpen()) context.runOnClient(_ -> EditorHands.close());
			context.waitTicks(5);
		} finally {
			System.clearProperty("teseract.editor.scale");
			EditorTest.language(context, "en_us");
			context.getInput().resizeWindow(before[0], before[1]);
		}
	}

	private static void part(String name, Runnable test) {
		if (Only.leavesOut(WindowsTest.class, name)) return;
		long since = System.nanoTime();
		test.run();
		say("%s: fine after %d s", name, (System.nanoTime() - since) / 1_000_000_000);
	}

	private static void check(boolean fine, String what) {
		if (!fine) throw new AssertionError(what);
	}

	private static void say(String text, Object... with) {
		LOG.info("RESULT {} windows {}", ReplayTest.GRAPHICS, String.format(Locale.ROOT, text, with));
	}

	private void shot(ClientGameTestContext context, String name) {
		EditorTest.shot(context, PICTURES.resolve(name + ".png"));
	}

	private JsonObject setting() {
		return core.ok("settings_get");
	}

	private boolean corner(ClientGameTestContext context, String begins) {
		return RecordTest.corner(context).stream().anyMatch(text -> text.startsWith(begins));
	}

	// ---- the way of somebody who has never seen it

	/** Record, three keyframes, a video. Nothing is done behind the user's back but looking. */
	private void first(ClientGameTestContext context) {
		long since = System.nanoTime();
		check(!Files.exists(core.data.resolve("editor-keys.json")), "nothing was set before");
		// The recording takes its place, so there is nothing to close afterwards.
		TestSingleplayerContext world = context.worldBuilder().create();
		world.getConnection().waitForChunksRender(false, 2400);
		GameCore.until(context, "the first line of the guide", () -> corner(context, "Press F7 to start recording"));
		shot(context, "first-1-world");
		context.getInput().pressKey(RecordKeys.START);
		GameCore.until(context, "the second line", () -> corner(context, "Press F7 again"));
		context.getInput().holdKey(options -> options.keyUp);
		for (int i = 0; i < 160; i++) {
			context.getInput().lookAt((float) (20 * Math.sin(i / 30.0)), 8);
			context.waitTick();
		}
		context.getInput().releaseKey(options -> options.keyUp);
		recording = context.computeOnClient(_ -> Recording.id());
		context.getInput().pressKey(RecordKeys.START);
		GameCore.until(context, "the third line", () -> corner(context, "That is recorded"));
		context.getInput().pressKey(RecordKeys.START);
		GameCore.until(context, "one more recording", () -> context.computeOnClient(_ -> Recording.id() != null && !Recording.id().equals(recording)));
		other = context.computeOnClient(_ -> Recording.id());
		context.waitTicks(80);
		context.getInput().pressKey(RecordKeys.START);
		hands.press(KEY_F6);
		hands.until("the list", hands::isAtRecordings);
		hands.ready();
		hands.until("it is saved", () -> hands.recordings().stream().anyMatch(one -> one.id().equals(recording) && one.state() == teseract.link.Facts.RecordingState.FINISHED));
		hands.click(recording.toString());
		hands.click("open");
		GameCore.until(context, "the question about the world", () -> context.computeOnClient(game -> game.gui.screen() instanceof ConfirmScreen));
		context.clickScreenButton("teseract.replay.leave.yes");
		hands.until("the editor", hands::isOpen);
		hands.shown();
		guided(context, since);
	}

	/** How large the window of the game is at first. */
	private static final int[] SMALL = {854, 480};

	/** All of these can be clicked: they are there, whole, and none lies on another. */
	private void reach(String where, String... names) {
		List<String> wrong = new java.util.ArrayList<>();
		java.util.Map<String, float[]> places = hands.places();
		int[] size = hands.size();
		for (String name : names) {
			float[] a = places.get(name);
			if (a == null) {
				wrong.add(name + " is not there");
				continue;
			}
			if (a[0] < 0 || a[1] < 0 || a[0] + a[2] > size[0] || a[1] + a[3] > size[1] || a[2] < 12 || a[3] < 12) wrong.add(name + " is cut: " + java.util.Arrays.toString(a));
			for (String other : names) {
				float[] b = places.get(other);
				if (b != null && name.compareTo(other) < 0 && a[0] < b[0] + b[2] && b[0] < a[0] + a[2] && a[1] < b[1] + b[3] && b[1] < a[1] + a[3]) wrong.add(name + " lies on " + other);
			}
		}
		check(wrong.isEmpty(), where + " in " + size[0] + "x" + size[1] + ": " + wrong + " of " + new java.util.TreeSet<>(places.keySet()));
	}

	/** Three places for the camera as the guide says it, with nothing but the mouse. */
	private void keyframes(ClientGameTestContext context, String name) {
		hands.until("the guide", () -> hands.has("guide/next"));
		shot(context, name + "-2-fly");
		reach("the beginning", "back", "view0", "view1", "put", "undo", "menu", "video", "guide/next", "guide/skip", "play", "addtrack", "new");
		hands.fly(60, 30, 0, 0);
		context.waitTicks(3);
		shot(context, name + "-3-camera");
		reach("the camera", "put", "video", "menu", "guide/next", "guide/skip");
		hands.click("put");
		hands.shown();
		for (double t : new double[] {2, 4}) {
			hands.go(t);
			hands.fly(-90, 20, 0, 0);
			reach("one more", "back", "view0", "view1", "put", "undo", "menu", "video", "guide/next", "guide/skip", "play", "addtrack");
			check(!hands.has("turn"), "a word about turns to somebody who works alone");
			hands.click("put");
			hands.shown();
		}
		check(hands.times(Kind.CAMERA).size() == 3, "three keyframes: " + hands.times(Kind.CAMERA));
	}

	/** An AI works on the scene and it is taken back with one click. Both buttons have to fit beside these, and are there only then. */
	private void shared(ClientGameTestContext context, String where, String... names) {
		String[] all = java.util.stream.Stream.concat(java.util.stream.Stream.of(names), java.util.stream.Stream.of("turn")).toArray(String[]::new);
		if (hands.has("turn")) {
			hands.click("turn");
			hands.until("handed over", () -> hands.scene().turn().holder().equals("none"));
		}
		core.ok("turn_take", "--scene_id", hands.scene().id().toString());
		hands.until("an AI has it", () -> hands.scene().turn().holder().startsWith("ai:") && hands.has("turn"));
		hands.breath();
		context.waitTicks(5);
		reach(where + " while an AI has it", all);
		hands.click("turn");
		hands.until("taken back with one click", () -> hands.scene().turn().holder().equals("human"));
		hands.breath();
		context.waitTicks(5);
		reach(where + " after it was taken back", all);
	}

	/** The same in Korean, and everything else that somebody may open in a window that small. */
	private void small(ClientGameTestContext context) {
		String first = hands.scene().id().toString();
		for (String language : List.of("ko_kr", "en_us")) {
			String name = "small-" + language.substring(0, 2);
			EditorTest.language(context, language);
			context.waitTicks(5);
			hands.click("new");
			hands.until("a new scene", () -> hands.look(studio -> studio.scene() != null && studio.scene().tracks().stream().allMatch(one -> one.keys().isEmpty())));
			hands.window("settings");
			hands.click("settings", "guide");
			hands.click("close");
			keyframes(context, name);
			shot(context, name + "-4-video");
			hands.click("addtrack");
			hands.until("the kinds", () -> hands.has("kind" + Kind.FOV));
			context.waitTicks(3);
			shot(context, name + "-track");
			reach("the kinds of tracks", java.util.Arrays.stream(Kind.values()).map(one -> "kind" + one).toArray(String[]::new));
			hands.click("kind" + Kind.FOV);
			// The core is asked for the value first, so there is a moment in which nothing is on its way.
			hands.until("a track more", () -> hands.scene().first(Kind.FOV) != null);
			hands.settled();
			shared(context, "two tracks", "put", "video", "menu", "undo", "addtrack");
			hands.click("video");
			hands.until("the window", () -> hands.has("scroll videos"));
			context.waitTicks(3);
			shot(context, name + "-5-window");
			reach("the window for videos", "start", "close", "size");
			hands.click("close");
			for (String one : List.of("camera", "trash", "settings", "keys")) {
				hands.window(one);
				context.waitTicks(10);
				shot(context, name + "-" + one);
				reach(one, "close");
				hands.click("close");
			}
			hands.compact(true);
			context.waitTicks(5);
			shot(context, name + "-compact");
			shared(context, "the compact layout", "view0", "view1", "put", "undo", "menu", "play");
			hands.click("put");
			hands.shown();
			hands.click("menu");
			context.waitTicks(3);
			reach("the menu", "item0", "item1", "item2", "item3", "item4", "item5");
			hands.press(KEY_ESCAPE);
			hands.compact(false);
			// What the user pulls smaller keeps the most important things for longest.
			for (int[] size : new int[][] {{640, 480}, {1024, 600}, {1280, 720}}) {
				context.getInput().resizeWindow(size[0], size[1]);
				context.waitTicks(5);
				if (size[0] == 640) shot(context, name + "-640");
				reach("the top", "back", "put", "menu", "video");
			}
			context.getInput().resizeWindow(SMALL[0], SMALL[1]);
			context.waitTicks(5);
			if (hands.has("guide/skip")) hands.click("guide/skip");
			else if (hands.has("guide/next")) hands.click("guide/next");
			hands.until("the guide is over", () -> !hands.has("guide/next"));
			// As it was before.
			String mine = hands.scene().id().toString();
			hands.card(first, 1);
			hands.until("the first scene", () -> hands.look(studio -> first.equals(String.valueOf(studio.open()))));
			hands.shown();
			hands.until("nobody has the other one", () -> core.ok("turn_status", "--scene_id", mine).get("holder").getAsString().equals("none"));
			core.ok("turn_take", "--scene_id", mine);
			core.ok("scene_delete", "--scene_id", mine);
			hands.until("one scene", () -> hands.look(studio -> studio.shelf().scenes().size()) == 1);
		}
	}

	private void guided(ClientGameTestContext context, long since) {
		keyframes(context, "first");
		shot(context, "first-4-video");
		hands.click("video");
		hands.until("the window", () -> hands.has("scroll videos"));
		shot(context, "first-5-window");
		reach("the window for videos", "start", "close", "size");
		// The smallest one is enough here.
		hands.click("size");
		hands.item(4);
		hands.settled();
		check(hands.scene().export().width() == 1280, "the size was picked");
		// The quality by hand and back again.
		hands.click("video", "quality1");
		hands.settled();
		check(Double.valueOf(18).equals(hands.scene().export().bitrateMbps()), "what would have come by itself: " + hands.scene().export().bitrateMbps());
		hands.click("video", "quality0");
		hands.settled();
		check(hands.scene().export().bitrateMbps() == null, "automatic again");
		video(context, 1280, 720);
		check(!setting().get("show_onboarding").getAsBoolean() && !hands.has("guide/next"), "the guide is over");
		say("from the first world to the first video: %d s", (System.nanoTime() - since) / 1_000_000_000);
	}

	/** Presses start and waits until the file is there. Then the editor is as it was. */
	private Path video(ClientGameTestContext context, int width, int height) {
		double seconds = hands.scene().seconds(), fps = hands.scene().fps();
		int before = hands.names().stream().filter(one -> one.endsWith("/show")).toList().size();
		long since = System.nanoTime();
		hands.click("start");
		boolean[] fetched = {false};
		long end = since + 600_000_000_000L;
		while (context.computeOnClient(game -> !(game.gui.screen() instanceof teseract.editor.EditorScreen)) || hands.names().stream().filter(one -> one.endsWith("/show")).count() <= before) {
			if (System.nanoTime() > end) throw new AssertionError("no video: " + core.ok("exports_list"));
			if (!fetched[0] && core.ok("status").has("getting_ffmpeg")) {
				fetched[0] = true;
				shot(context, "first-6-ffmpeg");
			}
			context.waitTicks(5);
		}
		JsonObject job = core.ok("exports_list").getAsJsonArray("items").asList().stream().map(one -> one.getAsJsonObject()).filter(one -> one.get("state").getAsString().equals("done") && one.get("scene_id").getAsString().equals(hands.scene().id().toString())).findFirst().orElseThrow();
		Film.find(core.data);
		Path file = Path.of(job.getAsJsonArray("output_paths").get(0).getAsString());
		int frames = new Film(file, width, height).frames((_, _) -> {});
		check(frames == Math.round(seconds * fps), frames + " pictures for " + seconds + " seconds");
		say("a video of %d pictures in %dx%d took %.1f s from the click, %s fetching ffmpeg", frames, width, height, (System.nanoTime() - since) / 1e9, fetched[0] ? "with" : "without");
		shot(context, "first-7-done");
		hands.click("videos", job.get("id").getAsString() + "/show");
		check(outside.opened.getLast().equals(file.getParent().toString()), "its folder was opened: " + outside.opened);
		// The editor goes on where it was.
		hands.press(KEY_ESCAPE);
		hands.until("the window is closed", () -> !hands.has("scroll videos"));
		hands.shown();
		hands.press(KEY_SPACE);
		context.waitTicks(10);
		check(hands.look(studio -> studio.clock().isPlaying()), "it plays");
		hands.press(KEY_SPACE);
		hands.go(1);
		return file;
	}

	// ---- the windows

	private void camera(ClientGameTestContext context) {
		hands.window("camera");
		hands.click("export");
		hands.until("the files", () -> hands.has("show"));
		shot(context, "camera");
		hands.click("camera", "show");
		Path folder = Path.of(outside.opened.getLast());
		try (var all = Files.list(folder)) {
			Set<String> ends = all.map(one -> one.getFileName().toString().replaceAll(".*\\.", "")).collect(java.util.stream.Collectors.toSet());
			check(ends.containsAll(Set.of("json", "jsx", "glb")), "the files: " + ends);
		} catch (IOException e) {
			throw new AssertionError(e);
		}
		hands.press(KEY_ESCAPE);
	}

	private void trash(ClientGameTestContext context) {
		// Other tests can have left something there.
		int before = core.ok("trash_list").getAsJsonArray("items").size();
		core.ok("scene_create", "--recording_id", recording.toString(), "--name", "to delete");
		hands.until("it is in the list", () -> hands.look(studio -> studio.shelf().scenes().stream().anyMatch(one -> one.name().equals("to delete"))));
		String scene = hands.look(studio -> studio.shelf().scenes().stream().filter(one -> one.name().equals("to delete")).findFirst().orElseThrow().id().toString());
		hands.card(scene, 3);
		hands.item(2);
		hands.until("it is gone", () -> hands.look(studio -> studio.shelf().scenes().size()) == 1);
		check(hands.has("restore"), "the way back is offered");
		hands.window("trash");
		String item = core.ok("trash_list").getAsJsonArray("items").asList().stream().map(one -> one.getAsJsonObject()).filter(one -> one.get("name").getAsString().equals("to delete")).findFirst().orElseThrow().get("id").getAsString() + "/restore";
		hands.spot(item);
		shot(context, "trash");
		// Nothing goes for good without a question, and the question can be given up.
		hands.click("empty");
		check(hands.has("yes") && core.ok("trash_list").getAsJsonArray("items").size() == before + 1, "it asks");
		hands.press(KEY_ESCAPE);
		check(!hands.has("yes") && hands.has("empty"), "the window is still there");
		hands.click("trash", item);
		hands.until("it is back", () -> hands.look(studio -> studio.shelf().scenes().size()) == 2);
		hands.until("and not offered any more", () -> !hands.has("restore"));
		core.ok("turn_take", "--scene_id", scene);
		core.ok("scene_delete", "--scene_id", scene);
		hands.until("it is in the trash again", () -> hands.names().stream().anyMatch(one -> one.endsWith("/restore")));
		// The window gets as high as what is in it, one picture later.
		hands.breath();
		hands.click("empty");
		hands.click("yes");
		hands.until("it is gone for good", () -> core.ok("trash_list").getAsJsonArray("items").isEmpty());
		hands.press(KEY_ESCAPE);
	}

	private void settings(ClientGameTestContext context) {
		hands.window("settings");
		hands.click("settings", "auto_record");
		hands.until("it is on", () -> setting().get("auto_record").getAsBoolean());
		hands.click("settings", "auto_record");
		hands.until("it is off", () -> !setting().get("auto_record").getAsBoolean());
		// Another folder, and the videos go along.
		Path folder = core.data.resolveSibling("videos elsewhere");
		context.runOnClient(_ -> outside.picks = folder.toString());
		try {
			Files.createDirectories(folder);
		} catch (IOException e) {
			throw new AssertionError(e);
		}
		hands.click("settings", "pickexports_dir");
		hands.until("the folder is another one", () -> !setting().get("exports_dir").isJsonNull() && Path.of(setting().get("exports_dir").getAsString()).equals(folder));
		check(folder.toFile().list().length > 0, "the video came along");
		still(context);
		hands.click("settings", "usualexports_dir");
		hands.until("it is as before", () -> setting().get("exports_dir").isJsonNull());
		still(context);
		// Something that is no folder, typed.
		hands.click("settings", "pathrecordings_dir");
		hands.type("nowhere");
		hands.press(KEY_RETURN);
		hands.breath();
		shot(context, "settings-wrong");
		check(setting().get("recordings_dir").isJsonNull(), "nothing has changed");
		float[] many = hands.seen("settings", "worker_max");
		hands.clickAt(many[0] + many[2] / 2, many[1] + many[3] / 2, 1);
		hands.type("2");
		hands.press(KEY_RETURN);
		hands.until("two hidden games", () -> setting().get("worker_max").getAsInt() == 2);
		hands.press(KEY_ESCAPE);
		// Opened once more, it begins at the top.
		hands.window("settings");
		float[] first = hands.spot("auto_record"), list = hands.spot("scroll settings");
		check(first[1] >= list[1] && first[1] < list[1] + list[3] / 3, "at the top: " + first[1] + " in " + list[1]);
		hands.press(KEY_ESCAPE);
	}

	/** Until nothing is moved any more. As long as that lasts, the buttons are off. */
	private void still(ClientGameTestContext context) {
		hands.until("the change is done", () -> context.computeOnClient(_ -> !teseract.editor.Editor.preferences().isChanging()));
		context.waitTicks(3);
	}

	private void keys(ClientGameTestContext context) {
		hands.window("keys");
		check(context.computeOnClient(_ -> teseract.editor.Editor.OPEN.getTranslatedKeyMessage().getString()).equals("F6"), "F6 opens the editor");
		hands.click("keys", "key camera");
		hands.press(KEY_M);
		shot(context, "keys-clash");
		hands.click("keys", "key marker");
		hands.press(KEY_ESCAPE);
		check(hands.has("resetall"), "escape gives up the question, not the window");
		hands.click("keys", "key marker");
		hands.press(KEY_B);
		hands.press(KEY_ESCAPE);
		int keyframes = hands.times(Kind.CAMERA).size();
		hands.go(3);
		hands.press(KEY_C);
		hands.settled();
		check(hands.times(Kind.CAMERA).size() == keyframes, "C does nothing any more");
		hands.press(KEY_M);
		hands.settled();
		check(hands.times(Kind.CAMERA).size() == keyframes + 1, "M puts the camera down");
		try {
			check(Files.readString(core.data.resolve("editor-keys.json")).contains("camera"), "it is saved");
		} catch (IOException e) {
			throw new AssertionError(e);
		}
		hands.window("keys");
		hands.click("resetall");
		hands.press(KEY_ESCAPE);
		hands.breath();
		hands.command(KEY_Z);
		hands.settled();
		check(hands.times(Kind.CAMERA).size() == keyframes, "undone with the usual key");
	}

	/** A video that an AI has asked for: a hidden game draws it, and the user can stop it, let it go on and call it off. */
	private void jobs(ClientGameTestContext context) {
		String scene = hands.scene().id().toString();
		String job = core.ok("export_start", "--scene_ids", scene, "--settings", "{\"width\": 2560, \"height\": 1440}").getAsJsonArray("items").get(0).getAsJsonObject().get("job_id").getAsString();
		hands.window("video");
		hands.click("videos", job + "/pause");
		hands.until("it is paused", () -> state(job).equals("paused"));
		hands.until("and says so", () -> hands.has(job + "/resume"));
		shot(context, "jobs-paused");
		hands.click("videos", job + "/resume");
		hands.until("it goes on", () -> Set.of("queued", "running").contains(state(job)));
		more(job);
		check(hands.has(job + "/cancel.yes") && !state(job).equals("cancelled"), "it asks first");
		shot(context, "jobs-cancel");
		hands.click("videos", job + "/cancel.no");
		check(!hands.has(job + "/cancel.yes"), "it goes on");
		more(job);
		hands.click("videos", job + "/cancel.yes");
		hands.until("it is called off", () -> state(job).equals("cancelled"));
		hands.until("and gone from the list", () -> hands.names().stream().noneMatch(one -> one.startsWith(job)));
		check(hands.isOpen(), "the user's own game drew nothing");
		hands.press(KEY_ESCAPE);
	}

	/** What is behind the button with the dots: to call it off, or to delete it once it is done. */
	private void more(String job) {
		hands.click("videos", job + "/more");
		hands.item(0);
	}

	/** A video of one recording begins while another one is open in the editor. Afterwards that one is there again. */
	private void elsewhere(ClientGameTestContext context) {
		hands.click("video");
		hands.until("the window", () -> hands.has("scroll videos"));
		hands.click("start");
		GameCore.until(context, "the video is drawn", () -> context.tryClickScreenButton("teseract.export.button.pause"));
		GameCore.until(context, "it is paused", () -> context.tryClickScreenButton("teseract.export.button.back"));
		hands.until("the editor", hands::isOpen);
		String job = hands.ending("/resume").replace("/resume", "");
		hands.press(KEY_ESCAPE);
		open(context, other);
		hands.click("put");
		hands.shown();
		hands.go(2);
		UUID scene = hands.scene().id();
		double at = hands.look(studio -> studio.clock().time());
		hands.window("video");
		hands.click("videos", job + "/resume");
		// Nobody's work is closed without a question, and later is a good answer.
		hands.until("the question", () -> hands.has("ask/yes"));
		shot(context, "ask-other");
		hands.press(KEY_ESCAPE);
		hands.until("it waits", () -> state(job).equals("paused") && !hands.has("ask/yes"));
		check(hands.isOpen() && hands.look(studio -> studio.info().id()).equals(other), "all is as it was");
		hands.until("it can go on", () -> hands.has(job + "/resume"));
		hands.click("videos", job + "/resume");
		hands.until("the question again", () -> hands.has("ask/yes"));
		// A click that was meant for something else.
		hands.click("ask/yes");
		EditorHands.pause(900);
		if (hands.isOpen() && hands.has("ask/yes")) hands.click("ask/yes");
		done(context, job);
		hands.until("the editor is back", hands::isOpen);
		hands.shown();
		check(hands.look(studio -> studio.info().id()).equals(other) && hands.scene().id().equals(scene) && Math.abs(hands.look(studio -> studio.clock().time()) - at) < 0.1, "where it was: " + hands.look(studio -> studio.info().name() + " " + studio.clock().time()));
		check(hands.has("scroll videos"), "the window for videos is open again as well");
		hands.press(KEY_ESCAPE);
		open(context, recording);
		interrupted(context);
	}

	/** Two videos of one recording wait while another one is edited. After each of them the user is back where the work was, and nobody has taken the scene. */
	private void twice(ClientGameTestContext context) {
		List<String> wrong = new java.util.ArrayList<>(), jobs = new java.util.ArrayList<>();
		for (int i = 0; i < 2; i++) {
			hands.click("video");
			hands.until("the window", () -> hands.has("scroll videos"));
			hands.click("start");
			GameCore.until(context, "the video is drawn", () -> context.tryClickScreenButton("teseract.export.button.pause"));
			GameCore.until(context, "it is paused", () -> context.tryClickScreenButton("teseract.export.button.back"));
			hands.until("the editor", hands::isOpen);
			hands.until("it is in the list", () -> hands.names().stream().anyMatch(one -> one.endsWith("/resume") && !jobs.contains(one.replace("/resume", ""))));
			jobs.add(hands.names().stream().filter(one -> one.endsWith("/resume")).map(one -> one.replace("/resume", "")).filter(one -> !jobs.contains(one)).findFirst().orElseThrow());
			hands.press(KEY_ESCAPE);
		}
		open(context, other);
		hands.click("put");
		hands.shown();
		String scene = hands.scene().id().toString();
		check(holder(scene).equals("human"), "the user works on it: " + holder(scene));
		for (String job : jobs) resume(context, job);
		hands.until("the question", () -> hands.has("ask/yes"));
		// Later is not cancelled.
		hands.press(KEY_ESCAPE);
		hands.until("the first one waits", () -> jobs.stream().anyMatch(job -> state(job).equals("paused")));
		context.waitTicks(10);
		if (corner(context, "The video was called off")) wrong.add("later, but it says that the video was called off");
		String first = jobs.stream().filter(job -> state(job).equals("paused")).findFirst().orElseThrow();
		hands.until("the question about the second", () -> hands.has("ask/yes"));
		resume(context, first);
		for (int i = 0; i < 2; i++) {
			int before = (int) jobs.stream().filter(job -> state(job).equals("done")).count();
			hands.until("the question " + i, () -> hands.isOpen() && hands.has("ask/yes"));
			if (i == 0) shot(context, "ask-kept");
			EditorHands.pause(900);
			hands.click("ask/yes");
			GameCore.until(context, "the game draws", () -> !hands.isOpen());
			// What an AI would find now.
			if (!holder(scene).equals("human")) wrong.add("the turn during the video " + i + ": " + holder(scene));
			try {
				GameCore.until(context, "a video is done", () -> jobs.stream().filter(job -> state(job).equals("done")).count() > before);
			} catch (AssertionError e) {
				throw new AssertionError(wrong + ", and " + e.getMessage() + " on " + context.computeOnClient(game -> String.valueOf(game.gui.screen())), e);
			}
		}
		try {
			hands.until("the editor after both", hands::isOpen);
		} catch (AssertionError e) {
			throw new AssertionError(wrong + ", and stuck on " + context.computeOnClient(game -> String.valueOf(game.gui.screen())), e);
		}
		hands.shown();
		check(hands.look(studio -> studio.info().id()).equals(other) && hands.scene().id().toString().equals(scene), "the same as before");
		if (!holder(scene).equals("human")) wrong.add("the turn afterwards: " + holder(scene));
		check(wrong.isEmpty(), wrong.toString());
		if (hands.has("close")) hands.press(KEY_ESCAPE);
		// Whoever goes to the list lets go of it, as always.
		open(context, recording);
		hands.until("nobody has it", () -> holder(scene).equals("none"));
	}

	/** Whoever waits for something can go, also if nothing comes. */
	private void out(ClientGameTestContext context) {
		open(context, recording);
		hands.giveUpReturning();
		context.waitTicks(60);
		check(hands.isAtRecordings(), "the list, and nothing opens after all: " + context.computeOnClient(game -> String.valueOf(game.gui.screen())));
		context.runOnClient(_ -> teseract.replay.OpeningHands.show());
		context.waitTicks(5);
		context.clickScreenButton("gui.cancel");
		context.waitTicks(5);
		check(context.computeOnClient(game -> game.gui.screen() instanceof net.minecraft.client.gui.screens.TitleScreen), "out of a screen that waits for nothing: " + context.computeOnClient(game -> String.valueOf(game.gui.screen())));
	}

	private String holder(String scene) {
		return core.ok("turn_status", "--scene_id", scene).get("holder").getAsString();
	}

	private static void resume(ClientGameTestContext context, String job) {
		JsonObject args = new JsonObject();
		args.addProperty("job_id", job);
		var asked = context.computeOnClient(_ -> teseract.core.Core.client().tool("export_resume", args));
		GameCore.until(context, "the core has heard it", asked::isDone);
		asked.join();
	}

	/** A video of the same recording gets its turn while the user drags a keyframe. */
	private void interrupted(ClientGameTestContext context) {
		hands.shown();
		UUID key = hands.scene().first(Kind.CAMERA).keys().getLast().id();
		float[] at = hands.key(key);
		hands.dragOnly(at[0], at[1], at[0] + 40, at[1]);
		String scene = hands.scene().id().toString();
		JsonObject args = com.google.gson.JsonParser.parseString("{\"scene_ids\": [\"" + scene + "\"]}").getAsJsonObject();
		var asked = context.computeOnClient(_ -> teseract.core.Core.client().tool("export_start", args));
		GameCore.until(context, "the order", asked::isDone);
		String job = asked.join().getAsJsonObject().getAsJsonArray("items").get(0).getAsJsonObject().get("job_id").getAsString();
		EditorHands.pause(1500);
		context.waitTicks(20);
		check(hands.isOpen() && !hands.has("ask/yes"), "not in the middle of a drag");
		hands.drop();
		hands.until("the question", () -> hands.has("ask/yes"));
		shot(context, "ask-same");
		check(hands.look(studio -> studio.scene().first(Kind.CAMERA).key(key).t()) > 4.05, "the drag was not lost");
		EditorHands.pause(800);
		hands.click("ask/no");
		hands.until("later", () -> state(job).equals("paused"));
		hands.window("video");
		hands.click("videos", job + "/resume");
		// Whoever has this window open waits for the video, and is not asked.
		done(context, job);
		hands.until("the editor is back", hands::isOpen);
		hands.shown();
		hands.press(KEY_ESCAPE);
		hands.command(KEY_Z);
		hands.settled();
	}

	private void open(ClientGameTestContext context, UUID id) {
		context.runOnClient(_ -> EditorHands.toRecordings());
		hands.until("the list", hands::isAtRecordings);
		hands.ready();
		hands.click(id.toString());
		hands.click("open");
		hands.until("the editor", hands::isOpen);
		hands.shown();
	}

	/** Nothing is lost or refused without a word. */
	private void care(ClientGameTestContext context) {
		// A file that is no ffmpeg.
		String before = String.valueOf(setting().get("ffmpeg_path"));
		Path wrong = core.data.resolveSibling("ffmpeg.zip");
		write(wrong, "PK\u0003\u0004 and more");
		context.runOnClient(_ -> outside.picks = wrong.toString());
		hands.window("settings");
		hands.click("settings", "pickffmpeg_path");
		still(context);
		context.waitTicks(3);
		shot(context, "care-ffmpeg");
		check(String.valueOf(setting().get("ffmpeg_path")).equals(before), "the old one stays");
		hands.press(KEY_ESCAPE);

		// A number that is too large. There are two videos then.
		hands.click("video");
		hands.until("the window", () -> hands.has("scroll videos"));
		video(context, 1280, 720);
		hands.click("video");
		hands.until("the window again", () -> hands.has("scroll videos"));
		int width = hands.scene().export().width();
		hands.click("video", "width");
		hands.type("99999");
		hands.press(KEY_RETURN);
		check(hands.scene().export().width() == width && String.valueOf(hands.refused()).contains("16384"), "it says what is possible: " + hands.refused());
		shot(context, "care-number");

		// A video that somebody has worked on since.
		JsonObject job = core.ok("exports_list").getAsJsonArray("items").asList().stream().map(one -> one.getAsJsonObject()).filter(one -> one.get("state").getAsString().equals("done")).findFirst().orElseThrow();
		Path file = Path.of(job.getAsJsonArray("output_paths").get(0).getAsString());
		write(file, "something else");
		String id = job.get("id").getAsString();
		more(id);
		hands.until("it is gone from the list", () -> !hands.has(id + "/show"));
		shot(context, "care-kept");
		check(Files.exists(file), "the file is still there");
		// One that nobody has changed goes, and comes back from here.
		String next = hands.ending("/show").replace("/show", "");
		more(next);
		hands.until("the way back", () -> hands.has("restorevideo"));
		hands.click("videos", "restorevideo");
		hands.until("nothing is offered any more", () -> !hands.has("restorevideo"));
		hands.press(KEY_ESCAPE);

		// The core was away, and what it knows now is another thing.
		core.ok("scene_create", "--recording_id", recording.toString(), "--name", "away");
		String away = core.ok("scenes_list", "--recording_id", recording.toString()).getAsJsonArray("items").asList().stream().map(one -> one.getAsJsonObject()).filter(one -> one.get("name").getAsString().equals("away")).findFirst().orElseThrow().get("id").getAsString();
		core.ok("turn_take", "--scene_id", away);
		core.ok("scene_delete", "--scene_id", away);
		hands.window("trash");
		String item = hands.ending("/restore");
		core.kill();
		remove(core.data.resolve("trash").resolve(item.replace("/restore", "")));
		core.connected();
		hands.until("the list is that of the new core", () -> !hands.has(item));
		hands.press(KEY_ESCAPE);

		// The recordings are on a disk that is not there any more.
		context.runOnClient(_ -> EditorHands.toRecordings());
		hands.until("the list", hands::isAtRecordings);
		hands.ready();
		int all = hands.recordings().size();
		Path disk = core.data.resolveSibling("disk"), gone = core.data.resolveSibling("disk away");
		folder(disk);
		context.runOnClient(_ -> outside.picks = disk.toString());
		hands.window("settings");
		hands.click("settings", "pickrecordings_dir");
		hands.until("they have moved", () -> !setting().get("recordings_dir").isJsonNull());
		still(context);
		try {
			Files.move(disk, gone);
		} catch (IOException e) {
			throw new AssertionError(e);
		}
		hands.click("settings", "usualrecordings_dir");
		hands.until("another folder", () -> setting().get("recordings_dir").isJsonNull());
		still(context);
		hands.breath();
		shot(context, "care-disk-settings");
		hands.press(KEY_ESCAPE);
		hands.until("the list is empty", () -> hands.recordings().isEmpty());
		hands.until("and says where they are", () -> hands.has("problem/settings"));
		check(!hands.has("problem/again"), "there is no disk to go back to");
		shot(context, "care-disk");
		try {
			Files.move(gone, disk);
		} catch (IOException e) {
			throw new AssertionError(e);
		}
		// Whoever opens the list again sees that the disk is back.
		hands.press(KEY_ESCAPE);
		context.waitTicks(5);
		hands.press(KEY_F6);
		if (!hands.isAtRecordings()) context.clickScreenButton("teseract.replay.button.recordings");
		hands.until("the list again", hands::isAtRecordings);
		hands.until("one click brings them back", () -> hands.has("problem/again"));
		shot(context, "care-disk-back");
		hands.click("problem/again");
		hands.until("all of them are there", () -> hands.recordings().size() == all && !hands.has("problem/settings"));
		context.runOnClient(_ -> outside.picks = null);
		hands.click(recording.toString());
		hands.click("open");
		hands.until("the editor", hands::isOpen);
		hands.shown();
	}

	private static void folder(Path one) {
		try {
			Files.createDirectories(one);
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	private static void write(Path file, String text) {
		try {
			Files.writeString(file, text);
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	private static void remove(Path folder) {
		try (var all = Files.walk(folder)) {
			for (Path one : all.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(one);
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	private void done(ClientGameTestContext context, String job) {
		try {
			GameCore.until(context, "the video is done", () -> state(job).equals("done"));
		} catch (AssertionError e) {
			shot(context, "not-done");
			throw new AssertionError(e.getMessage() + ": " + core.tool("export_status", "--job_id", job) + ", on the screen " + context.computeOnClient(game -> game.gui.screen() + " " + (game.level != null)), e);
		}
	}

	private String state(String job) {
		return core.tool("export_status", "--job_id", job).get("state").getAsString();
	}

	/** What cannot work says why, and what to do. */
	private void trouble(ClientGameTestContext context) {
		// A scene with one keyframe has no length, and the list and the window say so.
		hands.click("new");
		hands.until("a new scene", () -> hands.look(studio -> studio.scene() != null && studio.scene().tracks().size() == 1 && studio.scene().tracks().getFirst().keys().isEmpty()));
		hands.shown();
		hands.click("put");
		hands.shown();
		hands.window("video");
		shot(context, "trouble-no-length");
		hands.click("start");
		context.waitTicks(10);
		check(hands.isOpen(), "nothing begins");
		noFfmpeg(context, "This computer cannot get it.", "Check the connection.");
		hands.press(KEY_ESCAPE);
	}

	/** Nobody can take the network away from the core here, so this is told as if it came from there. */
	private void noFfmpeg(ClientGameTestContext context, String message, String hint) {
		UUID job = UUID.randomUUID();
		String scene = hands.scene().id().toString();
		context.runOnClient(_ -> WindowHands.news(teseract.link.Json.GSON.fromJson("""
				{"id": "%s", "scene_id": "%s", "name": "one", "requested_by": "human", "drawn_by": "main", "state": "failed", "progress": 0, "frames_done": 0, "frames_total": 240, "output_paths": [],
				 "error": {"error": "ffmpeg_unavailable", "message": "%s", "hint": "%s"}, "created_at": "%s"}""".formatted(job, scene, message, hint, java.time.Instant.now()), teseract.link.Facts.ExportJob.class)));
		hands.until("what can be done", () -> hands.has(job + "/ffmpeg.pick") && hands.has(job + "/ffmpeg.get"));
		shot(context, "no-ffmpeg-" + context.computeOnClient(game -> game.getLanguageManager().getSelected()).substring(0, 2));
		hands.click("videos", job + "/ffmpeg.get");
		check(outside.opened.getLast().startsWith("https://ffmpeg.org/"), "the page is opened: " + outside.opened);
	}

	// ---- pictures of all of them

	private void pictures(ClientGameTestContext context) {
		core.ok("recording_rename", "--recording_id", recording.toString(), "--name", "Evening walk");
		String scene = hands.look(studio -> studio.shelf().scenes().getFirst().id().toString());
		hands.look(studio -> {
			studio.open(UUID.fromString(scene));
			return 0;
		});
		hands.shown();
		core.ok("scene_create", "--recording_id", recording.toString(), "--name", "old idea");
		String old = core.ok("scenes_list", "--recording_id", recording.toString()).getAsJsonArray("items").asList().stream().map(one -> one.getAsJsonObject()).filter(one -> one.get("name").getAsString().equals("old idea")).findFirst().orElseThrow().get("id").getAsString();
		core.ok("turn_take", "--scene_id", old);
		core.ok("scene_delete", "--scene_id", old);
		System.setProperty("teseract.editor.scale", "1");
		try {
			for (String language : List.of("ko_kr", "en_us")) {
				EditorTest.language(context, language);
				for (int[] size : new int[][] {{1280, 720, 1}, {1920, 1080, 1}, {3840, 2160, 2}}) {
					context.getInput().resizeWindow(size[0], size[1]);
					System.setProperty("teseract.editor.scale", Integer.toString(size[2]));
					context.waitTicks(5);
					String prefix = language.substring(0, 2) + "-" + size[1] + "-";
					for (String window : List.of("video", "camera", "trash", "settings", "keys")) {
						hands.window(window);
						hands.to(3, 3);
						context.waitTicks(12);
						hands.cuts();
						context.waitTicks(2);
						Set<String> cut = hands.cuts();
						shot(context, prefix + window);
						if (window.equals("trash")) {
							hands.click("empty");
							hands.to(3, 3);
							context.waitTicks(3);
							shot(context, prefix + "trash-question");
							cut.addAll(hands.cuts());
							hands.press(KEY_ESCAPE);
						}
						float[] area = hands.places().get("scroll " + window);
						if (area != null && !window.equals("trash")) {
							hands.to(area[0] + 3, area[1] + area[3] / 2);
							for (int i = 0; i < 30; i++) context.getInput().scroll(-1);
							context.waitTicks(4);
							shot(context, prefix + window + "-end");
						}
						// Behind the window the editor may shorten names, but nothing in the window is cut.
						Set<String> own = texts(language);
						cut = cut.stream().filter(own::contains).collect(java.util.stream.Collectors.toSet());
						check(cut.isEmpty(), prefix + window + " has no room for " + cut);
						hands.press(KEY_ESCAPE);
					}
				}
			}
			EditorTest.language(context, "ko_kr");
			context.getInput().resizeWindow(1280, 720);
			System.setProperty("teseract.editor.scale", "1");
			context.waitTicks(5);
			hands.window("video");
			// The words of the core for this.
			noFfmpeg(context, "영상 파일을 만드는 프로그램(ffmpeg)을 찾지도 내려받지도 못했어요.", "인터넷 연결을 확인하고 다시 뽑거나, 컴퓨터에 있는 ffmpeg 파일을 설정에서 골라 주세요.");
			hands.press(KEY_ESCAPE);
			hands.window("settings");
			hands.click("settings", "guide");
			hands.press(KEY_ESCAPE);
			hands.until("the guide again", () -> hands.has("guide/next"));
			shot(context, "ko-720-guide");
			hands.compact(true);
			context.waitTicks(5);
			shot(context, "ko-720-guide-compact");
			hands.compact(false);
			// Blender cannot begin at a rate that is not whole.
			hands.click("video");
			hands.until("the window", () -> hands.has("scroll videos"));
			hands.click("video", "fpsown");
			hands.type("29.97");
			hands.press(KEY_RETURN);
			hands.settled();
			check(hands.scene().export().fps() == 29.97, "a rate of 29.97");
			hands.press(KEY_ESCAPE);
			hands.window("camera");
			shot(context, "ko-720-camera-2997");
			hands.press(KEY_ESCAPE);
			hands.click("guide/skip");
			hands.until("it is gone for good", () -> !setting().get("show_onboarding").getAsBoolean() && !hands.has("guide/next"));
			context.runOnClient(_ -> EditorHands.toRecordings());
			hands.until("the list", hands::isAtRecordings);
			hands.window("settings");
			shot(context, "ko-720-settings-in-the-list");
			hands.press(KEY_ESCAPE);
			check(hands.isAtRecordings(), "only the window is closed");
			hands.click(recording.toString());
			hands.click("open");
			hands.until("the editor", hands::isOpen);
			hands.shown();
		} finally {
			System.clearProperty("teseract.editor.scale");
			context.getInput().resizeWindow(1920, 1080);
		}
	}

	/** The words of the windows in this language. Names of scenes and paths are not among them. */
	private static Set<String> texts(String language) {
		try (var in = WindowsTest.class.getResourceAsStream("/assets/teseract-editor/lang/" + language + ".json")) {
			JsonObject all = com.google.gson.JsonParser.parseString(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
			return all.entrySet().stream().filter(one -> one.getKey().matches("teseract\\.editor\\.(video|videos|camera|trash|settings|keys|window|deleted)\\..*|teseract\\.editor\\.videos")).map(one -> one.getValue().getAsString()).collect(java.util.stream.Collectors.toSet());
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}
}
