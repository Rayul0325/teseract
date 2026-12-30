package teseract.test;

import static com.mojang.blaze3d.platform.InputConstants.*;
import static teseract.test.EditorTest.check;
import static teseract.test.EditorTest.say;
import static teseract.test.EditorTest.shot;

import java.nio.file.Path;
import java.util.Locale;
import java.util.UUID;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import teseract.editor.EditorHands;

/** The keys that editors know from other programs, pressed for real. A part of {@link EditorTest}. */
final class EditorShuttle {
	private final ClientGameTestContext context;
	private final EditorHands hands;
	private final RealCore core;
	private final UUID recording;
	private final Path pictures;

	EditorShuttle(ClientGameTestContext context, EditorHands hands, RealCore core, UUID recording, Path pictures) {
		this.context = context;
		this.hands = hands;
		this.core = core;
		this.recording = recording;
		this.pictures = pictures;
	}

	private double time() {
		return hands.look(studio -> studio.clock().time());
	}

	/** How much of the lower part of the editor's picture is not land. The meadow has more green than blue, and the sky does not. */
	private static double sky(Path file) {
		try {
			var image = javax.imageio.ImageIO.read(file.toFile());
			int blue = 0, all = 0;
			for (int y = 640; y < 800; y += 4) for (int x = 320; x < 1580; x += 4) {
				int color = image.getRGB(x, y);
				all++;
				if ((color & 255) > (color >> 8 & 255)) blue++;
			}
			return (double) blue / all;
		} catch (java.io.IOException e) {
			throw new AssertionError(e);
		}
	}

	/** 0 at rest. */
	private double rate() {
		return hands.look(studio -> studio.clock().isPlaying() ? studio.clock().rate() : 0.0);
	}

	/** To the very moment. On the ruler a click is only as exact as a pixel. */
	private void go(double t) {
		hands.look(studio -> {
			studio.go(t);
			return 0;
		});
		hands.shown();
	}

	private void with(int modifier, int key) {
		context.getInput().holdKey(modifier);
		hands.press(key);
		context.getInput().releaseKey(modifier);
		context.waitTick();
	}

	private void at(double t, String what) {
		check(Math.abs(time() - t) < 0.01, what + ": at " + time() + ", not " + t);
	}

	void keys() {
		String scene = core.ok("scene_create", "--recording_id", recording.toString()).get("id").getAsString();
		core.ok("turn_take", "--scene_id", scene);
		var eye = core.ok("summary_at", "--recording_id", recording.toString(), "--tick", "60").getAsJsonObject("recorder").getAsJsonArray("eye_pos");
		double x = eye.get(0).getAsDouble(), y = eye.get(1).getAsDouble(), z = eye.get(2).getAsDouble();
		String camera = core.ok("track_add", "--scene_id", scene, "--kind", "camera").get("track_id").getAsString();
		StringBuilder all = new StringBuilder();
		double[][] places = {{0, 6, 9, 2, 88}, {5, -2, 8, 3, 84}, {10, -9, 8, -2, 78}, {16, -16, 9, -4, 76}};
		for (double[] one : places) all.append(all.isEmpty() ? "" : ", ").append(String.format(Locale.ROOT, "{\"track_id\": \"%s\", \"t\": %s, \"value\": {\"pos\": [%s, %s, %s], \"yaw\": %s, \"pitch\": 12}}", camera, one[0], x + one[1], y + one[2], z + one[3], one[4]));
		core.ok("keyframes_set_bulk", "--scene_id", scene, "--keyframes", "[" + all + "]");
		core.ok("turn_release", "--scene_id", scene);
		hands.look(studio -> {
			studio.open(UUID.fromString(scene));
			return 0;
		});
		hands.shown();
		double length = hands.look(studio -> studio.axis().length());
		say("shuttle: the recording is %.1f s long", length);

		// J, K and L.
		go(4);
		hands.shown();
		for (double wanted : new double[] {1, 2, 4}) {
			hands.press(KEY_L);
			check(rate() == wanted, "L: " + rate() + ", not " + wanted);
		}
		for (double wanted : new double[] {2, 1, -1, -2}) {
			hands.press(KEY_J);
			check(rate() == wanted, "J: " + rate() + ", not " + wanted);
		}
		hands.press(KEY_K);
		check(rate() == 0, "K stops");
		double stood = time();
		hands.press(KEY_K);
		context.waitTicks(3);
		check(rate() == 0 && time() == stood, "K only stops");
		hands.press(KEY_SPACE);
		check(rate() == 1, "Space plays");
		hands.press(KEY_SPACE);
		check(rate() == 0, "and stops");
		with(KEY_LSHIFT, KEY_L);
		check(rate() == 0.25, "Shift+L: " + rate());
		with(KEY_LSHIFT, KEY_J);
		check(rate() == -0.25, "Shift+J: " + rate());
		hands.press(KEY_K);

		// K held: one frame for a press, and slowly on while both are held.
		go(4);
		context.getInput().holdKey(KEY_K);
		context.waitTick();
		hands.press(KEY_L);
		context.waitTicks(3);
		at(4 + 1 / 60.0, "K and L, once");
		hands.press(KEY_J);
		context.waitTicks(3);
		at(4, "K and J, once");
		context.getInput().holdKey(KEY_J);
		context.waitTicks(12);
		check(rate() == -0.25, "K and J held: " + rate());
		context.getInput().releaseKey(KEY_J);
		context.waitTicks(2);
		check(rate() == 0 && time() < 4, "it goes on without them: " + rate() + " at " + time());
		// Another window comes to the front while both are held.
		go(4);
		context.getInput().holdKey(KEY_J);
		context.waitTicks(12);
		check(rate() == -0.25, "K and J held once more: " + rate());
		System.setProperty("teseract.test.away", "true");
		context.waitTicks(2);
		double left = time();
		check(rate() == 0, "it goes on though nobody is here: " + rate());
		System.clearProperty("teseract.test.away");
		context.waitTicks(12);
		check(rate() == 0 && time() == left, "it begins again by itself");
		context.getInput().releaseKey(KEY_J);
		context.getInput().releaseKey(KEY_K);
		context.waitTick();

		// Whoever writes, writes.
		hands.press(KEY_HOME);
		double begins = time();
		hands.look(studio -> {
			studio.picks().clear();
			return 0;
		});
		context.waitTicks(2);
		hands.click("scenename");
		for (int key : new int[] {KEY_J, KEY_K, KEY_L}) hands.press(key);
		hands.type("jkl");
		check(rate() == 0 && time() == begins, "a letter plays: " + rate());
		hands.press(KEY_RETURN);
		hands.settled();
		check(hands.scene().name().contains("jkl"), "the letters are not in the name: " + hands.scene().name());

		// Frames, the ends of the video, markers.
		go(4);
		with(KEY_LSHIFT, KEY_RIGHT);
		at(4 + 5 / 60.0, "five frames on");
		with(KEY_LSHIFT, KEY_LEFT);
		at(4, "and back");
		hands.press(KEY_LEFT);
		at(4 - 1 / 60.0, "one frame back");
		with(KEY_LSHIFT, KEY_PERIOD);
		at(5 - 1 / 60.0, "a second on");
		hands.press(KEY_UP);
		at(0, "the keyframe before");
		go(2);
		hands.press(KEY_I);
		go(7);
		hands.press(KEY_O);
		hands.settled();
		go(4);
		with(KEY_LSHIFT, KEY_I);
		at(2, "to where the video begins");
		with(KEY_LSHIFT, KEY_O);
		at(7, "to where it ends");
		context.getInput().holdKey(KEY_LALT);
		hands.press(KEY_I);
		context.getInput().releaseKey(KEY_LALT);
		hands.settled();
		check(hands.scene().in() == null && hands.scene().out() != null, "Alt+I clears the beginning alone");
		context.getInput().holdControl();
		with(KEY_LSHIFT, KEY_X);
		context.getInput().releaseControl();
		hands.settled();
		check(hands.scene().in() == null && hands.scene().out() == null, "Ctrl+Shift+X clears both");
		hands.press(KEY_HOME);
		with(KEY_LSHIFT, KEY_M);
		double first = time();
		with(KEY_LSHIFT, KEY_M);
		double second = time();
		check(first > 0 && second > first, "the next marker: " + first + ", " + second);
		context.getInput().holdControl();
		with(KEY_LSHIFT, KEY_M);
		context.getInput().releaseControl();
		at(first, "the marker before");
		hands.press(KEY_EQUALS);
		check(!hands.look(studio -> studio.axis().isWhole()), "closer");
		hands.press(KEY_BACKSLASH);
		check(hands.look(studio -> studio.axis().isWhole()), "all of it");
		hands.command(KEY_M);
		context.waitTicks(3);
		check(hands.isOpen() && "video".equals(context.computeOnClient(game -> game.gui.screen() instanceof teseract.editor.EditorScreen screen ? screen.window() : null)), "the window for a video");
		hands.press(KEY_ESCAPE);

		// How it looks backward.
		for (double[] one : new double[][] {{-1, 60}, {-4, 30}, {-0.25, 40}}) {
			go(Math.min(14, length - 1));
			hands.shown();
			if (one[0] == -0.25) with(KEY_LSHIFT, KEY_J);
			else for (int i = 0; i < (one[0] == -4 ? 3 : 1); i++) hands.press(KEY_J);
			check(rate() == one[0], "backward: " + rate());
			context.waitTicks(4);
			EditorHands.Watched seen = hands.watch((int) one[1]);
			say("shuttle %s×: %.2f s of video in %.2f s, %d worlds, %.1f in a second, for which the picture stood %.0f ms each; a frame took %.1f ms in the middle, %.1f ms for the slowest twentieth, %.1f ms at most, %d frames", one[0], seen.video(), seen.real(), seen.leaps(), seen.leaps() / seen.real(), 1000 * seen.waited() / Math.max(1, seen.leaps()), seen.part(0.5), seen.part(0.95), seen.part(1), seen.frames().length);
			check(Math.abs(seen.video() - one[0] * seen.real()) < 0.15 * Math.abs(one[0]) * seen.real() + 0.1, "the time goes back evenly: " + seen.video() + " in " + seen.real());
			check(seen.leaps() > 0, "the world never follows");
			if (one[0] == -1) for (int i = 0; i < 12; i++) {
				Path file = pictures.resolve("back-" + i + ".png");
				shot(context, file);
				check(sky(file) < 0.1, "there is no land on the picture " + file + ": " + sky(file));
			}
			hands.press(KEY_K);
			hands.shown();
			if (one[0] == -1) shot(context, pictures.resolve("back-stopped.png"));
		}
		go(1);
		hands.shown();
		hands.press(KEY_J);
		hands.press(KEY_J);
		hands.press(KEY_J);
		hands.until("the beginning", () -> rate() == 0);
		at(0, "it stops at the beginning");
		hands.shown();

		// The same without the editor. The keys that fly go on flying.
		go(6);
		hands.press(KEY_F1);
		context.waitTicks(3);
		check(hands.isInside(), "in the recording");
		hands.press(KEY_J);
		check(rate() == -1, "J in there: " + rate());
		EditorHands.Watched there = hands.watch(20);
		check(there.leaps() == 0 && there.video() < -0.5, "without the editor nothing hides a leap: " + there.leaps());
		shot(context, pictures.resolve("back-inside.png"));
		hands.press(KEY_K);
		hands.press(KEY_L);
		check(rate() == 1, "L in there: " + rate());
		hands.press(KEY_K);
		go(3);
		hands.press(KEY_I);
		context.waitTicks(2);
		shot(context, pictures.resolve("inside-in.png"));
		hands.press(KEY_F1);
		hands.until("the editor", hands::isOpen);
		hands.settled();
		check(hands.scene().in() != null && Math.abs(hands.scene().in() - 3) < 0.02, "I in there: " + hands.scene().in());
		hands.window("keys");
		shot(context, pictures.resolve("keys.png"));
		hands.press(KEY_ESCAPE);
	}
}
