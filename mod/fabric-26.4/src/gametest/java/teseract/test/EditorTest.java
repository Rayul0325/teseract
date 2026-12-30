package teseract.test;

import static com.mojang.blaze3d.platform.InputConstants.*;

import com.google.gson.JsonObject;
import com.mojang.blaze3d.systems.RenderSystem;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.levelgen.Heightmap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import teseract.editor.EditorHands;
import teseract.editor.Studio;
import teseract.editor.model.Kind;
import teseract.editor.model.Scene;
import teseract.editor.model.Scene.Key;
import teseract.editor.model.Scene.Track;
import teseract.editor.model.Way;
import teseract.record.RecordKeys;
import teseract.record.Recording;

/** The editor with the real core, used with the mouse and the keys. */
public final class EditorTest implements FabricClientGameTest {
	private static final Logger LOG = LoggerFactory.getLogger("teseract-test");
	private static final Path PICTURES = CameraTest.PICTURES.resolve("editor");

	private EditorHands hands;
	private RealCore core;
	private UUID recording, short_;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (Only.leavesOut(EditorTest.class)) return;
		if (!RealCore.isThere()) {
			LOG.warn("RESULT {} editor: NOT CHECKED, there is no real core", ReplayTest.GRAPHICS);
			return;
		}
		hands = new EditorHands(context);
		int[] before = context.computeOnClient(game -> new int[] {game.getWindow().getWidth(), game.getWindow().getHeight()});
		language(context, "en_us");
		try (RealCore core = new RealCore(context, Film.setting())) {
			this.core = core;
			recording = record(context);
			context.getInput().resizeWindow(1920, 1080);
			open(context);
			check(hands.scene().tracks().size() == 1 && hands.scene().tracks().getFirst().kind() == Kind.CAMERA, "the first scene has a track for the camera");
			part("keyframes", () -> keyframes(context));
			part("shuttle", () -> new EditorShuttle(context, hands, core, recording, PICTURES).keys());
			part("views", () -> views(context));
			part("flight", () -> flight(context));
			part("lines", () -> lines(context));
			part("attempts", () -> attempts(context));
			part("path", () -> path(context));
			part("cameras", () -> cameras(context));
			part("bending", () -> bending(context));
			part("lean", () -> lean(context));
			part("tracks", () -> tracks(context));
			part("sliders", () -> {
				newScene();
				new EditorLooks(context, hands, PICTURES).sliders();
			});
			part("looks", () -> {
				newScene();
				new EditorLooks(context, hands, PICTURES).looks();
			});
			part("rows", () -> rows(context));
			part("many", () -> many(context));
			part("hiding", () -> {
				newScene();
				new EditorHide(context, hands, core, PICTURES).hiding();
			});
			part("folds", () -> {
				try {
					new EditorHide(context, hands, core, PICTURES).folds();
				} catch (java.io.IOException e) {
					throw new java.io.UncheckedIOException(e);
				}
			});
			part("values", () -> {
				newScene();
				new EditorHide(context, hands, core, PICTURES).values();
			});
			part("adding", () -> adding(context));
			part("longer", () -> longer(context));
			part("steps", () -> steps(context));
			part("players", () -> players(context));
			part("markers", () -> markers(context));
			part("newer", () -> newer(context));
			part("turns", () -> turns(context));
			part("lost", () -> lost(context));
			part("scenes", () -> scenes(context));
			part("whole", () -> whole(context));
			part("sizes", () -> sizes(context));
			part("library", () -> library(context));
			part("settings", () -> new EditorAway(context, hands, core, PICTURES).settings());
			part("inside", () -> new EditorAway(context, hands, core, PICTURES).inside());
			part("given", () -> given(context));
			part("out", () -> out(context));
			part("again", () -> again(context));
			part("cost", () -> cost(context));
			part("pictures", () -> new EditorPictures(context, hands, core, recording, PICTURES).take());
			part("graph", () -> new EditorPictures(context, hands, core, recording, PICTURES).graph());
			if (Only.names(EditorTest.class, "curves")) part("curves", () -> new EditorPictures(context, hands, core, recording, PICTURES).curves());
			if (Only.names(EditorTest.class, "gallery")) part("gallery", () -> new EditorPictures(context, hands, core, recording, PICTURES).gallery());
			part("two", () -> two(context));
			part("version", () -> otherVersion(context));
			part("gone", () -> gone(context));
			part("world", () -> world(context));
			part("quit", () -> quit(context));
			part("plain", () -> plain(context));
			check(EditorHands.complaints() == 0, "Dear ImGui complained " + EditorHands.complaints() + " times");
			if (hands.isOpen()) context.runOnClient(_ -> EditorHands.close());
			context.waitTicks(5);
		} finally {
			language(context, "en_us");
			context.getInput().resizeWindow(before[0], before[1]);
		}
	}

	private static void part(String name, Runnable test) {
		if (Only.leavesOut(EditorTest.class, name)) return;
		long since = System.nanoTime();
		test.run();
		say("%s: fine after %d s", name, (System.nanoTime() - since) / 1_000_000_000);
	}

	static void check(boolean fine, String what) {
		if (!fine) throw new AssertionError(what);
	}

	static void say(String text, Object... with) {
		LOG.info("RESULT {} editor {}", ReplayTest.GRAPHICS, String.format(Locale.ROOT, text, with));
	}

	static void language(ClientGameTestContext context, String code) {
		if (context.computeOnClient(game -> game.getLanguageManager().getSelected().equals(code))) return;
		var done = context.computeOnClient(game -> {
			game.getLanguageManager().setSelected(code);
			game.options.languageCode = code;
			return game.reloadResourcePacks();
		});
		GameCore.until(context, "the language", done::isDone);
		GameCore.until(context, "the game is there again", () -> context.computeOnClient(game -> game.gui.overlay() == null));
	}

	static void shot(ClientGameTestContext context, Path file) {
		context.waitTicks(2);
		var done = new java.util.concurrent.CompletableFuture<Void>();
		context.runOnClient(game -> Screenshot.takeScreenshot(game.gameRenderer.mainRenderTarget(), image -> {
			try (image) {
				Files.createDirectories(file.getParent());
				image.writeToFile(file);
				done.complete(null);
			} catch (java.io.IOException e) {
				done.completeExceptionally(e);
			}
		}));
		GameCore.until(context, "the picture " + file, done::isDone);
		done.join();
	}

	/** Some more recordings with other pictures, to see how a full list looks. */
	private static void gallery(ClientGameTestContext context, TestSingleplayerContext world, String spot) {
		int[][] looks = {{1000, 150, 4}, {6000, 250, 12}, {13000, 40, 2}, {23200, 300, 0}, {17500, 120, -10}, {9000, 200, 20}, {12400, 330, 5}, {5000, 80, 30}};
		for (int[] look : looks) {
			world.getServer().runCommand("time set " + look[0]);
			world.getServer().runCommand("tp @a " + spot + " " + look[1] + " " + look[2]);
			context.waitTicks(20);
			context.getInput().pressKey(RecordKeys.START);
			context.waitTicks(55);
			context.getInput().pressKey(RecordKeys.START);
			context.waitTicks(10);
		}
		world.getServer().runCommand("time set 11800");
		world.getServer().runCommand("tp @a " + spot + " 80 6");
		context.waitTicks(20);
	}

	/** A walk over real land in the evening, with animals. */
	private UUID record(ClientGameTestContext context) {
		UUID id;
		context.runOnClient(game -> game.options.renderDistance().set(10));
		try (TestSingleplayerContext world = context.worldBuilder().setUseConsistentSettings(false).adjustSettings(settings -> {
			settings.setSeed("teseract");
			settings.setAllowCommands(true);
		}).create()) {
			String spot = world.getServer().computeOnServer(server -> {
				ServerLevel level = server.overworld();
				var found = level.findClosestBiome3d(one -> one.is(Biomes.MEADOW), BlockPos.ZERO, 6400, 32, 64);
				BlockPos at = found == null ? BlockPos.ZERO : found.getFirst();
				level.getChunk(at.getX() >> 4, at.getZ() >> 4);
				return at.getX() + " " + (level.getHeight(Heightmap.Types.WORLD_SURFACE, at.getX(), at.getZ()) + 1) + " " + at.getZ();
			});
			for (String command : List.of("gamemode creative @a", "gamerule advance_time false", "gamerule advance_weather false", "weather clear", "time set 11800", "tp @a " + spot + " 80 6")) world.getServer().runCommand(command);
			context.waitTicks(40);
			world.getConnection().waitForChunksRender(false, 2400);
			for (int i = 0; i < 9; i++) world.getServer().runCommand("execute at @p positioned ~" + (-10 - i * 2) + " ~ ~" + (i % 3 * 5 - 4) + " positioned over world_surface run summon minecraft:" + List.of("sheep", "horse", "cow").get(i % 3) + " ~ ~ ~");
			world.getServer().runCommand("execute at @p positioned ~-14 ~ ~3 positioned over world_surface run summon minecraft:villager ~ ~ ~ {CustomName:\"Jihye\"}");
			context.waitTicks(20);
			if (Only.names(EditorTest.class, "gallery")) gallery(context, world, spot);
			// Where somebody just plays, F1 is the game's.
			for (boolean hidden : new boolean[] {true, false}) {
				context.getInput().pressKey(KEY_F1);
				context.waitTicks(2);
				check(context.computeOnClient(game -> game.gui.hud.isHidden() && game.gui.screen() == null) == hidden, "F1 is not the game's in a world");
			}
			context.getInput().pressKey(RecordKeys.START);
			id = context.computeOnClient(_ -> Recording.id());
			context.getInput().holdKey(options -> options.keyUp);
			for (int i = 0; i < 480; i++) {
				context.getInput().lookAt((float) (80 + 14 * Math.sin(i / 60.0)), 6);
				if (i % 24 == 0) context.getInput().pressKey(options -> options.keyJump);
				if (i == 160 || i == 340) context.getInput().pressKey(RecordKeys.MARKER);
				context.waitTick();
			}
			context.getInput().releaseKey(options -> options.keyUp);
			context.getInput().pressKey(RecordKeys.START);
			context.getInput().pressKey(RecordKeys.START);
			context.waitTicks(40);
			short_ = context.computeOnClient(_ -> Recording.id());
			context.getInput().pressKey(RecordKeys.START);
			// With the key, in the middle of a game, for the first time in it.
			long since = System.nanoTime();
			hands.press(KEY_F6);
			hands.until("the list, with the key", hands::isAtRecordings);
			hands.ready();
			say("the first time in a game: %d ms from the key until the list is there, with writing and loading the native file; the letters took %d ms", (System.nanoTime() - since) / 1_000_000, EditorHands.fontNanos() / 1_000_000);
			hands.press(KEY_ESCAPE);
			check(context.computeOnClient(game -> game.gui.screen() == null && game.level != null), "back in the game");
		}
		GameCore.until(context, "the recording is saved", () -> core.ok("recording_info", "--recording_id", id.toString()).get("state").getAsString().equals("finished"));
		check(EditorHands.hasPicture(id), "it got a picture while it was made");
		say("the picture of a recording: the game waited so many ms for drawing and asking, and at last for the slowest copy: %s", EditorHands.pictureMillis());
		core.ok("recording_rename", "--recording_id", id.toString(), "--name", "Evening walk");
		GameCore.until(context, "the short one is saved", () -> core.ok("recording_info", "--recording_id", short_.toString()).get("state").getAsString().equals("finished"));
		core.ok("recording_rename", "--recording_id", short_.toString(), "--name", "Short one");
		return id;
	}

	/** From the title screen with the button, as a user comes in. */
	private void open(ClientGameTestContext context) {
		GameCore.until(context, "the title screen", () -> context.computeOnClient(game -> game.gui.screen() instanceof TitleScreen));
		long[] times = new long[2];
		times[0] = System.nanoTime();
		context.clickScreenButton("teseract.replay.button.recordings");
		hands.until("the list", hands::isAtRecordings);
		hands.ready();
		say("the list of recordings: %d ms from the click", (System.nanoTime() - times[0]) / 1_000_000);
		check(hands.recordings().stream().anyMatch(one -> one.id().equals(recording)), "the recording is in the list");
		hands.click(recording.toString());
		times[1] = System.nanoTime();
		hands.click("open");
		hands.until("the editor", hands::isOpen);
		hands.settled();
		say("the editor: %d ms from the click until the scene is there", (System.nanoTime() - times[1]) / 1_000_000);
		hands.shown();
	}

	// ---- keyframes

	private List<Double> camera() {
		return hands.times(Kind.CAMERA);
	}

	private void near(List<Double> wanted, List<Double> times, String what) {
		boolean fine = wanted.size() == times.size();
		for (int i = 0; fine && i < wanted.size(); i++) fine = Math.abs(wanted.get(i) - times.get(i)) < 0.06;
		check(fine, what + ": " + times + " instead of " + wanted);
	}

	private JsonObject told() {
		return core.ok("scene_get", "--scene_id", hands.scene().id().toString());
	}

	/** Three keyframes by flying, moved, undone, done again, picked in a box, copied, changed by dragging and typing. */
	private void keyframes(ClientGameTestContext context) {
		double[] at = {1, 4, 8};
		for (int i = 0; i < 3; i++) {
			hands.go(at[i]);
			hands.fly(90 * (i - 1), 30, KEY_W, 12);
			check(hands.look(Studio::view) == Studio.View.FREE && !hands.isFlying(), "flying ends with the mouse");
			var flight = hands.look(studio -> studio.replay().viewer().flight());
			hands.press(KEY_C);
			hands.settled();
			Track track = Objects.requireNonNull(hands.scene().first(Kind.CAMERA));
			Key key = Objects.requireNonNull(track.keys().stream().filter(one -> Math.abs(one.t() - hands.look(studio -> studio.clock().time())) < 1e-6).findFirst().orElse(null), "a keyframe at the playhead");
			check(Math.abs(key.value().get(0) - flight.x()) < 0.001 && Math.abs(key.value().get(1) - flight.y()) < 0.001 && Math.abs(key.value().get(3) - flight.yaw()) < 0.01, "where the camera was: " + key + ", not " + flight.x() + " " + flight.y() + " " + flight.yaw());
			hands.breath();
		}
		near(List.of(1.0, 4.0, 8.0), camera(), "three keyframes");
		check(hands.turn().equals("I am editing"), "my turn: " + hands.turn());

		// Moved with the mouse, as one step.
		int steps = hands.scene().history().size();
		UUID second = hands.scene().first(Kind.CAMERA).keys().get(1).id();
		float[] from = hands.key(second), to = hands.ruler(5.5);
		hands.dragOnly(from[0], from[1], to[0], from[1]);
		near(List.of(1.0, 5.5, 8.0), camera(), "while it is dragged");
		check(told().getAsJsonArray("history").size() == steps, "nothing is sent while it is dragged");
		hands.drop();
		hands.settled();
		near(List.of(1.0, 5.5, 8.0), camera(), "moved");
		check(hands.scene().history().size() == steps + 1, "one step for one drag");
		hands.breath();
		hands.command(KEY_Z);
		hands.settled();
		near(List.of(1.0, 4.0, 8.0), camera(), "undone");
		context.getInput().holdShift();
		hands.command(KEY_Z);
		context.getInput().releaseShift();
		hands.settled();
		near(List.of(1.0, 5.5, 8.0), camera(), "done again");
		// A drag that is given up.
		from = hands.key(second);
		hands.dragOnly(from[0], from[1], from[0] + 200, from[1]);
		hands.press(KEY_ESCAPE);
		hands.drop();
		hands.settled();
		near(List.of(1.0, 5.5, 8.0), camera(), "given up");

		// All in a box, copied and pasted.
		float[] lanes = hands.lanes();
		hands.drag(hands.ruler(0.4)[0], lanes[3] + 4, hands.ruler(8.5)[0], lanes[3] + lanes[5] - 4);
		check(hands.look(studio -> studio.picks().keys().size()) == 3, "three are picked in the box");
		hands.command(KEY_C);
		hands.go(11);
		hands.breath();
		hands.command(KEY_V);
		hands.settled();
		near(List.of(1.0, 5.5, 8.0, 11.0, 15.5, 18.0), camera(), "pasted");
		hands.until("the pasted ones are picked", () -> hands.look(studio -> studio.picks().keys().size()) == 3);
		// With shift one less, and the others go together.
		UUID last = hands.scene().first(Kind.CAMERA).keys().get(5).id();
		float[] there = hands.key(last);
		context.getInput().holdShift();
		hands.clickAt(there[0], there[1], 1);
		context.getInput().releaseShift();
		check(hands.look(studio -> studio.picks().keys().size()) == 2, "shift takes one away");
		hands.breath();
		hands.press(KEY_DELETE);
		hands.settled();
		near(List.of(1.0, 5.5, 8.0, 18.0), camera(), "two are deleted");
		hands.breath();
		hands.command(KEY_Z);
		hands.settled();
		near(List.of(1.0, 5.5, 8.0, 11.0, 15.5, 18.0), camera(), "one undo brings both back");
		hands.breath();
		hands.command(KEY_Z);
		hands.settled();
		near(List.of(1.0, 5.5, 8.0), camera(), "and one more takes the paste back");

		// Numbers.
		from = hands.key(second);
		hands.clickAt(from[0], from[1], 1);
		hands.breath();
		double y = hands.scene().first(Kind.CAMERA).key(second).value().get(1);
		float[] field = hands.field("v1");
		hands.drag(field[0] + 20, field[1] + 10, field[0] + 20 + 40 * hands.scale(), field[1] + 10);
		hands.settled();
		double higher = hands.scene().first(Kind.CAMERA).key(second).value().get(1);
		check(Math.abs(higher - y - 2) < 0.02, "dragged 40 pixels: " + y + " to " + higher);
		hands.breath();
		hands.click("v1");
		hands.type("100.5");
		hands.press(KEY_RETURN);
		hands.settled();
		check(hands.scene().first(Kind.CAMERA).key(second).value().get(1) == 100.5, "typed");
		hands.click("t");
		hands.type("6");
		hands.press(KEY_RETURN);
		hands.settled();
		near(List.of(1.0, 6.0, 8.0), camera(), "the time is typed");

		// The way, and a curve by hand.
		for (Way way : List.of(Way.LINEAR, Way.HOLD, Way.HERMITE)) {
			hands.breath();
			hands.click("way" + way);
			hands.settled();
			check(hands.scene().first(Kind.CAMERA).key(second).way() == way, "the way " + way);
		}
		Key bent = hands.scene().first(Kind.CAMERA).key(second);
		// A camera shows its speed first. Up is faster, and sideways the handle reaches farther. The path stays.
		hands.until("the graph of the core", () -> hands.has("handle1"));
		hands.breath();
		float[] handle = hands.field("handle1");
		hands.drag(handle[0] + handle[2] / 2, handle[1] + handle[3] / 2, handle[0] + handle[2] / 2 + 40, handle[1] - 20);
		hands.settled();
		Key fast = hands.scene().first(Kind.CAMERA).key(second);
		check(fast.ease().paceOut() != null && fast.ease().reachOut() != null && fast.ease().reachOut() > 0.34, "the speed was pulled: " + fast);
		check(fast.value().equals(bent.value()) && java.util.Objects.equals(fast.out(), bent.out()) && fast.way() == bent.way(), "the path is as it was: " + bent + " " + fast);

		// One value of it: up and down bends the path.
		hands.breath();
		hands.click("curve1");
		hands.until("the graph of x", () -> hands.has("handle1"));
		hands.breath();
		handle = hands.field("handle1");
		hands.drag(handle[0] + handle[2] / 2, handle[1] + handle[3] / 2, handle[0] + handle[2] / 2, handle[1] - 30);
		hands.settled();
		check(hands.scene().first(Kind.CAMERA).key(second).out() != null && hands.scene().first(Kind.CAMERA).key(second).out().get(0) != 0, "the handle was pulled: " + hands.scene().first(Kind.CAMERA).key(second));

		// The same as a number: one step for one drag, and none if it is given up.
		hands.breath();
		int slopes = told().get("history_count").getAsInt();
		float[] slope = hands.field("slope1");
		hands.drag(slope[0] + slope[2] / 2, slope[1] + 8, slope[0] + slope[2] / 2 + 60, slope[1] + 8);
		hands.settled();
		check(told().get("history_count").getAsInt() == slopes + 1, "one step for a slope that was dragged, not " + (told().get("history_count").getAsInt() - slopes));
		var kept = hands.scene().first(Kind.CAMERA).key(second).out();
		for (String what : List.of("slope1", "handle1")) {
			hands.breath();
			float[] at0 = hands.field(what);
			hands.dragOnly(at0[0] + at0[2] / 2, at0[1] + at0[3] / 2, at0[0] + at0[2] / 2 + 50, at0[1] + at0[3] / 2 + 20);
			hands.press(KEY_ESCAPE);
			hands.drop();
			hands.settled();
			check(told().get("history_count").getAsInt() == slopes + 1 && kept.equals(hands.scene().first(Kind.CAMERA).key(second).out()), "given up: " + what);
		}

		// The ready-made shapes, each one step. The last one takes back what was chosen.
		for (teseract.editor.model.Ease.Shape shape : List.of(teseract.editor.model.Ease.Shape.GENTLE, teseract.editor.model.Ease.Shape.EVEN, teseract.editor.model.Ease.Shape.AUTO)) {
			int before0 = told().get("history_count").getAsInt();
			hands.breath();
			hands.click("shape" + shape);
			hands.settled();
			Double pace = hands.scene().first(Kind.CAMERA).key(second).ease().paceOut();
			check(told().get("history_count").getAsInt() == before0 + 1, "one step for the shape " + shape);
			check(java.util.Objects.equals(pace, switch (shape) {
				case GENTLE -> 0.0;
				case EVEN -> 1.0;
				default -> null;
			}), "the shape " + shape + " leaves with " + pace);
		}

		// Range, markers and leaps.
		hands.go(2);
		hands.press(KEY_I);
		hands.go(7);
		hands.press(KEY_O);
		hands.settled();
		check(Math.abs(hands.scene().in() - 2) < 0.02 && Math.abs(hands.scene().out() - 7) < 0.02, "in and out: " + hands.scene().in() + " " + hands.scene().out());
		check(hands.look(studio -> studio.markers().size()) == 2, "the markers of the recording");
		hands.press(KEY_M);
		hands.until("a third marker", () -> hands.look(studio -> studio.markers().values().stream().filter(some -> !some.isEmpty()).count()) == 3);
		hands.press(KEY_UP);
		check(Math.abs(hands.look(studio -> studio.clock().time()) - 6) < 0.02, "the keyframe before");
		hands.press(KEY_RIGHT);
		check(Math.abs(hands.look(studio -> studio.clock().time()) - 6 - 1 / 60.0) < 1e-3, "one frame on");
		// Playing shows the scene and stops at the end.
		hands.press(KEY_SPACE);
		check(hands.look(studio -> studio.clock().isPlaying() && studio.view() == Studio.View.SCENE), "it plays what the scene shows");
		hands.until("the end of the video", () -> !hands.look(studio -> studio.clock().isPlaying()));
		check(Math.abs(hands.look(studio -> studio.clock().time()) - 7) < 0.02, "it stops at the end");
		// Watched four times as fast.
		hands.press(KEY_HOME);
		hands.shown();
		hands.press(KEY_RBRACKET);
		hands.press(KEY_RBRACKET);
		check(hands.look(Studio::pace) == 4, "four times as fast");
		long since = System.nanoTime();
		hands.press(KEY_SPACE);
		hands.until("the end again", () -> !hands.look(studio -> studio.clock().isPlaying()));
		say("5 seconds of video watched four times as fast took %.2f s", (System.nanoTime() - since) / 1e9);
		hands.click("pace");
		hands.item(2);
		check(hands.look(Studio::pace) == 1, "as fast as the video");
		shot(context, PICTURES.resolveSibling("editor-work").resolve("keyframes.png"));

		// The start and the end that were set can be cleared again.
		float[] ruler = hands.ruler(3);
		hands.clickAt(ruler[0], ruler[1], 3);
		hands.item(2);
		hands.settled();
		check(hands.scene().in() == null && hands.scene().out() == null, "cleared: " + hands.scene().in() + " " + hands.scene().out());

		// The keyframe whose curve is held goes away, and another one gets the same handles before anybody lets go.
		UUID first = hands.scene().first(Kind.CAMERA).keys().getFirst().id();
		pick(first);
		hands.click("wayHERMITE");
		hands.settled();
		pick(second);
		hands.settled();
		var before = hands.scene().first(Kind.CAMERA).key(first);
		hands.breath();
		float[] end = hands.field("handle1");
		hands.dragOnly(end[0] + end[2] / 2, end[1] + end[3] / 2, end[0] + end[2] / 2, end[1] + 30);
		hands.look(studio -> {
			studio.desk().removeKeys(List.of(second));
			studio.picks().only(List.of(first));
			return 0;
		});
		context.waitTicks(3);
		hands.drop();
		hands.settled();
		check(hands.scene().first(Kind.CAMERA).key(first).equals(before), "the slope of the other one is as it was: " + before + " " + hands.scene().first(Kind.CAMERA).key(first));

		// A time of day after the one before, before the one behind, and on its own day.
		hands.click("addtrack");
		hands.click("kindTIME_OF_DAY");
		hands.until("a track for the sky", () -> hands.scene().first(Kind.TIME_OF_DAY) != null);
		hands.settled();
		UUID sky = hands.scene().first(Kind.TIME_OF_DAY).id();
		hands.look(studio -> {
			studio.desk().removeKeys(studio.scene().track(sky).keys().stream().map(Key::id).toList());
			studio.desk().put(java.util.stream.Stream.of(new double[] {1, 0}, new double[] {4, 12_000}, new double[] {6, 48_000}).map(one -> new teseract.editor.model.Desk.Put(sky, Kind.TIME_OF_DAY, null, one[0], new teseract.editor.model.Value(one[1]), null, null, null)).toList());
			return 0;
		});
		hands.settled();
		double[][] typed = {{0, 20, -10_000}, {2, 7, 49_000}, {1, 20, 14_000}};
		for (double[] one : typed) {
			pick(hands.scene().track(sky).keys().get((int) one[0]).id());
			hands.breath();
			hands.click("v0");
			hands.command(KEY_A);
			hands.type((int) one[1] + ":00");
			hands.press(KEY_RETURN);
			hands.settled();
			check(hands.scene().track(sky).keys().get((int) one[0]).value().get(0) == one[2], (int) one[1] + ":00 is " + hands.scene().track(sky).keys());
		}
	}

	private void pick(UUID key) {
		hands.look(studio -> {
			studio.picks().only(List.of(key));
			return 0;
		});
		hands.settled();
	}

	// ---- what is seen is what is put down

	/** The camera on the screen: place, the way it is turned, and the angle of view. */
	private double[] eye(ClientGameTestContext context) {
		return context.computeOnClient(game -> {
			var camera = game.gameRenderer.mainCamera();
			var at = camera.position();
			var turned = camera.rotation();
			return new double[] {at.x, at.y, at.z, turned.x, turned.y, turned.z, turned.w, camera.getFov()};
		});
	}

	private static double off(double[] a, double[] b) {
		double most = 0, same = 0;
		for (int i = 0; i < 3; i++) most = Math.max(most, Math.abs(a[i] - b[i]));
		for (int i = 3; i < 7; i++) same += a[i] * b[i];
		return Math.max(most, Math.max(1 - Math.abs(same), Math.abs(a[7] - b[7])));
	}

	/** Puts the view down in some way, and looks whether the scene then shows the picture that was there before. */
	private Key view(ClientGameTestContext context, UUID track, double t, String name, Runnable put) {
		double[] before = eye(context);
		shot(context, PICTURES.resolveSibling("editor-work").resolve("view-" + name + "-before.png"));
		put.run();
		hands.until(name + ": the scene shows it", () -> hands.look(Studio::view) == Studio.View.SCENE);
		hands.shown();
		double[] after = eye(context);
		shot(context, PICTURES.resolveSibling("editor-work").resolve("view-" + name + "-after.png"));
		Key key = hands.scene().track(track).at(hands.look(studio -> studio.clock().time()));
		check(key != null && Math.abs(key.t() - t) < 0.06, name + ": a keyframe at " + t + ": " + hands.scene().track(track).keys());
		check(hands.look(studio -> studio.picks().keys()).equals(Set.of(key.id())), name + ": it is picked");
		check(off(before, after) < 1e-3, name + ": the picture was " + Arrays.toString(before) + " and is " + Arrays.toString(after));
		hands.breath();
		return key;
	}

	private void views(ClientGameTestContext context) {
		String scene = newScene();
		UUID camera = hands.scene().first(Kind.CAMERA).id();
		String add = camera + "/add";
		// The first ones, with the button of the row.
		double[] at = {1, 5};
		for (double t : at) {
			hands.go(t);
			hands.fly(60 * t, 20, KEY_W, 14);
			check(hands.look(studio -> studio.putsView(studio.scene().track(camera))), "the button says that it takes the view");
			float[] button = hands.spot(add);
			view(context, camera, t, "first-" + (int) t, () -> hands.click(add));
			check(Arrays.equals(button, hands.spot(add)), "the button stays below the mouse: " + Arrays.toString(button) + " " + Arrays.toString(hands.spot(add)));
		}
		// Over one that is there.
		Key old = hands.scene().track(camera).keys().getFirst();
		hands.go(1);
		hands.fly(-90, 30, KEY_S, 10);
		Key now = view(context, camera, 1, "over", () -> hands.click(add));
		check(now.id().equals(old.id()) && !now.value().equals(old.value()) && hands.scene().track(camera).keys().size() == 2, "the same one has another view: " + old + " " + now);
		// Seen through the scene's camera nothing moves in another way.
		hands.go(3);
		com.google.gson.JsonArray before = seen(scene);
		hands.click(add);
		hands.until("one between", () -> hands.scene().track(camera).keys().size() == 3);
		hands.settled();
		String[] where = {""};
		double off = apart(before, seen(scene), where);
		check(off < 1e-3, "through the scene's camera the movement stays: " + off + ", " + where[0]);
		// With the menu, somewhere else on the row.
		hands.go(2);
		hands.fly(100, -20, KEY_A, 12);
		view(context, camera, 7, "menu", () -> {
			float[] lanes = hands.lanes();
			hands.clickAt(hands.ruler(7)[0], lanes[3] + lanes[5] / 2, 3);
			shot(context, PICTURES.resolveSibling("editor-work").resolve("view-menu.png"));
			hands.item(0);
		});
		// With the key.
		hands.go(8);
		hands.fly(-60, 10, KEY_D, 12);
		view(context, camera, 8, "key", () -> hands.press(KEY_C));
		// A tilt and an angle of view have rows of their own. They are on the screen all the time, and stay what they are.
		core.ok("turn_take", "--scene_id", scene);
		String roll = track(scene, "roll"), fov = track(scene, "fov");
		core.ok("keyframes_set_bulk", "--scene_id", scene, "--keyframes", "[" + keys(roll, "linear", 0, 25) + ", " + keys(fov, "linear", 0, 40) + "]");
		core.ok("turn_release", "--scene_id", scene);
		hands.until("the rows are there", () -> hands.scene().first(Kind.ROLL) != null && hands.scene().first(Kind.FOV) != null && hands.look(studio -> studio.camera() != null && studio.camera().fov() == 40));
		hands.go(4);
		hands.fly(80, 0, KEY_W, 10);
		check(Math.abs(eye(context)[7] - 40) < 1e-3, "the free camera has the angle of view of the scene");
		view(context, camera, 4, "leaning", () -> hands.click(add));
		check(hands.scene().first(Kind.ROLL).keys().size() == 1 && hands.scene().first(Kind.FOV).keys().size() == 1, "their rows are as they were");
		// Through somebody's eyes. What is put down is a little ahead of the face, or one would see it from the inside.
		hands.go(6);
		hands.click(hands.ending("/eyes"));
		hands.shown();
		double[] eyes = eye(context);
		shot(context, PICTURES.resolveSibling("editor-work").resolve("view-eyes-before.png"));
		hands.click(add);
		hands.until("the scene shows what these eyes saw", () -> hands.look(Studio::view) == Studio.View.SCENE);
		hands.shown();
		double[] put = eye(context);
		shot(context, PICTURES.resolveSibling("editor-work").resolve("view-eyes-after.png"));
		double ahead = Math.sqrt(Math.pow(put[0] - eyes[0], 2) + Math.pow(put[1] - eyes[1], 2) + Math.pow(put[2] - eyes[2], 2));
		check(Math.abs(ahead - 0.4) < 0.01 && Math.abs(put[7] - eyes[7]) < 1e-3, "in front of these eyes: " + Arrays.toString(eyes) + " " + Arrays.toString(put));
		hands.breath();
		// The row is off, so the video has another view. That is said, and the view stays.
		hands.look(studio -> {
			studio.desk().enable(camera, false);
			return 0;
		});
		hands.settled();
		hands.go(9);
		hands.fly(40, 0, KEY_W, 10);
		hands.click(add);
		hands.until("it is said that the row is off", () -> hands.look(studio -> studio.note() != null && studio.note().text().equals(teseract.editor.Say.say("view.hidden"))));
		check(hands.look(Studio::view) == Studio.View.FREE && hands.scene().track(camera).at(hands.look(studio -> studio.clock().time())) != null, "the view stays, and the keyframe is there");
		shot(context, PICTURES.resolveSibling("editor-work").resolve("view-off.png"));
		say("a keyframe of the camera is what is on the screen: with the button, over another one, with the menu and with the key");
	}

	// ---- what somebody tries who knows other programs

	private boolean says(String text) {
		return hands.look(studio -> studio.note() != null && studio.note().text().equals(teseract.editor.Say.say(text)));
	}

	private void forget() {
		hands.look(studio -> {
			studio.forgetNote();
			return 0;
		});
	}

	/** The wheel and the keys of the game over the picture, and clicks into the empty timeline. */
	private void attempts(ClientGameTestContext context) {
		newScene();
		hands.go(1);
		int[] box = hands.pictureBox();
		float[] lanes = hands.lanes();
		forget();
		// Everywhere, because the game tells of the wheel between two frames, where a wrong question ends it.
		for (double[] at : new double[][] {{60, 200}, {hands.size()[0] - 60, 200}, {lanes[0] + 200, lanes[3] + 10}, {60, lanes[3] + 10}, {box[0] + 40, box[1] + 40}}) {
			hands.to(at[0], at[1]);
			context.getInput().scroll(1);
			context.waitTicks(2);
			context.getInput().scroll(-1);
			context.waitTicks(2);
		}
		check(says("flight.how"), "the wheel over the picture says how to fly");
		forget();
		for (int key : new int[] {KEY_W, KEY_A, KEY_S, KEY_D, KEY_Q, KEY_E}) {
			hands.press(key);
			check(says("flight.how") && hands.look(Studio::view) == Studio.View.SCENE, "a key alone says how to fly, and does nothing else: " + key);
			forget();
		}
		// A click into the row goes there. With something picked it only lets go of that.
		float y = lanes[3] + lanes[5] / 2;
		hands.look(studio -> {
			studio.picks().clear();
			return 0;
		});
		hands.clickAt(hands.ruler(6)[0], y, 1);
		check(Math.abs(hands.look(studio -> studio.clock().time()) - 6) < 0.06, "the click goes to that moment: " + hands.look(studio -> studio.clock().time()));
		hands.fly(80, 0, KEY_W, 6);
		hands.press(KEY_C);
		hands.until("the scene shows it", () -> hands.look(Studio::view) == Studio.View.SCENE);
		context.waitTicks(3);
		shot(context, PICTURES.resolveSibling("editor-work").resolve("attempts-one.png"));
		hands.clickAt(hands.ruler(12)[0], y, 1);
		check(Math.abs(hands.look(studio -> studio.clock().time()) - 6) < 0.06 && hands.look(studio -> studio.picks().keys().isEmpty()), "the first click only lets go");
		hands.breath();
		hands.clickAt(hands.ruler(12)[0], y, 1);
		check(Math.abs(hands.look(studio -> studio.clock().time()) - 12) < 0.06, "the second one goes there");
		hands.fly(80, 0, KEY_W, 6);
		context.waitTicks(3);
		shot(context, PICTURES.resolveSibling("editor-work").resolve("attempts-free.png"));
		say("the wheel, the keys without the picture held, and clicks into the timeline");
	}

	// ---- lines over the picture

	private static java.awt.image.BufferedImage read(Path file) {
		try {
			return Objects.requireNonNull(javax.imageio.ImageIO.read(file.toFile()));
		} catch (java.io.IOException e) {
			throw new AssertionError(e);
		}
	}

	/** How much brighter or darker a place in one picture is than in another, from 0 to 255. */
	private static double brighter(java.awt.image.BufferedImage a, java.awt.image.BufferedImage b, int x, int y) {
		int p = a.getRGB(x, y), q = b.getRGB(x, y);
		double sum = 0;
		for (int shift : new int[] {0, 8, 16}) sum += (p >> shift & 255) - (q >> shift & 255);
		return sum / 3;
	}

	/** Thirds and a frame, with the button and with the key. A screenshot of the editor does not have them. */
	private void lines(ClientGameTestContext context) {
		newScene();
		hands.go(2);
		Path folder = PICTURES.resolveSibling("editor-work"), plain = folder.resolve("lines-none.png");
		shot(context, plain);
		hands.click("guides");
		hands.click("lines1");
		hands.until("thirds", () -> context.computeOnClient(_ -> "thirds".equals(teseract.editor.Editor.preferences().text("composition_lines"))));
		shot(context, folder.resolve("lines-menu.png"));
		hands.click("frame9:16");
		hands.until("a frame", () -> context.computeOnClient(_ -> "9:16".equals(teseract.editor.Editor.preferences().text("frame_lines"))));
		hands.press(KEY_ESCAPE);
		hands.to(5, 5);
		context.waitTicks(20);
		Path with = folder.resolve("lines-thirds-9x16.png");
		shot(context, with);
		int[] box = hands.pictureBox();
		int middle = box[0] + box[2] / 2, wide = box[3] * 9 / 16, left = middle - wide / 2, third = left + Math.round(wide / 3F), y = box[1] + box[3] / 5;
		var before = read(plain);
		var after = read(with);
		check(brighter(after, before, box[0] + 20, y) < -20, "the outside is darker: " + brighter(after, before, box[0] + 20, y));
		double line = 0;
		for (int x = third - 2; x <= third + 2; x++) line = Math.max(line, Math.abs(brighter(after, before, x, y)));
		check(line > 15, "a line at the third of the frame: " + line);
		check(Math.abs(brighter(after, before, left + wide / 6, y)) < 3, "nothing between the lines");
		// A screenshot, while they are on.
		var shots = context.computeOnClient(game -> game.gameDirectory.toPath().resolve("screenshots"));
		Set<Path> there = files(shots);
		hands.press(KEY_F2);
		GameCore.until(context, "a screenshot", () -> files(shots).size() > there.size());
		Path taken = files(shots).stream().filter(one -> !there.contains(one)).findFirst().orElseThrow();
		context.waitTicks(20);
		var clean = read(taken);
		check(clean.getWidth() == before.getWidth() && Math.abs(brighter(clean, before, box[0] + 20, y)) < 3 && Math.abs(brighter(clean, before, third, y)) < 3, "no lines on the screenshot");
		hands.press(KEY_G);
		hands.until("hidden", () -> context.computeOnClient(_ -> "none".equals(teseract.editor.Editor.preferences().text("composition_lines")) && "none".equals(teseract.editor.Editor.preferences().text("frame_lines"))));
		hands.press(KEY_G);
		hands.until("and back", () -> context.computeOnClient(_ -> "thirds".equals(teseract.editor.Editor.preferences().text("composition_lines")) && "9:16".equals(teseract.editor.Editor.preferences().text("frame_lines"))));
		hands.compact(true);
		context.waitTicks(3);
		shot(context, folder.resolve("lines-compact.png"));
		hands.compact(false);
		context.getInput().resizeWindow(1280, 720);
		context.waitTicks(5);
		check(hands.has("guides"), "the button is there in a smaller window");
		hands.click("guides");
		language(context, "ko_kr");
		context.waitTicks(3);
		shot(context, folder.resolve("lines-small.png"));
		language(context, "en_us");
		hands.press(KEY_ESCAPE);
		context.getInput().resizeWindow(1920, 1080);
		context.waitTicks(5);
		hands.press(KEY_G);
		hands.until("off for the others", () -> context.computeOnClient(_ -> "none".equals(teseract.editor.Editor.preferences().text("frame_lines"))));
		say("lines over the picture: thirds in a frame of 9:16, not on a screenshot, and gone with a key");
	}

	// ---- the way of the camera, seen from outside

	private void path(ClientGameTestContext context) {
		String scene = newScene();
		hands.go(1);
		hands.fly(0, 0, KEY_W, 4);
		double[] at = eye(context);
		float yaw = context.computeOnClient(game -> game.gameRenderer.mainCamera().yRot());
		// Across the picture, 18 blocks ahead: slowly for 4 seconds, then four times as fast.
		double sin = Math.sin(Math.toRadians(yaw)), cos = Math.cos(Math.toRadians(yaw));
		StringBuilder all = new StringBuilder();
		String track = hands.scene().first(Kind.CAMERA).id().toString();
		double[][] places = {{0, 8}, {4, 4}, {6, -4}};
		for (double[] one : places) all.append(all.isEmpty() ? "" : ", ").append(key(track, one[0], String.format(Locale.ROOT, "{\"pos\": [%s, %s, %s], \"yaw\": 0, \"pitch\": 0}", at[0] - sin * 18 + cos * one[1], at[1], at[2] + cos * 18 + sin * one[1]), "linear"));
		core.ok("turn_take", "--scene_id", scene);
		core.ok("keyframes_set_bulk", "--scene_id", scene, "--keyframes", "[" + all + "]");
		core.ok("turn_release", "--scene_id", scene);
		hands.until("three keyframes on the way", () -> hands.scene().first(Kind.CAMERA).keys().size() == 3 && hands.look(studio -> studio.flow() != null && Math.abs(studio.flow().speed(5) - 4) < 0.01));
		check(Math.abs(hands.look(studio -> studio.flow().speed(2)) - 1) < 0.01, "one block a second, and then four");
		// Looking around from here, not through the scene's camera.
		hands.fly(4, 0, 0, 0);
		hands.look(studio -> {
			studio.picks().clear();
			studio.clock().seek(5);
			return 0;
		});
		hands.shown();
		check(hands.look(Studio::view) == Studio.View.FREE, "from outside");
		shot(context, PICTURES.resolveSibling("editor-work").resolve("path.png"));
		List<Key> keys = hands.scene().first(Kind.CAMERA).keys();
		UUID middle = keys.get(1).id();
		float[] mark = Objects.requireNonNull(hands.keyInPicture(middle), "the keyframe in the picture");
		// Whoever pulls at one that is not picked looks around.
		double[] before = eye(context);
		hands.drag(mark[0], mark[1], mark[0] + 60, mark[1]);
		check(hands.scene().first(Kind.CAMERA).keys().equals(keys) && off(before, eye(context)) > 1e-4, "it looks around, and the keyframe stays");
		mark = Objects.requireNonNull(hands.keyInPicture(middle));
		before = eye(context);
		hands.clickAt(mark[0], mark[1], 1);
		check(hands.look(studio -> studio.picks().keys()).equals(Set.of(middle)) && off(before, eye(context)) < 1e-6, "a click picks it, and the camera stays");
		hands.dragOnly(mark[0], mark[1], mark[0], mark[1] - 120);
		shot(context, PICTURES.resolveSibling("editor-work").resolve("path-carried.png"));
		hands.press(KEY_ESCAPE);
		hands.drop();
		hands.settled();
		check(hands.scene().first(Kind.CAMERA).keys().equals(keys), "given up");
		hands.breath();
		int steps = told().get("history_count").getAsInt();
		// The camera on the screen says where the mouse is, so nothing may change it now.
		hands.dragOnly(mark[0], mark[1], mark[0], mark[1] - 60);
		hands.press(KEY_V);
		hands.press(KEY_SPACE);
		check(hands.look(Studio::view) == Studio.View.FREE && !hands.look(studio -> studio.clock().isPlaying()), "keys wait while something is carried");
		hands.press(KEY_ESCAPE);
		hands.drop();
		hands.settled();
		check(hands.scene().first(Kind.CAMERA).keys().equals(keys), "given up once more");
		hands.breath();
		hands.drag(mark[0], mark[1], mark[0], mark[1] - 120);
		hands.settled();
		Key moved = hands.scene().first(Kind.CAMERA).key(middle);
		float[] now = Objects.requireNonNull(hands.keyInPicture(middle));
		check(told().get("history_count").getAsInt() == steps + 1 && moved.value().get(1) > keys.get(1).value().get(1) + 1 && moved.value().get(3) == 0 && moved.t() == 4, "higher, as one step: " + moved);
		check(Math.abs(now[0] - mark[0]) < 2 && Math.abs(now[1] - mark[1] + 120) < 2, "it lies where the mouse let go: " + Arrays.toString(now) + " " + Arrays.toString(mark));
		check(off(before, eye(context)) < 1e-6, "and nobody has moved");
		hands.click(track + "/lock");
		context.waitTicks(3);
		check(hands.keyInPicture(middle) == null, "on a locked row nothing can be taken");
		hands.click(track + "/lock");
		say("the way of the camera: marks at equal times, a keyframe picked and carried in the picture");
	}

	/** Everybody flies somewhere and presses the key without letting go: once while flying, once while sneaking, and once in the very moment of letting go. */
	private void flight(ClientGameTestContext context) {
		newScene();
		// To the very moment. On the ruler a click is only as exact as a pixel.
		hands.look(studio -> {
			studio.go(1);
			return 0;
		});
		hands.shown();
		int[] box = hands.pictureBox();
		hands.to(box[0] + box[2] / 2.0, box[1] + box[3] / 2.0);
		context.getInput().holdMouse(1);
		context.waitTicks(2);
		context.getInput().moveCursor(20, 5);
		context.getInput().holdKey(KEY_W);
		context.waitTicks(8);
		hands.press(KEY_C);
		check(hands.isFlying(), "the flight goes on");
		hands.until("a keyframe in flight", () -> hands.scene().first(Kind.CAMERA).keys().size() == 1);
		context.waitTicks(10);
		check(hands.look(Studio::view) == Studio.View.FREE, "whoever flies on sees where they fly");
		// Keys that have nothing to do with it do nothing.
		hands.press(KEY_V);
		hands.press(KEY_SPACE);
		check(hands.isFlying() && !hands.look(studio -> studio.clock().isPlaying()), "the key for jumping flies");
		hands.look(studio -> {
			studio.clock().seek(4);
			return 0;
		});
		context.getInput().holdKey(KEY_LSHIFT);
		context.waitTicks(3);
		hands.press(KEY_C);
		context.getInput().releaseKey(KEY_LSHIFT);
		hands.until("one while sneaking", () -> hands.scene().first(Kind.CAMERA).keys().size() == 2);
		context.waitTicks(10);
		hands.look(studio -> {
			studio.clock().seek(7);
			return 0;
		});
		context.waitTicks(3);
		context.getInput().releaseKey(KEY_W);
		context.getInput().releaseMouse(1);
		// No frame lies between the two.
		context.getInput().pressKey(KEY_C);
		hands.until("one while letting go", () -> hands.scene().first(Kind.CAMERA).keys().size() == 3);
		hands.settled();
		check(!hands.isFlying(), "and then nobody flies");
		List<Key> all = hands.scene().first(Kind.CAMERA).keys();
		check(all.get(0).t() == 1 && all.get(1).t() == 4 && all.get(2).t() == 7, "each at its moment: " + all);
		for (int i = 0; i < 2; i++) {
			double far = 0;
			for (int k = 0; k < 3; k++) far += Math.pow(all.get(i).value().get(k) - all.get(i + 1).value().get(k), 2);
			check(Math.sqrt(far) > 0.3, "each at its place: " + all);
		}
		// Whoever holds the picture still keeps it, and sees the scene's camera only after letting go.
		hands.go(9);
		hands.to(box[0] + box[2] / 2.0, box[1] + box[3] / 2.0);
		context.getInput().holdMouse(1);
		context.waitTicks(2);
		context.getInput().moveCursor(30, 0);
		context.waitTicks(2);
		hands.press(KEY_C);
		hands.until("a fourth one", () -> hands.scene().first(Kind.CAMERA).keys().size() == 4);
		hands.shown();
		context.waitTicks(20);
		check(hands.look(Studio::view) == Studio.View.FREE, "the view does not change under the hand");
		context.getInput().releaseMouse(1);
		hands.until("the scene's camera", () -> hands.look(Studio::view) == Studio.View.SCENE);
		// Twice before the core has answered. With a row for the camera the last view counts.
		newScene();
		hands.go(1);
		hands.fly(10, 0, 0, 0);
		double last = twice(1, 1);
		hands.until("the last one", () -> hands.scene().first(Kind.CAMERA).keys().size() == 1 && Math.abs(hands.scene().first(Kind.CAMERA).keys().getFirst().value().get(0) - last) < 0.01);
		hands.settled();
		// Deleted before the core knows it, it would come back. So it stays, and that is said.
		forget();
		hands.look(studio -> {
			studio.clock().seek(5);
			studio.seeFree();
			studio.putCamera();
			studio.picks().only(List.of(studio.scene().first(Kind.CAMERA).keys().getLast().id()));
			studio.removePicked();
			return 0;
		});
		check(says("camera.put.wait"), "a delete before the answer hears the same");
		hands.settled();
		check(hands.scene().first(Kind.CAMERA).keys().size() == 2, "it is still there");
		UUID known = hands.scene().first(Kind.CAMERA).keys().getLast().id();
		hands.look(studio -> {
			studio.picks().only(List.of(known));
			studio.removePicked();
			return 0;
		});
		hands.settled();
		check(hands.scene().first(Kind.CAMERA).keys().size() == 1, "and now it goes");
		// Without one the first makes it. The second would make another, and is told to wait.
		String bare = newScene();
		core.ok("turn_take", "--scene_id", bare);
		core.ok("track_remove", "--scene_id", bare, "--track_id", hands.scene().first(Kind.CAMERA).id().toString());
		core.ok("turn_release", "--scene_id", bare);
		hands.until("no row", () -> hands.scene().tracks().isEmpty());
		hands.go(1);
		hands.fly(10, 0, 0, 0);
		// Put down, taken back and put down again at once: the last one waits, and afterwards nothing is blocked.
		forget();
		hands.look(studio -> {
			studio.putCamera();
			studio.desk().undo();
			studio.putCamera();
			return 0;
		});
		hands.settled();
		check(hands.scene().tracks().size() <= 1, "no second row after an undo: " + hands.scene().tracks());
		if (!hands.scene().tracks().isEmpty()) {
			hands.command(KEY_Z);
			hands.settled();
		}
		check(hands.scene().tracks().isEmpty(), "all is taken back: " + hands.scene().tracks());
		hands.fly(10, 0, 0, 0);
		forget();
		twice(1, 2);
		check(says("camera.put.wait"), "the second hears that it has to wait");
		hands.settled();
		check(hands.scene().tracks().size() == 1 && hands.scene().first(Kind.CAMERA).keys().size() == 1, "one row: " + hands.scene().tracks());
		// The same for the row of the lean, also with an upright view in between.
		hands.fly(10, 0, 0, 0);
		forget();
		hands.look(studio -> {
			var flight = studio.replay().viewer().flight();
			double[][] leans = {{4, 12}, {5, Double.NaN}, {7, 12}};
			for (double[] one : leans) {
				studio.clock().seek(one[0]);
				flight.lean(one[1]);
				studio.putCamera();
			}
			return 0;
		});
		check(says("camera.put.wait"), "the second lean as well");
		hands.settled();
		check(hands.scene().tracks().size() == 2 && hands.scene().first(Kind.CAMERA).keys().size() == 3, "one row for each: " + hands.scene().tracks());
		hands.fly(10, 0, 0, 0);
		hands.look(studio -> {
			studio.replay().viewer().flight().lean(9);
			return 0;
		});
		twice(7, 9);
		hands.settled();
		check(hands.scene().tracks().size() == 2 && hands.scene().first(Kind.CAMERA).keys().size() == 5, "and once it is there nobody waits: " + hands.scene().tracks());
		// An orbit has the camera at that moment. Whoever leans, puts the view down and flies on hears both: that the video shows another camera, and that the lean was left out.
		String ridden = newScene();
		core.ok("turn_take", "--scene_id", ridden);
		String orbit = track(ridden, "orbit", "--settings", "{\"center\": [0, 80, 0]}");
		core.ok("keyframes_set_bulk", "--scene_id", ridden, "--keyframes", "[" + key(orbit, 0, "{\"radius\": 5, \"height\": 2, \"degrees_per_second\": 10}", "linear") + ", " + key(orbit, 10, "{\"radius\": 5, \"height\": 2, \"degrees_per_second\": 10}", "linear") + "]");
		core.ok("turn_release", "--scene_id", ridden);
		hands.until("the orbit", () -> hands.scene().first(Kind.ORBIT) != null && hands.scene().first(Kind.ORBIT).keys().size() == 2);
		hands.go(3);
		hands.shown();
		forget();
		hands.to(box[0] + box[2] / 2.0, box[1] + box[3] / 2.0);
		context.getInput().holdMouse(1);
		context.waitTicks(2);
		context.getInput().moveCursor(20, 0);
		context.waitTicks(2);
		hands.look(studio -> {
			studio.replay().viewer().flight().lean(12);
			return 0;
		});
		context.getInput().holdKey(KEY_W);
		context.waitTicks(4);
		hands.press(KEY_C);
		hands.until("it is said in flight", () -> says("view.hidden"));
		check(hands.isFlying() && hands.look(studio -> studio.note().hint().contains(teseract.editor.Say.say("view.hidden.lean"))), "and that the lean was left out: " + hands.look(studio -> studio.note().hint()));
		context.getInput().releaseKey(KEY_W);
		context.getInput().releaseMouse(1);
		hands.settled();
		check(hands.scene().first(Kind.CAMERA).keys().size() == 1 && hands.scene().first(Kind.ROLL) == null, "the keyframe is there, and nothing tilts the orbit");
		say("keyframes without letting go of the picture");
	}

	/** Puts two views down within one frame, so that the core cannot have answered in between. Gives where the second one is. */
	private double twice(double first, double second) {
		return hands.look(studio -> {
			var flight = studio.replay().viewer().flight();
			for (double t : new double[] {first, second}) {
				studio.clock().seek(t);
				flight.put(flight.x() + 2, flight.y(), flight.z(), flight.yaw(), flight.pitch());
				studio.putCamera();
			}
			return flight.x();
		});
	}

	/** How many of the places in the picture look different in these two files. */
	private int differs(Path a, Path b) {
		var one = read(a);
		var two = read(b);
		int[] box = hands.pictureBox();
		int sum = 0;
		for (int y = box[1]; y < box[1] + box[3]; y += 2) for (int x = box[0]; x < box[0] + box[2]; x += 2) if (Math.abs(brighter(one, two, x, y)) > 25) sum++;
		return sum;
	}

	private static int differs(Path a, Path b, float[] at, int far) {
		var one = read(a);
		var two = read(b);
		int sum = 0;
		for (int y = Math.max(0, (int) at[1] - far) & ~1; y < Math.min(one.getHeight(), at[1] + far); y += 2) for (int x = Math.max(0, (int) at[0] - far) & ~1; x < Math.min(one.getWidth(), at[0] + far); x += 2) if (Math.abs(brighter(one, two, x, y)) > 25) sum++;
		return sum;
	}

	/** How many places in the picture have the color of the camera at the playhead. */
	private int green(Path file) {
		int[] box = hands.pictureBox();
		return green(file, box[0], box[1], box[2], box[3]);
	}

	private static int green(Path file, int left, int top, int w, int h) {
		var one = read(file);
		int sum = 0;
		for (int y = top; y < top + h; y++) for (int x = left; x < left + w; x++) {
			int p = one.getRGB(x, y);
			if (Math.abs((p >> 16 & 255) - 0x4C) + Math.abs((p >> 8 & 255) - 0xD8) + Math.abs((p & 255) - 0x9B) < 40) sum++;
		}
		return sum;
	}

	/** The cameras of the scene as small things in the world, seen from the free camera: also many of them, and one that goes around something. */
	private void cameras(ClientGameTestContext context) {
		Path folder = PICTURES.resolveSibling("editor-work");
		String scene = newScene();
		hands.go(1);
		hands.fly(0, 0, KEY_S, 4);
		double[] at = eye(context);
		float yaw = context.computeOnClient(game -> game.gameRenderer.mainCamera().yRot());
		double sin = Math.sin(Math.toRadians(yaw)), cos = Math.cos(Math.toRadians(yaw));
		String track = hands.scene().first(Kind.CAMERA).id().toString();
		java.util.function.DoubleFunction<String> aside = by -> String.format(Locale.ROOT, "[%s, %s, %s]", at[0] - sin * 7 + cos * by, at[1] + 0.5, at[2] + cos * 7 + sin * by);
		StringBuilder all = new StringBuilder();
		for (int i = 0; i < 4; i++) all.append(i == 0 ? "" : ", ").append(key(track, 2 * i, String.format(Locale.ROOT, "{\"pos\": %s, \"yaw\": %s, \"pitch\": %d}", aside.apply(4.5 - 3 * i), yaw - 60 + 40 * i, 10 * i), "linear"));
		core.ok("turn_take", "--scene_id", scene);
		core.ok("keyframes_set_bulk", "--scene_id", scene, "--keyframes", "[" + all + "]");
		String fov = track(scene, "fov"), roll = track(scene, "roll");
		core.ok("keyframes_set_bulk", "--scene_id", scene, "--keyframes", "[" + keys(fov, "hold", 0, 70, 6, 100) + ", " + keys(roll, "hold", 0, 0, 6, 45) + "]");
		core.ok("turn_release", "--scene_id", scene);
		hands.until("the way of four", () -> hands.scene().first(Kind.CAMERA).keys().size() == 4 && hands.look(studio -> studio.flow() != null && studio.flow().lens(6) != null && Math.abs(studio.flow().lens(6).fov() - 100) < 0.5 && Math.abs(studio.flow().lens(6).roll() - 45) < 0.5));
		hands.fly(2, 0, 0, 0);
		hands.go(3);
		hands.fly(-2, 0, 0, 0);
		hands.to(5, 5);
		context.waitTicks(20);
		check(hands.look(Studio::view) == Studio.View.FREE, "from outside");
		Path with = folder.resolve("cameras.png"), without = folder.resolve("cameras-off.png");
		shot(context, with);
		List<Key> keys = hands.scene().first(Kind.CAMERA).keys();
		int[] box = hands.pictureBox();
		for (Key one : keys) {
			float[] mark = hands.keyInPicture(one.id());
			check(mark != null && mark[0] > box[0] && mark[0] < box[0] + box[2] && mark[1] > box[1] && mark[1] < box[1] + box[3], "each keyframe is in the picture: " + one.t() + " " + Arrays.toString(mark));
		}
		check(green(with) > 60, "the camera at the playhead is green: " + green(with));
		// The stretches are straight, or the camera at the playhead would turn along with the last one.
		// Only the last camera changes, and nothing else in the picture: not where it is, nor what the free camera sees with. So what looks different is its small camera.
		float[] far = Objects.requireNonNull(hands.keyInPicture(keys.getLast().id()));
		Key end = keys.getLast();
		Path then = with;
		int turn = 0;
		for (String change : List.of(key(track, 6, String.format(Locale.ROOT, "{\"pos\": [%s, %s, %s], \"yaw\": %s, \"pitch\": %s}", end.value().get(0), end.value().get(1), end.value().get(2), end.value().get(3) - 70, end.value().get(4)), "linear"), key(fov, 6, "40", "hold"), key(roll, 6, "-20", "hold"))) {
			String what = List.of("where it looks", "how wide it sees", "how it leans").get(turn);
			core.ok("turn_take", "--scene_id", scene);
			core.ok("keyframes_set_bulk", "--scene_id", scene, "--keyframes", "[" + change + "]");
			core.ok("turn_release", "--scene_id", scene);
			int now = turn++;
			hands.until(what, () -> hands.look(studio -> now == 0 ? Math.abs(studio.scene().first(Kind.CAMERA).keys().getLast().value().get(3) - end.value().get(3)) > 1 : now == 1 ? Math.abs(studio.flow().lens(6).fov() - 40) < 0.5 : Math.abs(studio.flow().lens(6).roll() + 20) < 0.5));
			context.waitTicks(10);
			Path next = folder.resolve("cameras-turn" + turn + ".png");
			shot(context, next);
			int near = differs(then, next, far, 110), all_ = differs(then, next);
			check(near > 15 && all_ - near < 30, "the small camera shows " + what + ": " + near + " places near it, " + all_ + " in all");
			then = next;
		}
		keys = hands.scene().first(Kind.CAMERA).keys();
		hands.press(KEY_G);
		context.waitTicks(5);
		shot(context, without);
		check(differs(then, without) > 500 && green(without) < 10, "the key hides them: " + differs(then, without) + ", green " + green(without));
		check(hands.keyInPicture(keys.getFirst().id()) == null, "what is hidden cannot be taken");
		hands.press(KEY_G);
		context.waitTicks(5);
		check(hands.keyInPicture(keys.getFirst().id()) != null, "and back");
		// A small camera also follows while somebody pulls at the FOV, and goes back.
		hands.until("as the core has it", () -> Math.abs(hands.lensInPicture(6)[1] - 40) < 0.01);
		hands.holdsLast(Kind.FOV, 90.0);
		hands.until("the small camera follows", () -> Math.abs(hands.lensInPicture(6)[1] - 90) < 0.01);
		hands.holdsLast(Kind.FOV, null);
		hands.until("and goes back", () -> Math.abs(hands.lensInPicture(6)[1] - 40) < 0.01);
		// With the mouse on a camera its numbers are there.
		float[] last = Objects.requireNonNull(hands.keyInPicture(keys.getLast().id()));
		hands.to(last[0], last[1]);
		context.waitTicks(3);
		Path told = folder.resolve("cameras-numbers.png");
		shot(context, told);
		check(differs(then, told, new float[] {last[0], last[1] - 60}, 50) > 100, "FOV and roll of the camera under the mouse");
		// The first one turns to whoever looks: its pane lies before its lens.
		Key turned = keys.getFirst();
		core.ok("turn_take", "--scene_id", scene);
		core.ok("keyframes_set_bulk", "--scene_id", scene, "--keyframes", "[" + key(track, 0, String.format(Locale.ROOT, "{\"pos\": [%s, %s, %s], \"yaw\": %s, \"pitch\": 0}", turned.value().get(0), turned.value().get(1), turned.value().get(2), yaw + 160), "linear") + "]");
		core.ok("turn_release", "--scene_id", scene);
		hands.until("it has turned", () -> Math.abs(hands.scene().first(Kind.CAMERA).keys().getFirst().value().get(3) - turned.value().get(3)) > 1);
		hands.to(5, 5);
		context.waitTicks(10);
		shot(context, folder.resolve("cameras-facing.png"));
		keys = hands.scene().first(Kind.CAMERA).keys();
		// The way follows while the mouse still holds a keyframe, and goes back when somebody gives up.
		UUID second = keys.get(1).id();
		float[] mark = Objects.requireNonNull(hands.keyInPicture(second));
		hands.clickAt(mark[0], mark[1], 1);
		double before = hands.look(studio -> studio.flow().place(2.0)[1]);
		hands.dragOnly(mark[0], mark[1], mark[0], mark[1] - 90);
		hands.until("the way goes along", () -> hands.look(studio -> studio.flow().place(2.0)[1]) > before + 0.3);
		shot(context, folder.resolve("cameras-carried.png"));
		hands.press(KEY_ESCAPE);
		hands.drop();
		hands.until("the way goes back", () -> Math.abs(hands.look(studio -> studio.flow().place(2.0)[1]) - before) < 0.01);
		check(hands.scene().first(Kind.CAMERA).keys().getFirst().equals(keys.getFirst()) && hands.scene().first(Kind.CAMERA).key(second).equals(keys.get(1)), "given up");
		// The one at the playhead goes along.
		hands.go(5);
		hands.shown();
		check(hands.look(studio -> Math.abs(Objects.requireNonNull(studio.camera()).fov() - studio.flow().lens(5).fov())) < 0.5, "the one at the playhead sees as wide as the scene then");
		context.getInput().resizeWindow(1280, 720);
		context.waitTicks(10);
		shot(context, folder.resolve("cameras-small.png"));
		context.getInput().resizeWindow(1920, 1080);
		context.waitTicks(5);
		// Three hundred of them, and a ride around a place.
		all.setLength(0);
		core.ok("turn_take", "--scene_id", scene);
		for (int i = 0; i < 300; i++) {
			all.append(all.isEmpty() ? "" : ", ").append(key(track, 7 + i / 20.0, String.format(Locale.ROOT, "{\"pos\": %s, \"yaw\": %d, \"pitch\": 0}", aside.apply(8 * Math.sin(i / 20.0)), i), "smooth"));
			// A command cannot be longer than this on every system.
			if (i % 100 != 99) continue;
			core.ok("keyframes_set_bulk", "--scene_id", scene, "--keyframes", "[" + all + "]");
			all.setLength(0);
		}
		core.ok("turn_release", "--scene_id", scene);
		hands.until("many keyframes", () -> hands.scene().first(Kind.CAMERA).keys().size() == 304);
		context.waitTicks(10);
		shot(context, folder.resolve("cameras-many.png"));
		long[] build = new long[200];
		for (int i = 0; i < build.length; i++) {
			context.waitTick();
			build[i] = context.computeOnClient(_ -> EditorHands.built());
		}
		Arrays.sort(build);
		say("304 cameras in the picture: building a frame %.3f ms", build[build.length / 2] / 1e6);
		check(build[build.length / 2] < 3_000_000, "too slow with many cameras");
		core.ok("turn_take", "--scene_id", scene);
		String orbit = track(scene, "orbit", "--settings", "{\"center\": " + aside.apply(0) + "}");
		core.ok("keyframes_set_bulk", "--scene_id", scene, "--keyframes", "[" + key(orbit, 0, "{\"radius\": 3, \"height\": 1.5, \"degrees_per_second\": 30}", "linear") + ", " + key(orbit, 6, "{\"radius\": 3, \"height\": 1.5, \"degrees_per_second\": 30}", "linear") + "]");
		core.ok("turn_release", "--scene_id", scene);
		// It is picked, because of so many only some are drawn. Its own arrow up is green as well, but begins farther away.
		hands.look(studio -> {
			studio.picks().only(List.of(studio.scene().first(Kind.CAMERA).keys().stream().filter(one -> one.t() == 7).findFirst().orElseThrow().id()));
			return 0;
		});
		hands.until("the ride", () -> hands.scene().first(Kind.ORBIT) != null && hands.scene().first(Kind.ORBIT).keys().size() == 2);
		hands.shown();
		context.waitTicks(10);
		shot(context, folder.resolve("cameras-orbit.png"));
		// One of the many keyframes lies just where the ride goes around, so its mark says where to look for the ring of the POI.
		float[] poi = Objects.requireNonNull(hands.keyInPicture(hands.scene().first(Kind.CAMERA).keys().stream().filter(one -> one.t() == 7).findFirst().orElseThrow().id()));
		int ring = green(folder.resolve("cameras-orbit.png"), (int) poi[0] - 9, (int) poi[1] - 9, 18, 18);
		check(ring > 8 && green(folder.resolve("cameras-orbit.png")) > ring + 30, "the camera on its ride and the ring at its POI are green: " + ring);
		// Along with somebody who walks: the line leads to where they are now.
		String who = hands.look(studio -> studio.replay().viewer().players().getFirst().id().toString());
		core.ok("turn_take", "--scene_id", scene);
		core.ok("track_remove", "--scene_id", scene, "--track_id", orbit);
		String follow = track(scene, "track_entity", "--settings", "{\"target_uuid\": \"" + who + "\", \"anchor\": \"body\"}");
		core.ok("keyframes_set_bulk", "--scene_id", scene, "--keyframes", "[" + key(follow, 0, "{\"offset\": [2, 1, 2]}", "linear") + ", " + key(follow, 20, "{\"offset\": [2, 1, 2]}", "linear") + "]");
		core.ok("turn_release", "--scene_id", scene);
		hands.until("the follow", () -> hands.scene().first(Kind.TRACK_ENTITY) != null && hands.scene().first(Kind.TRACK_ENTITY).keys().size() == 2);
		float[][] seen = new float[2][];
		for (int i = 0; i < 2; i++) {
			hands.go(2 + 4 * i);
			hands.shown();
			context.waitTicks(10);
			shot(context, folder.resolve("cameras-follow" + i + ".png"));
			seen[i] = hands.poiInPicture();
			double[] body = hands.look(studio -> {
				var place = studio.replay().viewer().players().stream().filter(one -> one.id().toString().equals(who)).findFirst().orElseThrow().place();
				return new double[] {place.x, place.y, place.z};
			});
			double[] about = hands.poi();
			check(Math.hypot(about[0] - body[0], about[2] - body[2]) < 0.05 && about[1] - body[1] > 0.5 && about[1] - body[1] < 1.3, "the POI is in the middle of whoever is followed: " + Arrays.toString(about) + " " + Arrays.toString(body));
		}
		say("POI of a follow on the screen: %s and later %s", Arrays.toString(seen[0]), Arrays.toString(seen[1]));
		// Half an hour: what is known of the whole scene lies half a second apart, but a number belongs to its moment.
		scene = newScene();
		// The free camera first, or it would begin where the first keyframe is.
		hands.go(1);
		hands.fly(0, 0, KEY_S, 4);
		double[] here = eye(context);
		float ahead = context.computeOnClient(game -> game.gameRenderer.mainCamera().yRot());
		double s = Math.sin(Math.toRadians(ahead)), c = Math.cos(Math.toRadians(ahead));
		java.util.function.DoubleFunction<String> along = by -> String.format(Locale.ROOT, "{\"pos\": [%s, %s, %s], \"yaw\": %s, \"pitch\": 0}", here[0] - s * 7 + c * by, here[1] + 0.5, here[2] + c * 7 + s * by, ahead);
		String own = hands.scene().first(Kind.CAMERA).id().toString();
		core.ok("turn_take", "--scene_id", scene);
		String wide = track(scene, "fov");
		core.ok("keyframes_set_bulk", "--scene_id", scene, "--keyframes", "[" + key(own, 0, along.apply(3), "linear") + ", " + key(own, 100.05, along.apply(0), "linear") + ", " + key(own, 1800, along.apply(-3), "linear") + ", " + keys(wide, "linear", 100.05, 70, 101.05, 20) + "]");
		core.ok("turn_release", "--scene_id", scene);
		hands.until("a long way", () -> hands.scene().first(Kind.CAMERA).keys().size() == 3 && hands.look(studio -> studio.flow() != null && studio.flow().seconds() > 1700));
		hands.fly(2, 0, 0, 0);
		hands.fly(-2, 0, 0, 0);
		hands.until("the exact number", () -> Math.abs(hands.lensInPicture(100.05)[1] - 70) < 0.01);
		UUID middle = hands.scene().first(Kind.CAMERA).keys().get(1).id();
		mark = Objects.requireNonNull(hands.keyInPicture(middle));
		hands.clickAt(mark[0], mark[1], 1);
		double low = hands.look(studio -> studio.flow().place(100.05)[1]);
		hands.dragOnly(mark[0], mark[1], mark[0], mark[1] - 90);
		long since = System.nanoTime();
		hands.until("the long way goes along", () -> hands.look(studio -> studio.flow().place(100.05)[1]) > low + 0.3);
		say("the way of half an hour follows the mouse %d ms after its last move", (System.nanoTime() - since) / 1_000_000);
		hands.press(KEY_ESCAPE);
		hands.drop();
		hands.settled();
		say("cameras in the picture: where they look, how wide they see, and what they circle");
	}

	/** The handles of a picked keyframe bend its path in the picture, and its arrows move it along one axis. */
	private void bending(ClientGameTestContext context) {
		Path folder = PICTURES.resolveSibling("editor-work");
		String scene = newScene();
		hands.go(1);
		hands.fly(0, 0, KEY_S, 4);
		double[] at = eye(context);
		float yaw = context.computeOnClient(game -> game.gameRenderer.mainCamera().yRot());
		double sin = Math.sin(Math.toRadians(yaw)), cos = Math.cos(Math.toRadians(yaw));
		String track = hands.scene().first(Kind.CAMERA).id().toString();
		StringBuilder all = new StringBuilder();
		for (int i = 0; i < 4; i++) all.append(i == 0 ? "" : ", ").append(key(track, 2 * i, String.format(Locale.ROOT, "{\"pos\": [%s, %s, %s], \"yaw\": %s, \"pitch\": 0}", at[0] - sin * 9 + cos * (4.5 - 3 * i), at[1] + 0.5, at[2] + cos * 9 + sin * (4.5 - 3 * i), yaw), i == 2 ? "linear" : "smooth"));
		core.ok("turn_take", "--scene_id", scene);
		core.ok("keyframes_set_bulk", "--scene_id", scene, "--keyframes", "[" + all + "]");
		core.ok("turn_release", "--scene_id", scene);
		hands.until("the way of four", () -> hands.scene().first(Kind.CAMERA).keys().size() == 4 && hands.look(studio -> studio.flow() != null && Math.abs(studio.flow().place(6.0)[0] - studio.flow().place(0.0)[0]) + Math.abs(studio.flow().place(6.0)[2] - studio.flow().place(0.0)[2]) > 1));
		hands.fly(3, 0, 0, 0);
		hands.fly(-3, 0, 0, 0);
		check(hands.look(Studio::view) == Studio.View.FREE, "from outside");
		List<Key> keys = hands.scene().first(Kind.CAMERA).keys();
		UUID second = keys.get(1).id();
		check(hands.gripInPicture("out") == null, "nothing is picked, so there is nothing to pull");
		float[] mark = Objects.requireNonNull(hands.keyInPicture(second));
		hands.clickAt(mark[0], mark[1], 1);
		hands.until("the handles", () -> hands.gripInPicture("in") != null && hands.gripInPicture("out") != null);
		hands.to(5, 5);
		context.waitTicks(20);
		shot(context, folder.resolve("bending-handles.png"));
		int steps = told().get("history_count").getAsInt();
		double before = hands.look(studio -> studio.flow().place(3.0)[1]);
		float[] grip = Objects.requireNonNull(hands.gripInPicture("out"));
		hands.dragOnly(grip[0], grip[1], grip[0], grip[1] - 110);
		hands.until("the way bends while it is held", () -> hands.look(studio -> studio.flow().place(3.0)[1]) > before + 0.1);
		check(hands.scene().first(Kind.CAMERA).keys().equals(keys), "nothing is in the scene yet");
		shot(context, folder.resolve("bending-held.png"));
		hands.press(KEY_ESCAPE);
		hands.drop();
		hands.until("given up", () -> Math.abs(hands.look(studio -> studio.flow().place(3.0)[1]) - before) < 1e-6);
		check(hands.scene().first(Kind.CAMERA).keys().equals(keys) && told().get("history_count").getAsInt() == steps, "and nothing has changed");
		// Somebody else moves the keyframe before it meanwhile. That must not be undone by letting go.
		hands.breath();
		hands.dragOnly(grip[0], grip[1], grip[0], grip[1] - 60);
		Key first = keys.getFirst();
		core.ok("turn_take", "--scene_id", scene);
		core.ok("keyframes_set_bulk", "--scene_id", scene, "--keyframes", "[" + key(track, first.t(), String.format(Locale.ROOT, "{\"pos\": [%s, %s, %s], \"yaw\": %s, \"pitch\": 0}", first.value().get(0), first.value().get(1) + 1, first.value().get(2), yaw), "smooth") + "]");
		core.ok("turn_release", "--scene_id", scene);
		hands.until("the other one's change", () -> hands.scene().first(Kind.CAMERA).keys().getFirst().value().get(1) > first.value().get(1) + 0.9);
		hands.drop();
		hands.settled();
		List<Key> theirs = hands.scene().first(Kind.CAMERA).keys();
		check(theirs.getFirst().value().get(1) > first.value().get(1) + 0.9 && theirs.get(1).equals(keys.get(1)), "what somebody else has done stays: " + theirs);
		steps = told().get("history_count").getAsInt();
		grip = Objects.requireNonNull(hands.gripInPicture("out"));
		double low = hands.look(studio -> studio.flow().place(3.0)[1]);
		hands.breath();
		// Whoever pulls takes the turn, and the line below the picture grows for it. So places are measured from the upper edge of the picture.
		int top = hands.pictureBox()[1];
		hands.drag(grip[0], grip[1], grip[0], grip[1] - 110);
		hands.settled();
		Key bent = Objects.requireNonNull(hands.scene().first(Kind.CAMERA).key(second));
		check(told().get("history_count").getAsInt() == steps + 1, "one pull is one step");
		check(bent.value().equals(keys.get(1).value()) && bent.t() == 2 && bent.out() != null && bent.out().get(1) > 0.1, "the keyframe stays and its path rises: " + bent);
		check(bent.in() != null && Math.abs(bent.in().get(1) - bent.out().get(1)) < 1e-6, "both sides stay in line: " + bent);
		hands.until("the scene bends", () -> hands.look(studio -> studio.flow().place(3.0)[1]) > low + 0.1);
		float[] now = Objects.requireNonNull(hands.gripInPicture("out"));
		check(Math.abs(now[0] - grip[0]) < 3 && Math.abs(now[1] - hands.pictureBox()[1] - (grip[1] - top) + 110) < 3, "the handle lies where the mouse let go: " + Arrays.toString(now) + " " + Arrays.toString(grip));
		// With Alt only one side.
		hands.breath();
		context.getInput().holdKey(KEY_LALT);
		hands.drag(now[0], now[1], now[0], now[1] + 60);
		context.getInput().releaseKey(KEY_LALT);
		hands.settled();
		Key alone = Objects.requireNonNull(hands.scene().first(Kind.CAMERA).key(second));
		check(alone.in() != null && alone.out() != null && Math.abs(alone.in().get(1) - bent.in().get(1)) < 1e-6 && alone.out().get(1) < bent.out().get(1) - 0.05, "the other side stays: " + alone);
		// Along one axis.
		hands.breath();
		float[] arrow = Objects.requireNonNull(hands.gripInPicture("y"), "the arrow up");
		steps = told().get("history_count").getAsInt();
		hands.drag(arrow[0], arrow[1] + 4, arrow[0], arrow[1] - 76);
		hands.settled();
		Key up = Objects.requireNonNull(hands.scene().first(Kind.CAMERA).key(second));
		check(told().get("history_count").getAsInt() == steps + 1 && up.value().get(1) > alone.value().get(1) + 0.3 && up.value().get(0) == alone.value().get(0) && up.value().get(2) == alone.value().get(2), "up and nowhere else, as one step: " + up);
		hands.to(5, 5);
		context.waitTicks(5);
		shot(context, folder.resolve("bending-done.png"));
		// The same in a small window: everything can be taken there as well.
		context.getInput().resizeWindow(1280, 720);
		context.waitTicks(10);
		shot(context, folder.resolve("bending-small.png"));
		float[] small = Objects.requireNonNull(hands.gripInPicture("in"), "a handle in a small window");
		double rose = Objects.requireNonNull(up.in()).get(1);
		hands.breath();
		hands.drag(small[0], small[1], small[0], small[1] + 40);
		hands.settled();
		check(Math.abs(Objects.requireNonNull(Objects.requireNonNull(hands.scene().first(Kind.CAMERA).key(second)).in()).get(1) - rose) > 0.05, "a handle bends the path in a small window too");
		context.getInput().resizeWindow(1920, 1080);
		context.waitTicks(10);
		// Straight on one side, where the third keyframe goes on in a line.
		mark = Objects.requireNonNull(hands.keyInPicture(keys.get(2).id()));
		hands.clickAt(mark[0], mark[1], 1);
		hands.until("one handle", () -> hands.gripInPicture("in") != null);
		check(hands.gripInPicture("out") == null, "a straight path has no handle");
		hands.click(track + "/lock");
		context.waitTicks(3);
		check(hands.gripInPicture("in") == null && hands.gripInPicture("y") == null, "on a locked row nothing can be pulled");
		hands.click(track + "/lock");
		// At the beginning the handle lies on the keyframe and is drawn beside it. A small pull is a small bend.
		mark = Objects.requireNonNull(hands.keyInPicture(first.id()));
		hands.clickAt(mark[0], mark[1], 1);
		hands.until("the handle of the first one", () -> hands.gripInPicture("out") != null);
		hands.breath();
		float[] hollow = Objects.requireNonNull(hands.gripInPicture("out"));
		hands.drag(hollow[0], hollow[1], hollow[0], hollow[1] - 16);
		hands.settled();
		Key set = Objects.requireNonNull(hands.scene().first(Kind.CAMERA).key(first.id()));
		check(set.out() != null && set.out().get(1) > 0 && Math.abs(set.out().get(0)) + Math.abs(set.out().get(2)) < 0.2, "straight up, and not towards where it was drawn: " + set);
		// Another keyframe so near that a handle would be drawn on it is still the one that a click picks.
		float[] own = Objects.requireNonNull(hands.keyInPicture(first.id()));
		double block = hands.pixelsOfABlock(first.id());
		core.ok("turn_take", "--scene_id", scene);
		core.ok("keyframes_set_bulk", "--scene_id", scene, "--keyframes", "[" + key(track, 1, String.format(Locale.ROOT, "{\"pos\": [%s, %s, %s], \"yaw\": %s, \"pitch\": 0}", first.value().get(0) - cos * 34 / block, set.value().get(1), first.value().get(2) - sin * 34 / block, yaw), "smooth") + "]");
		core.ok("turn_release", "--scene_id", scene);
		hands.until("a neighbour", () -> hands.scene().first(Kind.CAMERA).keys().size() == 5);
		hands.shown();
		UUID close = hands.scene().first(Kind.CAMERA).keys().get(1).id();
		float[] there = Objects.requireNonNull(hands.keyInPicture(close));
		check(Math.hypot(there[0] - own[0], there[1] - own[1]) < 60, "it is near: " + Arrays.toString(own) + " " + Arrays.toString(there));
		hands.breath();
		hands.clickAt(there[0], there[1], 1);
		check(hands.look(studio -> studio.picks().keys()).equals(Set.of(close)), "the click picks the near one");
		// With one so near on both sides, both handles can be told apart.
		core.ok("turn_take", "--scene_id", scene);
		core.ok("keyframes_set_bulk", "--scene_id", scene, "--keyframes", "[" + key(track, 1.5, String.format(Locale.ROOT, "{\"pos\": [%s, %s, %s], \"yaw\": %s, \"pitch\": 0}", first.value().get(0) - cos * 60 / block, set.value().get(1), first.value().get(2) - sin * 60 / block, yaw), "smooth") + "]");
		core.ok("turn_release", "--scene_id", scene);
		hands.until("one on the other side", () -> hands.scene().first(Kind.CAMERA).keys().size() == 6);
		hands.shown();
		hands.until("both handles", () -> hands.gripInPicture("in") != null && hands.gripInPicture("out") != null);
		float[] into = Objects.requireNonNull(hands.gripInPicture("in")), out = Objects.requireNonNull(hands.gripInPicture("out"));
		check(Math.hypot(into[0] - out[0], into[1] - out[1]) > 20, "they do not lie on each other: " + Arrays.toString(into) + " " + Arrays.toString(out));
		core.ok("turn_take", "--scene_id", scene);
		core.ok("keyframe_remove", "--scene_id", scene, "--keyframe_id", hands.scene().first(Kind.CAMERA).keys().get(2).id().toString());
		core.ok("keyframe_remove", "--scene_id", scene, "--keyframe_id", close.toString());
		core.ok("turn_release", "--scene_id", scene);
		hands.until("it is gone again", () -> hands.scene().first(Kind.CAMERA).keys().size() == 4);
		Key again = Objects.requireNonNull(hands.scene().first(Kind.CAMERA).key(first.id()));
		mark = Objects.requireNonNull(hands.keyInPicture(first.id()));
		hands.breath();
		hands.clickAt(mark[0], mark[1], 1);
		hands.until("its handle", () -> hands.gripInPicture("out") != null);
		// Somebody else removes the next keyframe while the handle is held.
		hands.breath();
		hollow = Objects.requireNonNull(hands.gripInPicture("out"));
		hands.dragOnly(hollow[0], hollow[1], hollow[0], hollow[1] - 30);
		core.ok("turn_take", "--scene_id", scene);
		core.ok("keyframe_remove", "--scene_id", scene, "--keyframe_id", second.toString());
		core.ok("turn_release", "--scene_id", scene);
		hands.until("it is gone", () -> hands.scene().first(Kind.CAMERA).key(second) == null);
		context.waitTicks(5);
		hands.drop();
		hands.settled();
		check(hands.isOpen() && hands.scene().first(Kind.CAMERA).keys().size() == 3 && again.equals(hands.scene().first(Kind.CAMERA).key(first.id())), "the editor is still there, and the pull is given up");
		say("the path bends by its handles in the picture, and a keyframe moves along one axis");
	}

	/** Leaning while flying, with and without a row for it. */
	private void lean(ClientGameTestContext context) {
		newScene();
		UUID camera = hands.scene().first(Kind.CAMERA).id();
		for (double t : new double[] {1, 4, 8}) {
			hands.go(t);
			hands.fly(20 * t, 0, KEY_W, 8);
			hands.press(KEY_C);
			hands.until("the scene shows it", () -> hands.look(Studio::view) == Studio.View.SCENE);
			hands.breath();
		}
		check(hands.scene().first(Kind.ROLL) == null, "nobody has leaned, so there is no row");
		int steps = told().get("history_count").getAsInt();
		hands.press(KEY_E);
		check(hands.look(Studio::view) == Studio.View.SCENE, "without flying the key does nothing");
		hands.go(4);
		hands.fly(0, 0, KEY_E, 14);
		double lean = hands.look(studio -> studio.replay().viewer().flight().roll());
		check(lean > 3 && hands.look(Studio::view) == Studio.View.FREE, "to the right: " + lean);
		hands.breath();
		double[] before = eye(context);
		shot(context, PICTURES.resolveSibling("editor-work").resolve("lean-before.png"));
		hands.press(KEY_C);
		hands.until("the scene leans", () -> hands.look(Studio::view) == Studio.View.SCENE);
		hands.shown();
		shot(context, PICTURES.resolveSibling("editor-work").resolve("lean-after.png"));
		check(off(before, eye(context)) < 1e-3, "the same picture: " + Arrays.toString(before) + " " + Arrays.toString(eye(context)));
		Track row = Objects.requireNonNull(hands.scene().first(Kind.ROLL));
		check(row.keys().size() == 3 && row.keys().get(0).value().get(0) == 0 && Math.abs(row.keys().get(1).value().get(0) - lean) < 1e-3 && row.keys().get(2).value().get(0) == 0, "upright at the ones beside it: " + row.keys());
		check(told().get("history_count").getAsInt() == steps + 1, "one step");
		check(hands.look(studio -> studio.picks().keys()).equals(Set.of(hands.scene().track(camera).keys().get(1).id())), "the camera is picked");
		// There is a row now, so it gets one more keyframe.
		hands.go(6);
		hands.fly(10, 0, KEY_Q, 20);
		double back = hands.look(studio -> studio.replay().viewer().flight().roll());
		check(back < lean, "to the left: " + back);
		hands.breath();
		before = eye(context);
		hands.click(camera + "/add");
		hands.until("the scene leans the other way", () -> hands.look(Studio::view) == Studio.View.SCENE);
		hands.shown();
		check(off(before, eye(context)) < 1e-3 && hands.scene().first(Kind.ROLL).keys().size() == 4 && hands.scene().tracks().size() == 2, "one more on the same row: " + hands.scene().first(Kind.ROLL).keys());
		hands.breath();
		hands.command(KEY_Z);
		hands.settled();
		check(hands.scene().first(Kind.ROLL).keys().size() == 3 && hands.scene().track(camera).keys().size() == 3, "one undo takes back both");
		// Another view leans on, and the one after it, which is finished, stays upright. So does all that lies between the first two.
		hands.go(11);
		hands.fly(10, 0, 0, 0);
		hands.press(KEY_C);
		hands.until("one more view", () -> hands.look(Studio::view) == Studio.View.SCENE);
		hands.breath();
		hands.go(8);
		hands.fly(0, 0, KEY_E, 14);
		hands.press(KEY_C);
		hands.until("the view before it leans", () -> hands.look(Studio::view) == Studio.View.SCENE);
		hands.settled();
		row = Objects.requireNonNull(hands.scene().first(Kind.ROLL));
		check(row.keys().size() == 4 && row.keys().get(2).value().get(0) > 3 && row.keys().get(3).t() == 11 && row.keys().get(3).value().get(0) == 0, "the last view stays upright: " + row.keys());
		hands.go(2.5);
		double between = hands.look(studio -> Objects.requireNonNull(studio.camera()).roll());
		hands.command(KEY_Z);
		hands.settled();
		hands.shown();
		check(Math.abs(hands.look(studio -> Objects.requireNonNull(studio.camera()).roll()) - between) < 1e-6, "between the first two it leans as before");
		// Back to upright in a scene without a lean is no lean.
		newScene();
		hands.go(1);
		hands.fly(5, 0, KEY_E, 6);
		for (int i = 0; i < 40 && hands.look(studio -> studio.replay().viewer().flight().roll()) != 0; i++) hands.fly(0, 0, KEY_Q, 1);
		check(hands.look(studio -> studio.replay().viewer().flight().roll()) == 0, "it rests upright");
		hands.press(KEY_C);
		hands.until("the view", () -> hands.look(Studio::view) == Studio.View.SCENE);
		hands.settled();
		check(hands.scene().first(Kind.ROLL) == null, "no row for nothing");
		say("leaned by %.1f degrees while flying, and the scene leans with it", lean);
	}

	private static Set<Path> files(Path folder) {
		if (!Files.isDirectory(folder)) return Set.of();
		try (var all = Files.list(folder)) {
			return all.collect(Collectors.toSet());
		} catch (java.io.IOException e) {
			throw new AssertionError(e);
		}
	}

	// ---- every kind of track

	private void tracks(ClientGameTestContext context) {
		String scene = newScene();
		hands.go(3);
		for (Kind kind : Kind.values()) {
			if (kind == Kind.CAMERA) continue;
			hands.breath();
			hands.click("addtrack");
			hands.click("kind" + kind);
			if (kind.hasTarget()) {
				if (kind == Kind.TRACK_ENTITY) {
					// By a click on somebody in the picture.
					hands.click("inpicture");
					double[] at = somebody(context);
					hands.clickAt(at[0], at[1], 1);
				} else {
					hands.until("the list of targets", () -> !targets().isEmpty());
					hands.click(targets().getFirst());
				}
			}
			int wanted = kind.range ? 2 : 1;
			hands.until("keyframes for " + kind, () -> hands.scene().first(kind) != null && hands.scene().first(kind).keys().size() == wanted);
			hands.settled();
			hands.until("they are picked", () -> hands.look(studio -> studio.picks().keys().size()) == wanted);
			Key before = hands.scene().first(kind).keys().getFirst();
			if (kind.isColor()) {
				float[] color = hands.field("color");
				hands.clickAt(color[0] + 20, color[1] + color[3] / 2, 1);
				hands.click("ready4");
				hands.settled();
				hands.press(KEY_ESCAPE);
				hands.until("the colors are gone", () -> !hands.has("ready4"));
			} else for (int i = 0; i < kind.fields.size(); i++) {
				float[] field = hands.field("v" + i);
				// Away from where it ends.
				int way = before.value().get(i) >= kind.fields.get(i).most() ? -30 : 30;
				hands.drag(field[0] + field[2] / 2, field[1] + 12, field[0] + field[2] / 2 + way, field[1] + 12);
				hands.settled();
				hands.breath();
			}
			Key after = hands.scene().first(kind).key(before.id());
			for (int i = 0; i < kind.fields.size(); i++) check(after.value().get(i) != before.value().get(i), kind + " field " + i + " was dragged: " + before + " " + after);
			if (kind.hasTarget()) check(hands.scene().first(kind).target() != null, "it has a target");
		}
		check(hands.scene().tracks().size() == Kind.values().length, "all kinds: " + hands.scene().tracks().size());
		shot(context, PICTURES.resolveSibling("editor-work").resolve("tracks.png"));
		// The core works with it.
		JsonObject camera = core.ok("camera_at", "--scene_id", scene, "--t", "3.5").getAsJsonArray("items").get(0).getAsJsonObject();
		check(camera.get("fov").getAsDouble() == hands.scene().first(Kind.FOV).keys().getFirst().value().get(0), "the core uses it: " + camera);

		// Settings of a track: name, off, order, color, remove, all of them with undo.
		Track fov = hands.scene().first(Kind.FOV);
		hands.breath();
		hands.track(fov.id());
		hands.click("trackname");
		hands.type("Lens");
		hands.press(KEY_RETURN);
		hands.breath();
		hands.click("enabled");
		hands.settled();
		check(hands.scene().track(fov.id()).name().equals("Lens") && !hands.scene().track(fov.id()).enabled(), "renamed and off");
		int place = hands.scene().tracks().indexOf(hands.scene().track(fov.id()));
		hands.breath();
		hands.click("up");
		hands.settled();
		check(hands.scene().tracks().indexOf(hands.scene().track(fov.id())) == place - 1, "one up");
		hands.breath();
		hands.click("color6");
		hands.settled();
		check(hands.scene().track(fov.id()).color() == 0xFF3377, "another color");
		hands.breath();
		hands.press(KEY_DELETE);
		hands.settled();
		check(hands.scene().track(fov.id()) == null, "removed");
		hands.breath();
		hands.command(KEY_Z);
		hands.settled();
		check(hands.scene().track(fov.id()) != null && hands.scene().track(fov.id()).keys().size() == 1, "and back with its keyframe");

		// A target that nobody ever saw, as an AI may give it.
		core.ok("turn_take", "--scene_id", scene);
		String lost = core.ok("track_add", "--scene_id", scene, "--kind", "orbit", "--settings", "{\"target_uuid\": \"" + UUID.randomUUID() + "\"}").get("track_id").getAsString();
		core.ok("keyframes_set_bulk", "--scene_id", scene, "--keyframes", "[{\"track_id\": \"" + lost + "\", \"t\": 1, \"value\": {\"radius\": 5, \"height\": 1, \"degrees_per_second\": 10}}, {\"track_id\": \"" + lost + "\", \"t\": 6, \"value\": {\"radius\": 5, \"height\": 1, \"degrees_per_second\": 10}}]");
		hands.until("a warning on the timeline", () -> hands.look(studio -> studio.flow() != null && studio.flow().of(UUID.fromString(lost)).stream().anyMatch(one -> one.kind().equals("target_missing") && Math.abs(one.from() - 1) < 0.1 && Math.abs(one.to() - 6) < 0.1)));
		core.ok("turn_release", "--scene_id", scene);
	}

	// ---- the names of the rows

	private List<Kind> order() {
		return hands.scene().tracks().stream().map(Track::kind).toList();
	}

	/** Four rows with keyframes, made by the user, so that nobody else has the scene. */
	private void fill(String scene) {
		core.ok("turn_take", "--scene_id", scene);
		String camera = hands.scene().first(Kind.CAMERA).id().toString(), fov = track(scene, "fov"), roll = track(scene, "roll"), speed = track(scene, "speed");
		List<String> all = new java.util.ArrayList<>();
		for (double t : new double[] {1, 4, 7}) all.add(key(camera, t, String.format(Locale.ROOT, "{\"pos\": [%s, 90, %s], \"yaw\": %s, \"pitch\": 10}", hands.look(studio -> studio.camera().x()) + t, hands.look(studio -> studio.camera().z()), 60 + 10 * t), "smooth"));
		all.add(keys(fov, "smooth", 2, 30, 5, 100));
		all.add(keys(roll, "linear", 1, 0, 6, 20));
		all.add(keys(speed, "linear", 0, 0.5));
		core.ok("keyframes_set_bulk", "--scene_id", scene, "--keyframes", "[" + String.join(", ", all) + "]");
		core.ok("turn_release", "--scene_id", scene);
		hands.until("the rows are there", () -> hands.scene().tracks().size() == 4 && hands.scene().tracks().stream().noneMatch(one -> one.keys().isEmpty()));
		hands.shown();
	}

	/** On and off, alone, locked, to another place, from keyframe to keyframe, and higher. */
	private void rows(ClientGameTestContext context) {
		String scene = newScene();
		fill(scene);
		UUID camera = hands.scene().first(Kind.CAMERA).id(), fov = hands.scene().first(Kind.FOV).id(), roll = hands.scene().first(Kind.ROLL).id();
		hands.go(3);
		double angle = hands.look(studio -> studio.camera().fov()), lean = hands.look(studio -> studio.camera().roll()), tick = hands.look(studio -> studio.camera().worldTick());
		// Off and on again, with one click each.
		hands.click(fov + "/on");
		hands.settled();
		hands.until("the angle of view is the usual one", () -> hands.look(studio -> studio.camera().fov()) == 70);
		check(!hands.scene().track(fov).enabled(), "off");
		shot(context, PICTURES.resolveSibling("editor-work").resolve("rows-off.png"));
		hands.click(fov + "/on");
		hands.settled();
		hands.until("the angle of view is back", () -> Math.abs(hands.look(studio -> studio.camera().fov()) - angle) < 1e-9);
		// Alone. Nobody but this picture knows of it.
		int steps = told().get("history_count").getAsInt();
		double[] place = hands.look(studio -> new double[] {studio.camera().x(), studio.camera().y(), studio.camera().z()});
		hands.click(roll + "/only");
		hands.until("only the tilt is seen", () -> hands.look(studio -> studio.camera().fov() == 70 && Math.abs(studio.camera().roll() - lean) < 1e-9));
		check(hands.look(studio -> studio.camera().worldTick() == tick && studio.camera().eyes() == null && Arrays.equals(place, new double[] {studio.camera().x(), studio.camera().y(), studio.camera().z()})), "it is still the same moment, from the same place");
		check(core.ok("camera_at", "--scene_id", scene, "--t", "3").getAsJsonArray("items").get(0).getAsJsonObject().get("fov").getAsDouble() == angle, "the video has all rows");
		hands.shown();
		check(told().get("history_count").getAsInt() == steps, "the scene has heard nothing of it");
		shot(context, PICTURES.resolveSibling("editor-work").resolve("rows-only.png"));
		hands.window("video");
		shot(context, PICTURES.resolveSibling("editor-work").resolve("rows-only-video.png"));
		hands.press(KEY_ESCAPE);
		hands.compact(true);
		shot(context, PICTURES.resolveSibling("editor-work").resolve("rows-only-compact.png"));
		check(hands.has("allrows"), "the way back is there with little room as well");
		hands.compact(false);
		// Alone, the camera shows a view that the video does not have, because another row moves the camera there.
		core.ok("turn_take", "--scene_id", scene);
		String orbit = track(scene, "orbit", "--settings", "{\"center\": [0, 100, 0]}");
		core.ok("keyframes_set_bulk", "--scene_id", scene, "--keyframes", "[" + key(orbit, 0, "{\"radius\": 5, \"height\": 2, \"degrees_per_second\": 30}", "smooth") + ", " + key(orbit, 9, "{\"radius\": 5, \"height\": 2, \"degrees_per_second\": 30}", "smooth") + "]");
		core.ok("turn_release", "--scene_id", scene);
		hands.until("the orbit has the camera", () -> hands.look(studio -> Math.abs(studio.camera().x()) < 10));
		hands.track(camera);
		context.getInput().holdKey(KEY_LALT);
		hands.click(camera + "/only");
		context.getInput().releaseKey(KEY_LALT);
		hands.until("the camera alone", () -> hands.look(studio -> Math.abs(studio.camera().x() - place[0]) < 1e-9 && studio.camera().roll() == 0));
		hands.fly(30, 0, KEY_W, 6);
		hands.click(camera + "/add");
		hands.until("it is said that the video has another camera", () -> hands.look(studio -> studio.note() != null && studio.note().text().equals(teseract.editor.Say.say("view.hidden"))));
		check(hands.look(studio -> studio.view() == Studio.View.FREE && studio.rows().isAlone()), "the view stays");
		hands.look(studio -> {
			studio.forgetNote();
			studio.desk().undo();
			studio.desk().removeTrack(UUID.fromString(orbit));
			studio.seeScene();
			return 0;
		});
		hands.settled();
		hands.click("allrows");
		hands.until("all of them", () -> hands.look(studio -> Math.abs(studio.camera().fov() - angle) < 1e-9 && !studio.rows().isAlone()));
		// It is over with the look at the scene, and a lock is not.
		hands.click(fov + "/only");
		hands.click(fov + "/lock");
		hands.look(studio -> {
			UUID other = studio.shelf().scenes().stream().map(teseract.editor.model.Shelf.Card::id).filter(one -> !one.toString().equals(scene)).findFirst().orElseThrow();
			studio.open(other);
			studio.open(UUID.fromString(scene));
			return 0;
		});
		hands.shown();
		check(hands.look(studio -> !studio.rows().isAlone() && studio.rows().isLocked(fov)), "all rows again, and still locked");
		hands.click(fov + "/lock");
		hands.go(3);
		int after = told().get("history_count").getAsInt();
		// Locked: neither a drag nor a box nor the key takes anything away, and the button waits.
		Key held = hands.scene().track(fov).keys().getFirst();
		hands.click(fov + "/lock");
		float[] at = hands.key(held.id()), to = hands.ruler(4);
		hands.drag(at[0], at[1], to[0], at[1]);
		hands.command(KEY_A);
		check(hands.look(studio -> studio.picks().keys().size()) == 6 && !hands.look(studio -> studio.picks().has(held.id())), "all but the locked ones: " + hands.look(studio -> studio.picks().keys().size()));
		hands.click(fov + "/add");
		hands.track(fov);
		hands.expectsTrouble = true;
		hands.press(KEY_DELETE);
		hands.settled();
		check(hands.look(studio -> studio.note() != null && studio.note().text().contains("locked")), "it is said why");
		hands.expectsTrouble = false;
		hands.look(studio -> {
			studio.forgetNote();
			return 0;
		});
		check(hands.scene().track(fov) != null && hands.scene().track(fov).keys().size() == 2 && hands.scene().track(fov).keys().getFirst().equals(held) && told().get("history_count").getAsInt() == after, "nothing has changed");
		shot(context, PICTURES.resolveSibling("editor-work").resolve("rows-locked.png"));
		// It keeps nobody else out.
		core.ok("turn_take", "--scene_id", scene);
		core.ok("keyframe_set", "--scene_id", scene, "--track_id", fov.toString(), "--t", "2", "--value", "35");
		core.ok("turn_release", "--scene_id", scene);
		hands.until("an AI can still change it", () -> hands.scene().track(fov).keys().getFirst().value().get(0) == 35);
		hands.click(fov + "/lock");
		hands.breath();
		// To another place.
		List<Kind> was = order();
		UUID uppermost = hands.scene().tracks().getFirst().id();
		float[] lanes = hands.lanes(), head = hands.spot(uppermost + "/header");
		float x = head[0] + 60 * hands.scale();
		hands.dragOnly(x, lanes[3] + lanes[5] / 2, x, lanes[3] + lanes[5] * 2.9);
		shot(context, PICTURES.resolveSibling("editor-work").resolve("rows-carried.png"));
		hands.drop();
		hands.settled();
		List<Kind> now = new java.util.ArrayList<>(was);
		now.add(2, now.removeFirst());
		check(order().equals(now), "carried down: " + was + " became " + order() + ", not " + now);
		// Given up.
		head = hands.spot(uppermost + "/header");
		hands.dragOnly(x, head[1] + head[3] / 2, x, lanes[3] + 2);
		hands.press(KEY_ESCAPE);
		hands.drop();
		hands.settled();
		check(order().equals(now), "given up: " + order());
		// From keyframe to keyframe of one row.
		hands.go(3);
		for (double[] one : new double[][] {{1, 5}, {-1, 2}}) {
			hands.click(fov + (one[0] > 0 ? "/next" : "/previous"));
			hands.shown();
			check(Math.abs(hands.look(studio -> studio.clock().time()) - one[1]) < 0.01, "at " + hands.look(studio -> studio.clock().time()) + ", not " + one[1]);
		}
		// Higher, with the edge and with the wheel, and as before with two clicks.
		float before = hands.lanes()[5];
		head = hands.spot(hands.scene().tracks().get(1).id() + "/header");
		hands.drag(x, head[1] + head[3], x, head[1] + head[3] + 24 * hands.scale() * 2);
		check(Math.abs(hands.lanes()[5] - before - 24 * hands.scale()) < 2, "every row is 24 higher: " + before + " " + hands.lanes()[5]);
		hands.breath();
		shot(context, PICTURES.resolveSibling("editor-work").resolve("rows-high.png"));
		hands.track(camera);
		shot(context, PICTURES.resolveSibling("editor-work").resolve("rows-high-camera.png"));
		float high = hands.lanes()[5];
		context.getInput().holdKey(KEY_LALT);
		hands.to(x, lanes[3] + 10);
		context.getInput().scroll(-1);
		context.waitTicks(2);
		context.getInput().releaseKey(KEY_LALT);
		check(hands.lanes()[5] < high, "lower with the wheel");
		context.runOnClient(_ -> EditorHands.rowHeight(36));
		context.waitTicks(2);
		// The same with little room, and in the other language.
		for (String language : List.of("ko_kr", "en_us")) {
			language(context, language);
			hands.track(roll);
			hands.fly(10, 0, KEY_W, 4);
			for (int[] size : new int[][] {{1920, 1080}, {1280, 720}}) {
				context.getInput().resizeWindow(size[0], size[1]);
				context.waitTicks(5);
				shot(context, PICTURES.resolveSibling("editor-work").resolve("rows-" + language + "-" + size[0] + ".png"));
				hands.click("addtrack");
				context.waitTicks(5);
				shot(context, PICTURES.resolveSibling("editor-work").resolve("rows-add-" + language + "-" + size[0] + ".png"));
				hands.press(KEY_ESCAPE);
			}
			hands.compact(true);
			shot(context, PICTURES.resolveSibling("editor-work").resolve("rows-compact-" + language + ".png"));
			hands.compact(false);
			context.getInput().resizeWindow(1920, 1080);
			context.waitTicks(5);
		}
		say("rows: on, alone, locked, carried, from keyframe to keyframe, and higher");
	}

	// ---- many keyframes at once

	private void many(ClientGameTestContext context) {
		String scene = newScene();
		fill(scene);
		UUID camera = hands.scene().first(Kind.CAMERA).id(), fov = hands.scene().first(Kind.FOV).id();
		// A box over two rows, moved together.
		float[] lanes = hands.lanes();
		int first = hands.scene().tracks().indexOf(hands.scene().track(camera)), second = hands.scene().tracks().indexOf(hands.scene().track(fov));
		check(Math.abs(first - second) == 1, "they are neighbours");
		float upper = lanes[3] + lanes[5] * Math.min(first, second) + 4, lower = lanes[3] + lanes[5] * (Math.max(first, second) + 1) - 4;
		hands.drag(hands.ruler(3)[0], upper, hands.ruler(8)[0], lower);
		check(hands.look(studio -> studio.picks().keys().size()) == 3, "two of the camera and one angle: " + hands.look(studio -> studio.picks().keys().size()));
		// One frame on, and five back, with the keys.
		context.getInput().holdKey(KEY_LALT);
		hands.press(KEY_RIGHT);
		context.getInput().releaseKey(KEY_LALT);
		hands.settled();
		near(List.of(1.0, 4 + 1 / 60.0, 7 + 1 / 60.0), camera(), "one frame on");
		check(Math.abs(camera().get(1) - 4 - 1 / 60.0) < 1e-6, "exactly one: " + camera());
		context.getInput().holdKey(KEY_LALT);
		context.getInput().holdShift();
		hands.press(KEY_LEFT);
		context.getInput().releaseShift();
		context.getInput().releaseKey(KEY_LALT);
		hands.settled();
		check(Math.abs(camera().get(1) - 4 + 4 / 60.0) < 1e-6, "five back: " + camera());
		// Longer, at the right end. The left one stays.
		hands.breath();
		double[] span = hands.look(studio -> studio.picks().span(studio.scene()));
		int steps = told().get("history_count").getAsInt();
		float y = lanes[3] - 8 * hands.scale(), end = hands.ruler(span[1])[0] + 3 * hands.scale();
		hands.dragOnly(end, y, end + hands.ruler(span[1] + 4)[0] - hands.ruler(span[1])[0], y);
		shot(context, PICTURES.resolveSibling("editor-work").resolve("many-stretched.png"));
		hands.drop();
		hands.settled();
		double[] after = hands.look(studio -> studio.picks().span(studio.scene()));
		check(Math.abs(after[0] - span[0]) < 1e-6 && Math.abs(after[1] - span[1] - 4) < 0.15, "longer: " + Arrays.toString(span) + " " + Arrays.toString(after));
		double part = (hands.times(Kind.FOV).get(1) - after[0]) / (after[1] - after[0]), share = (5 - 4 / 60.0 - span[0]) / (span[1] - span[0]);
		check(Math.abs(part - share) < 1e-6, "the one between keeps its share: " + part + " " + share);
		check(told().get("history_count").getAsInt() == steps + 1, "one step");
		hands.breath();
		hands.command(KEY_Z);
		hands.settled();
		check(Arrays.equals(hands.look(studio -> studio.picks().span(studio.scene())), span), "one undo brings the old distances back");
		// Given up.
		hands.dragOnly(end, y, end + 100, y);
		hands.press(KEY_ESCAPE);
		hands.drop();
		hands.settled();
		check(Arrays.equals(hands.look(studio -> studio.picks().span(studio.scene())), span), "given up");
		// A copy of all three, with Alt.
		UUID last = hands.scene().track(camera).keys().getLast().id();
		float[] from = hands.key(last);
		context.getInput().holdKey(KEY_LALT);
		hands.dragOnly(from[0], from[1], hands.ruler(13)[0], from[1]);
		shot(context, PICTURES.resolveSibling("editor-work").resolve("many-copied.png"));
		hands.drop();
		context.getInput().releaseKey(KEY_LALT);
		hands.settled();
		check(hands.times(Kind.CAMERA).size() == 5 && hands.times(Kind.FOV).size() == 3, "copies: " + hands.times(Kind.CAMERA) + " " + hands.times(Kind.FOV));
		hands.until("the copies are picked", () -> hands.look(studio -> studio.picks().keys().size() == 3 && !studio.picks().has(last)));
		// The timeline goes to them, and back.
		context.getInput().holdShift();
		hands.press(KEY_Z);
		double[] near = hands.look(studio -> new double[] {studio.axis().from(), studio.axis().to()});
		double[] copied = hands.look(studio -> studio.picks().span(studio.scene()));
		check(near[0] < copied[0] && near[1] > copied[1] && near[1] - near[0] < 1.6 * (copied[1] - copied[0]), "close to them: " + Arrays.toString(near) + " " + Arrays.toString(copied));
		hands.press(KEY_Z);
		context.getInput().releaseShift();
		check(hands.look(studio -> studio.axis().isWhole()), "and everything again");
		// Cut from two rows, and pasted into both.
		hands.breath();
		hands.command(KEY_X);
		hands.settled();
		check(hands.times(Kind.CAMERA).size() == 3 && hands.times(Kind.FOV).size() == 2, "cut");
		hands.go(16);
		hands.breath();
		hands.command(KEY_V);
		hands.settled();
		check(hands.times(Kind.CAMERA).size() == 5 && hands.times(Kind.FOV).size() == 3 && Math.abs(hands.times(Kind.CAMERA).get(3) - 16) < 0.06, "pasted: " + hands.times(Kind.CAMERA) + " " + hands.times(Kind.FOV));
		say("many at once: a box over two rows, moved by frames, stretched, copied, zoomed to, cut and pasted");
	}

	/** The names of those in the list, which are ids, from the top. */
	private List<String> targets() {
		var places = hands.places();
		return places.keySet().stream().filter(one -> one.length() == 36 && !one.contains("/")).sorted(java.util.Comparator.comparingDouble(one -> places.get(one)[1])).toList();
	}

	/** Somebody whom one can click in the picture. */
	private double[] somebody(ClientGameTestContext context) {
		double[] found = hands.creature();
		check(found != null, "somebody can be seen in the picture");
		return found;
	}

	/** A new scene without anything in it becomes a video with one click in the window for videos, and one undo takes that back. */
	private void whole(ClientGameTestContext context) {
		newScene();
		Path folder = PICTURES.resolveSibling("editor-work");
		for (String language : List.of("ko_kr", "en_us")) {
			language(context, language);
			context.waitTicks(5);
			shot(context, folder.resolve("empty-row-" + language + ".png"));
			hands.window("video");
			hands.until("the button", () -> hands.has("whole"));
			shot(context, folder.resolve("whole-before-" + language + ".png"));
			if (language.equals("ko_kr")) hands.click("close");
		}
		hands.click("whole");
		hands.settled();
		double seconds = hands.look(studio -> (studio.info().durationTicks() - 1) / 20.0);
		hands.until("a length", () -> hands.scene().seconds() > 0);
		check(hands.scene().begins() == 0 && Math.abs(hands.scene().ends() - seconds) <= 1 / hands.scene().fps(), "from " + hands.scene().begins() + " to " + hands.scene().ends() + " of " + seconds);
		hands.until("nothing more to choose", () -> !hands.has("whole"));
		shot(context, folder.resolve("whole-after.png"));
		hands.click("close");
		hands.breath();
		hands.command(KEY_Z);
		hands.settled();
		check(hands.scene().seconds() == 0 && hands.scene().in() == null && hands.scene().out() == null, "one undo takes it back");
	}

	private String newScene() {
		UUID before = hands.scene().id();
		hands.click("new");
		hands.until("a new scene", () -> hands.look(studio -> studio.open() != null && !studio.open().equals(before) && studio.scene() != null && studio.scene().tracks().size() == 1));
		hands.shown();
		return hands.scene().id().toString();
	}

	// ---- one more keyframe

	private static String keys(String track, String way, double... all) {
		StringBuilder text = new StringBuilder();
		for (int i = 0; i < all.length; i += 2) text.append(text.isEmpty() ? "" : ", ").append(String.format(Locale.ROOT, "{\"track_id\": \"%s\", \"t\": %s, \"value\": %s, \"interpolation\": \"%s\"}", track, all[i], all[i + 1], way));
		return text.toString();
	}

	private static String key(String track, double t, String value, String way) {
		return String.format(Locale.ROOT, "{\"track_id\": \"%s\", \"t\": %s, \"value\": %s, \"interpolation\": \"%s\"}", track, t, value, way);
	}

	private String track(String scene, String kind, String... more) {
		List<String> args = new java.util.ArrayList<>(List.of("--scene_id", scene, "--kind", kind));
		args.addAll(List.of(more));
		return core.ok("track_add", args.toArray(String[]::new)).get("track_id").getAsString();
	}

	/** Where the camera is, and everything else, twenty times in a second, without what only names the moment. */
	private com.google.gson.JsonArray seen(String scene) {
		StringBuilder times = new StringBuilder("0");
		for (int i = 1; i <= 240; i++) times.append(",").append(i / 20.0);
		return core.ok("camera_at", "--scene_id", scene, "--t", times.toString()).getAsJsonArray("items");
	}

	private static double apart(com.google.gson.JsonArray a, com.google.gson.JsonArray b, String[] where) {
		double most = 0;
		for (int i = 0; i < a.size(); i++) {
			JsonObject one = a.get(i).getAsJsonObject(), other = b.get(i).getAsJsonObject();
			for (String name : List.of("yaw", "pitch", "roll", "fov", "world_tick", "time_of_day", "x", "y", "z")) {
				int axis = "xyz".indexOf(name);
				double off = axis < 0 ? Math.abs(one.get(name).getAsDouble() - other.get(name).getAsDouble()) : Math.abs(one.getAsJsonArray("pos").get(axis).getAsDouble() - other.getAsJsonArray("pos").get(axis).getAsDouble());
				if (name.equals("yaw") || name.equals("roll")) off = Math.min(off % 360, 360 - off % 360);
				if (off > most) {
					most = off;
					where[0] = name + " at " + i / 20.0 + ": " + one.get(axis < 0 ? name : "pos") + " became " + other.get(axis < 0 ? name : "pos");
				}
			}
		}
		return most;
	}

	/** The button on every kind of track. What the scene shows stays as it was, whatever else moves in it. */
	private void adding(ClientGameTestContext context) {
		String target = hands.look(studio -> studio.replay().viewer().players().getFirst().id().toString());
		for (int part = 0; part < 2; part++) {
			String scene = newScene();
			core.ok("turn_take", "--scene_id", scene);
			List<String> tracks = new java.util.ArrayList<>(), all = new java.util.ArrayList<>();
			if (part == 0) {
				String camera = hands.scene().first(Kind.CAMERA).id().toString(), fov = track(scene, "fov"), roll = track(scene, "roll"), sky = track(scene, "time_of_day"), shake = track(scene, "camera_shake", "--settings", "{\"seed\": 7}");
				tracks.addAll(List.of(camera, fov, roll, sky, shake));
				double[][] places = {{0, 0, 90, 0, 350, 10}, {4, 20, 100, 5, 20, 40}, {10, 5, 95, 30, 100, -10}};
				for (double[] one : places) all.add(key(camera, one[0], String.format(Locale.ROOT, "{\"pos\": [%s, %s, %s], \"yaw\": %s, \"pitch\": %s}", one[1], one[2], one[3], one[4], one[5]), "smooth"));
				all.add(keys(fov, "smooth", 0, 70, 4, 30, 9, 90));
				all.add(keys(roll, "linear", 0, 0, 10, 20));
				all.add(keys(sky, "linear", 0, 12000, 10, 48000));
				for (double t : new double[] {0, 10}) all.add(key(shake, t, "{\"intensity\": 5, \"frequency\": " + (1 + t / 5) + "}", "smooth"));
			} else {
				String speed = track(scene, "speed"), lapse = track(scene, "timelapse"), follow = track(scene, "track_entity", "--settings", "{\"target_uuid\": \"" + target + "\", \"anchor\": \"body\"}"), orbit = track(scene, "orbit", "--settings", "{\"target_uuid\": \"" + target + "\"}");
				tracks.addAll(List.of(speed, follow, orbit));
				all.add(keys(speed, "smooth", 0, 1, 3, 0.2, 9, 1.5));
				all.add(keys(lapse, "linear", 4.5, 40, 5.5, 200));
				for (double[] one : new double[][] {{0, 1, -3}, {4, 2, -8}, {8, 0, -4}}) all.add(key(follow, one[0], String.format(Locale.ROOT, "{\"offset\": [%s, 1, %s]}", one[1], one[2]), "smooth"));
				for (double[] one : new double[][] {{1, 4, 10}, {6, 9, 60}, {11, 5, -20}}) all.add(key(orbit, one[0], String.format(Locale.ROOT, "{\"radius\": %s, \"height\": 2, \"degrees_per_second\": %s}", one[1], one[2]), "smooth"));
			}
			core.ok("keyframes_set_bulk", "--scene_id", scene, "--keyframes", "[" + String.join(", ", all) + "]");
			core.ok("turn_release", "--scene_id", scene);
			hands.until("the editor has them", () -> tracks.stream().allMatch(one -> hands.scene().track(UUID.fromString(one)) != null && hands.scene().track(UUID.fromString(one)).keys().size() > 1));
			hands.go(5);
			double now = hands.look(studio -> studio.clock().time());
			com.google.gson.JsonArray before = seen(scene);
			for (String one : tracks) {
				UUID id = UUID.fromString(one);
				int count = hands.scene().track(id).keys().size();
				hands.breath();
				hands.track(id);
				hands.click(one + "/add");
				hands.until("one more", () -> hands.scene().track(id) != null && hands.scene().track(id).keys().size() == count + 1);
				hands.settled();
				Key made = hands.scene().track(id).at(now);
				String kind = hands.scene().track(id).kind().toString();
				check(made != null && hands.look(studio -> studio.picks().keys()).equals(Set.of(made.id())), kind + ": the new one is picked: " + made + " at " + now + ", " + hands.look(studio -> studio.picks().keys()));
				check(hands.look(studio -> teseract.editor.Say.step(studio.desk().undoable(), studio.scene())).startsWith("Added keyframe"), "one keyframe, whatever it took: " + hands.look(studio -> teseract.editor.Say.step(studio.desk().undoable(), studio.scene())));
				String[] where = {""};
				double off = apart(before, seen(scene), where);
				check(off < 1e-3, kind + " has changed by " + off + ", " + where[0]);
				say("one more keyframe for %s: %s, and nothing moves by more than %.1e", kind, made.value(), off);
				// Once more is no other one.
				hands.click(one + "/add");
				hands.settled();
				check(hands.scene().track(id).keys().size() == count + 1, "one is enough");
			}
			shot(context, PICTURES.resolveSibling("editor-work").resolve("adding-" + part + ".png"));
		}
	}

	/** An orbit that begins earlier and ends later, with what the tip says of it and what the history says of the first part. */
	private void longer(ClientGameTestContext context) {
		String scene = newScene();
		core.ok("turn_take", "--scene_id", scene);
		String orbit = track(scene, "orbit", "--settings", "{\"center\": [0, 100, 0], \"start_angle\": 10}"), fov = track(scene, "fov");
		core.ok("keyframes_set_bulk", "--scene_id", scene, "--keyframes", "[" + key(orbit, 3, "{\"radius\": 5, \"height\": 2, \"degrees_per_second\": 30}", "smooth") + ", " + key(orbit, 6, "{\"radius\": 5, \"height\": 2, \"degrees_per_second\": 30}", "smooth") + ", " + keys(fov, "smooth", 0, 70, 4, 30, 9, 90) + "]");
		core.ok("turn_release", "--scene_id", scene);
		UUID id = UUID.fromString(orbit), lens = UUID.fromString(fov);
		hands.until("the editor has them", () -> hands.scene().track(id) != null && hands.scene().track(id).keys().size() == 2 && hands.scene().track(lens) != null && hands.scene().track(lens).keys().size() == 3);
		String before = core.ok("camera_at", "--scene_id", scene, "--t", "3,4,5.5,6").getAsJsonArray("items").asList().stream().map(one -> place(one.getAsJsonObject())).toList().toString();
		for (double t : new double[] {1, 8}) {
			hands.go(t);
			hands.breath();
			float[] at = hands.spot(orbit + "/add");
			hands.to(at[0] + 8, at[1] + 8);
			context.waitTicks(20);
			shot(context, PICTURES.resolveSibling("editor-work").resolve("longer-" + (int) t + ".png"));
			hands.click(orbit + "/add");
			hands.until("one more", () -> hands.scene().track(id).keys().size() == (t < 3 ? 3 : 4));
			hands.settled();
			String now = core.ok("camera_at", "--scene_id", scene, "--t", "3,4,5.5,6").getAsJsonArray("items").asList().stream().map(one -> place(one.getAsJsonObject())).toList().toString();
			check(now.equals(before), "the orbit is where it was: " + now + ", not " + before);
		}
		hands.go(2);
		hands.breath();
		hands.click(fov + "/add");
		hands.until("one more", () -> hands.scene().track(lens).keys().size() == 4);
		hands.settled();
		String said = hands.look(studio -> teseract.editor.Say.step(studio.desk().undoable(), studio.scene()));
		check(said.startsWith("Added keyframe: FOV (") && said.contains("Bezier"), "the history says it: " + said);
		check(hands.scene().byAi().size() == 5, "what the AI made is still that of the AI: " + hands.scene().byAi().size());
		shot(context, PICTURES.resolveSibling("editor-work").resolve("longer.png"));
	}

	private static String place(JsonObject camera) {
		var pos = camera.getAsJsonArray("pos");
		return String.format(Locale.ROOT, "%.4f %.4f %.4f %.3f", pos.get(0).getAsDouble(), pos.get(1).getAsDouble(), pos.get(2).getAsDouble(), camera.get("yaw").getAsDouble());
	}

	// ---- one tick

	private void steps(ClientGameTestContext context) {
		String scene = newScene();
		core.ok("turn_take", "--scene_id", scene);
		String speed = track(scene, "speed");
		core.ok("keyframes_set_bulk", "--scene_id", scene, "--keyframes", "[" + keys(speed, "hold", 0, 1, 2, 0.35) + "]");
		core.ok("turn_release", "--scene_id", scene);
		hands.until("the slow part", () -> hands.scene().first(Kind.SPEED) != null && hands.look(studio -> studio.flow() != null && Math.abs(studio.flow().tick(4) - 54) < 0.01));
		// At the usual speed, and where a tick lasts for many frames of the video.
		for (double from : new double[] {1, 3}) {
			hands.go(from);
			long tick = hands.look(Studio::tick);
			String[][] ways = {{"key", "1"}, {"button", "1"}, {"key", "-1"}, {"button", "-1"}, {"button", "-1"}};
			for (String[] one : ways) {
				tick += Integer.parseInt(one[1]);
				if (one[0].equals("key")) hands.press(one[1].equals("1") ? KEY_PERIOD : KEY_COMMA);
				else hands.click(one[1].equals("1") ? "tickon" : "tickback");
				hands.shown();
				long now = hands.look(Studio::tick);
				double world = hands.look(studio -> studio.replay().time());
				check(now == tick && Math.abs(world - tick) < 0.01, one[0] + " " + one[1] + " from " + from + ": tick " + now + " and the world at " + world + ", not " + tick);
			}
		}
		shot(context, PICTURES.resolveSibling("editor-work").resolve("tick.png"));
		say("one tick on and back, with keys and buttons");
	}

	// ---- the players of the recording, and the speed of flying

	private void players(ClientGameTestContext context) {
		hands.go(2);
		hands.until("a player", () -> hands.names().stream().anyMatch(one -> one.endsWith("/eyes")));
		String who = hands.ending("/eyes").replace("/eyes", "");
		hands.click(who + "/eyes");
		hands.shown();
		check(hands.look(studio -> studio.view() == Studio.View.EYES && UUID.fromString(who).equals(studio.replay().viewer().through())), "through these eyes");
		shot(context, PICTURES.resolveSibling("editor-work").resolve("eyes.png"));
		hands.click(who + "/eyes");
		hands.shown();
		check(hands.look(Studio::view) == Studio.View.SCENE, "and back to the scene");
		hands.fly(40, 0, KEY_W, 30);
		hands.click(who + "/go");
		hands.shown();
		double away = hands.look(studio -> {
			var flight = studio.replay().viewer().flight();
			var place = studio.replay().viewer().players().stream().filter(one -> one.id().toString().equals(who)).findFirst().orElseThrow().place();
			return place.distanceTo(new net.minecraft.world.phys.Vec3(flight.x(), flight.y(), flight.z()));
		});
		check(hands.look(Studio::view) == Studio.View.FREE && away < 12, "beside the player: " + away);
		shot(context, PICTURES.resolveSibling("editor-work").resolve("go.png"));

		// The wheel while the picture is held.
		var box = hands.picture();
		hands.to(box.x() + box.w() / 2.0, box.y() + box.h() / 2.0);
		double speed = hands.look(studio -> studio.replay().viewer().flight().speed());
		context.getInput().holdMouse(1);
		context.waitTicks(2);
		for (int i = 0; i < 3; i++) {
			context.getInput().scroll(1);
			context.waitTick();
		}
		double faster = hands.look(studio -> studio.replay().viewer().flight().speed());
		for (int i = 0; i < 3; i++) {
			context.getInput().scroll(-1);
			context.waitTick();
		}
		double again = hands.look(studio -> studio.replay().viewer().flight().speed());
		context.getInput().releaseMouse(1);
		context.waitTicks(2);
		check(Math.abs(faster / speed - 1.953125) < 1e-6 && Math.abs(again - speed) < 1e-6, "the wheel: " + speed + ", " + faster + ", " + again);
	}

	// ---- markers

	private void markers(ClientGameTestContext context) {
		var before = hands.look(studio -> Set.copyOf(studio.markers().keySet()));
		hands.go(3.5);
		hands.press(KEY_M);
		hands.until("one more marker", () -> hands.look(studio -> studio.markers().size()) == before.size() + 1);
		var made = hands.look(studio -> studio.markers().entrySet().stream().filter(one -> !before.contains(one.getKey())).findFirst().orElseThrow());
		UUID id = made.getKey().id();
		float[] at = hands.ruler(made.getValue().getFirst());
		float top = hands.lanes()[2] + 27 * hands.scale();
		hands.clickAt(at[0], top, 3);
		hands.item(0);
		hands.command(KEY_A);
		hands.type("The jump");
		hands.press(KEY_RETURN);
		hands.until("its name", () -> hands.look(studio -> studio.markers().keySet().stream().anyMatch(one -> one.id().equals(id) && "The jump".equals(one.label()))));
		check(core.ok("markers_list", "--recording_id", recording.toString()).toString().contains("The jump"), "the core has it");
		shot(context, PICTURES.resolveSibling("editor-work").resolve("marker.png"));
		hands.breath();
		hands.clickAt(at[0], top, 3);
		hands.item(1);
		hands.until("it is gone", () -> hands.look(studio -> studio.markers().keySet().equals(before)));
	}

	// ---- the picture of an AI

	/** Somebody has looked at a scene, an AI got a picture of it later, and this is another start. */
	private void newer(ClientGameTestContext context) {
		String scene = hands.scene().id().toString();
		Path own = context.computeOnClient(_ -> teseract.core.DataFolder.find()).resolve("pictures").resolve(scene + ".png"), ai = core.data.resolve("thumbnails").resolve(scene + ".png");
		context.runOnClient(_ -> EditorHands.toRecordings());
		hands.until("the list", hands::isAtRecordings);
		hands.until("how it looked here", () -> Files.exists(own));
		var red = new java.awt.image.BufferedImage(320, 180, java.awt.image.BufferedImage.TYPE_INT_RGB);
		for (int x = 0; x < 320; x++) for (int y = 0; y < 180; y++) red.setRGB(x, y, 0xFF0000);
		try {
			Files.createDirectories(ai.getParent());
			javax.imageio.ImageIO.write(red, "png", ai.toFile());
			java.time.Instant seen = Files.getLastModifiedTime(own).toInstant();
			for (int later : new int[] {-600, 600}) {
				Files.setLastModifiedTime(ai, java.nio.file.attribute.FileTime.from(seen.plusSeconds(later)));
				hands.ready();
				hands.click(recording.toString());
				hands.click("open");
				hands.until("the editor", hands::isOpen);
				hands.settled();
				hands.until("the core has told", () -> context.computeOnClient(_ -> teseract.preview.Thumbnails.of(UUID.fromString(scene)) != null && teseract.preview.Thumbnails.of(UUID.fromString(scene)).at() != null));
				context.waitTicks(5);
				// Another scene is open, so that this one is not looked at again.
				hands.card(scene, 3);
				hands.press(KEY_ESCAPE);
				float[] card = hands.spot("card" + scene);
				Path file = PICTURES.resolveSibling("editor-work").resolve("newer" + later + ".png");
				shot(context, file);
				int color = javax.imageio.ImageIO.read(file.toFile()).getRGB((int) (card[0] + 60 * hands.scale()), (int) (card[1] + card[3] / 2));
				boolean isRed = (color >> 16 & 255) > 200 && (color >> 8 & 255) < 40;
				check(isRed == later > 0, later + " s after it was seen here: " + Integer.toHexString(color));
				context.runOnClient(_ -> EditorHands.toRecordings());
				hands.until("the list", hands::isAtRecordings);
			}
			Files.delete(ai);
		} catch (java.io.IOException e) {
			throw new AssertionError(e);
		}
		hands.ready();
		hands.click(recording.toString());
		hands.click("open");
		hands.until("the editor", hands::isOpen);
		hands.shown();
	}

	// ---- two games

	/** Waits until the second game has said this. */
	private static void says(ClientGameTestContext context, WorkerProcess game, String what) {
		try {
			GameCore.until(context, "the second game: " + what, game.log().contains("SECOND ") ? 60 : GameCore.WITH_ITS_START, () -> {
				check(game.process.isAlive(), "the second game has ended:\n" + game.end());
				var all = game.log().lines().filter(one -> one.contains("SECOND ")).toList();
				return !all.isEmpty() && all.getLast().contains(what);
			});
		} catch (AssertionError e) {
			throw new AssertionError(e.getMessage() + "\n" + game.end(), e);
		}
	}

	private WorkerProcess second(UUID what) {
		try {
			return WorkerProcess.ofUser(teseract.core.ThisGame.profile(ReplayTest.GRAPHICS), WorkerTest.development(), core.data, core.data.resolveSibling("second-editor"), "editor " + what);
		} catch (java.io.IOException e) {
			throw new AssertionError(e);
		}
	}

	/** The same person has the same scene open in two games. What is done in one is there in the other, and leaving in one takes nothing from the other. */
	private void two(ClientGameTestContext context) {
		context.runOnClient(_ -> EditorHands.toRecordings());
		hands.until("the list", hands::isAtRecordings);
		hands.ready();
		hands.click(short_.toString());
		hands.click("open");
		hands.until("the editor", hands::isOpen);
		hands.shown();
		hands.go(0.5);
		hands.click("addtrack");
		hands.click("kindFOV");
		hands.until("a track", () -> hands.scene().first(Kind.FOV) != null && hands.scene().first(Kind.FOV).keys().size() == 1);
		hands.settled();
		String scene = hands.scene().id().toString();
		try (WorkerProcess game = second(short_)) {
			says(context, game, "scene " + scene + ", 1 keys, I am editing");
			// Here, and there.
			hands.go(1.5);
			hands.click(hands.scene().first(Kind.FOV).id() + "/add");
			says(context, game, "2 keys");
			teseract.editor.SecondEditor.tell(game.folder, "add 1");
			hands.until("the one from there", () -> hands.scene().first(Kind.FOV).keys().size() == 3);
			hands.settled();
			// An undo there takes back the last step, whoever made it.
			teseract.editor.SecondEditor.tell(game.folder, "undo");
			hands.until("undone from there", () -> hands.scene().first(Kind.FOV).keys().size() == 2);
			// Handed over here is handed over there, and so is taking it back.
			hands.breath();
			hands.handOver();
			says(context, game, "Nobody");
			hands.breath();
			hands.command(KEY_Z);
			hands.until("undone here", () -> hands.scene().first(Kind.FOV).keys().size() == 1);
			says(context, game, "1 keys, I am editing");
			// Whoever goes away takes nothing from the one who stays.
			teseract.editor.SecondEditor.tell(game.folder, "leave");
			says(context, game, "list");
			context.waitTicks(20);
			check(hands.turn().equals("I am editing") && core.ok("turn_status", "--scene_id", scene).get("holder").getAsString().equals("human"), "still mine: " + hands.turn());
			say("two games in one scene");
		}
	}

	/** Another game deletes a recording that is open here without a picture. */
	private void gone(ClientGameTestContext context) {
		if (hands.isOpen()) context.runOnClient(_ -> EditorHands.close());
		GameCore.until(context, "the title screen", () -> context.computeOnClient(game -> game.gui.screen() instanceof TitleScreen));
		context.clickScreenButton("teseract.replay.button.recordings");
		hands.until("the list", hands::isAtRecordings);
		hands.ready();
		hands.click(recording.toString());
		hands.click("open");
		hands.until("the editor", hands::isOpen);
		hands.settled();
		check(hands.look(studio -> studio.replay() == null), "without a picture");
		try (WorkerProcess game = second(recording)) {
			says(context, game, "scene ");
			teseract.editor.SecondEditor.tell(game.folder, "leave");
			says(context, game, "list");
			teseract.editor.SecondEditor.tell(game.folder, "delete " + recording);
			hands.until("the list, for there is nothing to edit any more", hands::isAtRecordings);
			context.waitTicks(40);
			check(hands.isAtRecordings() && hands.recordings().stream().noneMatch(one -> one.id().equals(recording)), "and it stays there");
			shot(context, PICTURES.resolveSibling("editor-work").resolve("gone.png"));
		}
		String item = core.ok("trash_list").getAsJsonArray("items").asList().stream().map(one -> one.getAsJsonObject()).filter(one -> one.has("recording_id") && one.get("recording_id").getAsString().equals(recording.toString())).findFirst().orElseThrow().get("id").getAsString();
		core.ok("trash_restore", "--item_id", item);
		hands.until("it is back", () -> hands.recordings().stream().anyMatch(one -> one.id().equals(recording)));
		hands.press(KEY_ESCAPE);
		GameCore.until(context, "the title screen", () -> context.computeOnClient(game -> game.gui.screen() instanceof TitleScreen));
	}

	// ---- turns

	private void turns(ClientGameTestContext context) {
		String scene = newScene();
		// Whoever works alone hears nothing about turns.
		check(!hands.has("turn") && !hands.look(studio -> studio.isShared()), "a word about the AI before there was one");
		core.ok("turn_take", "--scene_id", scene);
		hands.until("the line says who has it", () -> hands.turn().equals("AI (claude-code) is editing this scene"));
		hands.until("one click takes it back", () -> hands.has("turn"));
		String track = core.ok("track_add", "--scene_id", scene, "--kind", "fov").get("track_id").getAsString();
		core.ok("keyframes_set_bulk", "--scene_id", scene, "--keyframes", keys(track, 1, 70, 4, 40, 7, 60));
		hands.until("what the AI does is seen at once", () -> hands.times(Kind.FOV).equals(List.of(1.0, 4.0, 7.0)));
		check(hands.scene().byAi().size() == 3, "it is marked as that of the AI");
		// Watching takes nothing.
		hands.go(2);
		hands.press(KEY_SPACE);
		context.waitTicks(10);
		hands.press(KEY_SPACE);
		hands.fly(40, 0, KEY_W, 4);
		check(hands.turn().startsWith("AI (claude-code)"), "watching takes nothing: " + hands.turn());

		// Looking at a field takes nothing either, and brings back nothing that the AI has changed in the meantime.
		UUID looked = hands.scene().first(Kind.FOV).keys().get(1).id();
		float[] there = hands.key(looked);
		hands.clickAt(there[0], there[1], 1);
		hands.breath();
		hands.click("v0");
		core.ok("keyframe_set", "--scene_id", scene, "--track_id", track, "--keyframe_id", looked.toString(), "--t", "4", "--value", "44");
		hands.until("the AI has changed it", () -> hands.scene().first(Kind.FOV).key(looked).value().get(0) == 44);
		hands.press(KEY_RETURN);
		hands.breath();
		hands.settled();
		check(hands.turn().startsWith("AI (claude-code)") && hands.scene().first(Kind.FOV).key(looked).value().get(0) == 44, "only looked: " + hands.turn() + " " + hands.scene().first(Kind.FOV).key(looked));
		core.ok("undo", "--scene_id", scene);
		hands.until("as it was", () -> hands.scene().first(Kind.FOV).key(looked).value().get(0) == 40);
		hands.press(KEY_ESCAPE);

		// An edit takes it back and stays.
		UUID key = hands.scene().first(Kind.FOV).keys().get(1).id();
		float[] from = hands.key(key), to = hands.ruler(5);
		hands.drag(from[0], from[1], to[0], from[1]);
		hands.settled();
		hands.until("my turn", () -> hands.turn().equals("I am editing"));
		near(List.of(1.0, 5.0, 7.0), hands.times(Kind.FOV), "the edit is kept");
		check(told().getAsJsonObject("turn").get("taken_back").getAsBoolean(), "taken back");
		for (String[] tool : new String[][] {{"turn_take"}, {"track_add", "--kind", "roll"}}) {
			String[] args = java.util.stream.Stream.concat(java.util.stream.Stream.of("--scene_id", scene), Arrays.stream(tool).skip(1)).toArray(String[]::new);
			check(core.tool(tool[0], args).get("error").getAsString().equals("taken_over"), "the AI cannot take it again");
		}

		// Everything that the AI did, but not what I did after it.
		hands.breath();
		// A double click takes back one turn, not the one before as well.
		hands.click("undoai");
		for (int i = 0; i < 4; i++) if (hands.has("undoai")) hands.clickAt(hands.mouse()[0], hands.mouse()[1], 1);
		check(told().getAsJsonArray("history").asList().stream().filter(one -> one.getAsJsonObject().get("action").getAsString().equals("undo_ai_turn")).count() == 1, "one turn");
		hands.until("a word about what stayed", () -> hands.look(studio -> studio.cancelled() != null));
		hands.settled();
		check(!hands.look(studio -> studio.cancelled().kept()).isEmpty(), "what I changed was kept");
		near(List.of(5.0), hands.times(Kind.FOV), "only mine is left");
		shot(context, PICTURES.resolveSibling("editor-work").resolve("undo-ai.png"));
		hands.click("seen");
		hands.breath();
		hands.command(KEY_Z);
		hands.settled();
		near(List.of(1.0, 5.0, 7.0), hands.times(Kind.FOV), "that can be undone, too");

		// Handing over, and the button.
		hands.click("turn");
		hands.until("nobody has it", () -> hands.turn().equals("Nobody is editing"));
		core.ok("turn_take", "--scene_id", scene);
		hands.until("the AI has it again", () -> hands.turn().startsWith("AI (claude-code)"));
		hands.breath();
		hands.click("turn");
		hands.until("taken back with the button", () -> hands.turn().equals("I am editing"));
		// Leaving the scene lets go of it.
		String other = hands.look(studio -> studio.shelf().scenes().stream().filter(one -> !one.id().toString().equals(scene)).findFirst().orElseThrow().id().toString());
		hands.card(other, 1);
		hands.until("the other scene", () -> hands.look(studio -> studio.open().toString().equals(other)));
		hands.until("the first one is free", () -> core.ok("turn_status", "--scene_id", scene).get("holder").getAsString().equals("none"));
	}

	private static String keys(String track, double... pairs) {
		return java.util.stream.IntStream.range(0, pairs.length / 2).mapToObj(i -> "{\"track_id\": \"" + track + "\", \"t\": " + pairs[2 * i] + ", \"value\": " + pairs[2 * i + 1] + "}").collect(Collectors.joining(", ", "[", "]"));
	}

	// ---- the core goes away

	private void lost(ClientGameTestContext context) {
		newScene();
		hands.go(1);
		hands.press(KEY_C);
		hands.settled();
		hands.breath();
		core.kill();
		// Not a moment later: the user goes on.
		hands.look(studio -> {
			studio.go(3);
			studio.putCamera();
			return 0;
		});
		check(camera().size() == 2, "it is seen although no core is there: " + camera());
		hands.until("the next core has it", () -> hands.look(studio -> !studio.desk().isBusy() && studio.scene().first(Kind.CAMERA).keys().size() == 2));
		GameCore.until(context, "the real core is back", () -> core.process() != null);
		check(told().getAsJsonArray("tracks").get(0).getAsJsonObject().getAsJsonArray("keyframes").size() == 2, "it is in the new core");
		hands.shown();
		check(hands.look(studio -> studio.flow() != null), "the timeline is there again");

		// The same, and the scene is left before there is a core again.
		String left = hands.scene().id().toString(), other = hands.look(studio -> studio.shelf().scenes().stream().filter(one -> !one.id().toString().equals(left)).findFirst().orElseThrow().id().toString());
		hands.breath();
		var old = core.process();
		core.kill();
		hands.look(studio -> {
			studio.go(5);
			studio.putCamera();
			studio.open(UUID.fromString(other));
			return 0;
		});
		GameCore.until(context, "the next core", () -> core.process() != null && !core.process().equals(old));
		GameCore.until(context, "the edit has come after all", () -> core.ok("scene_get", "--scene_id", left).getAsJsonArray("tracks").get(0).getAsJsonObject().getAsJsonArray("keyframes").size() == 3);
		GameCore.until(context, "nobody has it", () -> core.ok("turn_status", "--scene_id", left).get("holder").getAsString().equals("none"));
		hands.shown();
	}

	// ---- scenes

	private void scenes(ClientGameTestContext context) {
		int before = hands.look(studio -> studio.shelf().scenes().size());
		String first = newScene();
		// Renamed in Korean, letter by letter as the system sends it.
		hands.card(first, 3);
		hands.item(0);
		hands.command(KEY_A);
		hands.press(KEY_BACKSPACE);
		String wanted = "";
		for (String[] syllable : new String[][] {{"ㄴ", "노"}, {"ㅇ", "으", "을"}, {"ㅃ", "뽀", "뽁"}}) {
			for (String now : syllable) hands.compose(now);
			hands.compose(null);
			hands.type(syllable[syllable.length - 1]);
			wanted += syllable[syllable.length - 1];
		}
		hands.compose("ㄷ");
		shot(context, PICTURES.resolveSibling("editor-work").resolve("typing.png"));
		hands.compose(null);
		hands.press(KEY_RETURN);
		String name = wanted;
		hands.until("the new name", () -> hands.scene().name().equals(name));
		hands.settled();
		check(told().get("name").getAsString().equals(name), "the core has it");

		// A copy, work in both. The first camera is put down out of the eyes of the player, and must not look at the inside of a face.
		hands.go(2);
		var eye = hands.look(Studio::camera);
		check(eye.eyes() != null, "a new scene shows what the player saw");
		hands.press(KEY_C);
		hands.shown();
		var put = hands.look(Studio::camera);
		double out = Math.sqrt(Math.pow(put.x() - eye.x(), 2) + Math.pow(put.y() - eye.y(), 2) + Math.pow(put.z() - eye.z(), 2));
		check(put.eyes() == null && Math.abs(out - 0.4) < 0.01 && Math.abs(put.pitch() - eye.pitch()) < 0.01, "in front of the head: " + out);
		shot(context, PICTURES.resolveSibling("editor-work").resolve("out-of-the-head.png"));
		hands.card(first, 3);
		hands.item(1);
		hands.until("the copy is open", () -> hands.look(studio -> studio.scene() != null && !studio.open().toString().equals(first)));
		String copy = hands.scene().id().toString();
		check(camera().size() == 1, "with its keyframe");
		hands.go(5);
		hands.press(KEY_C);
		hands.settled();
		check(camera().size() == 2, "one more here");
		hands.card(first, 1);
		hands.until("back in the first", () -> hands.look(studio -> studio.open().toString().equals(first) && studio.scene() != null));
		check(camera().size() == 1, "and not there");
		check(Math.abs(hands.look(studio -> studio.clock().time()) - 2) < 0.02, "the playhead is where it was");

		// Deleted and brought back.
		hands.card(copy, 3);
		hands.item(2);
		hands.until("it is gone", () -> hands.look(studio -> studio.shelf().scenes().size()) == before + 1);
		hands.click("restore");
		hands.until("it is back", () -> hands.look(studio -> studio.shelf().scenes().size()) == before + 2);
	}

	// ---- sizes

	/** While the window changes, everything stays where it can be used. */
	private void sizes(ClientGameTestContext context) {
		for (int[] size : new int[][] {{1280, 720}, {1500, 900}, {900, 600}, {2560, 1440}, {1920, 1080}}) {
			context.getInput().resizeWindow(size[0], size[1]);
			for (boolean compact : new boolean[] {false, true}) {
				hands.compact(compact);
				hands.shown();
				for (var one : hands.places().entrySet()) {
					float[] at = one.getValue();
					if (one.getKey().equals("lanes") || one.getKey().equals("ruler") || one.getKey().contains("/") || one.getKey().equals("pull")) continue;
					check(at[0] >= -1 && at[0] + at[2] <= size[0] + 1, one.getKey() + " is outside of " + size[0] + "x" + size[1] + ": " + Arrays.toString(at));
				}
				if (size[0] >= 1280 && hands.scale() == 1) for (String one : List.of("view0", "view1", "put", "undo")) check(hands.has(one), one + " is missing at " + size[0] + "x" + size[1] + (compact ? ", compact" : ""));
				check(hands.has("play") && hands.has("ruler") && hands.has("game") && hands.has("menu"), "the most important things are there at " + size[0] + "x" + size[1]);
			}
		}
		// What has no button there is in the menu.
		hands.click("menu");
		hands.item(0);
		check(hands.has("kindCAMERA"), "a track can be added");
		hands.press(KEY_ESCAPE);
		hands.compact(false);
		// The timeline can be made higher.
		float before = hands.lanes()[4] - hands.lanes()[3];
		float[] pull = hands.spot("pull");
		hands.drag(pull[0] + 900, pull[1] + 3, pull[0] + 900, pull[1] - 100);
		check(hands.lanes()[4] - hands.lanes()[3] > before + 70, "more room for tracks: " + before + " " + Arrays.toString(hands.lanes()) + " " + Arrays.toString(pull) + " " + Arrays.toString(hands.spot("pull")) + " " + hands.look(studio -> studio.scene().tracks().size()));
		pull = hands.spot("pull");
		hands.breath();
		hands.clickAt(pull[0] + 900, pull[1] + 3, 1);
		hands.clickAt(pull[0] + 900, pull[1] + 3, 1);
		check(Math.abs(hands.lanes()[4] - hands.lanes()[3] - before) < 2, "a double click puts it back");
	}

	// ---- the list of recordings

	/** The recordings of this test in the list. Others can have left theirs in the same folder. */
	private List<UUID> mine() {
		return hands.recordings().stream().map(teseract.link.Facts.RecordingInfo::id).filter(one -> one.equals(recording) || one.equals(short_)).toList();
	}

	/** A recording gets another name, goes to the trash and comes back. */
	private void library(ClientGameTestContext context) {
		context.runOnClient(_ -> EditorHands.toRecordings());
		hands.until("the list", hands::isAtRecordings);
		context.waitTicks(3);
		hands.click(recording.toString());
		hands.click("rename");
		hands.command(KEY_A);
		hands.type("Another walk");
		hands.press(KEY_RETURN);
		hands.until("the new name", () -> hands.recordings().stream().anyMatch(one -> one.id().equals(recording) && one.name().equals("Another walk")));
		check(core.ok("recording_info", "--recording_id", recording.toString()).get("name").getAsString().equals("Another walk"), "the core has it");
		hands.click("delete");
		hands.until("it is in the trash", () -> hands.recordings().stream().noneMatch(one -> one.id().equals(recording)));
		hands.click("restore");
		hands.until("it is back", () -> hands.recordings().stream().anyMatch(one -> one.id().equals(recording)));
		// An AI gives it another name while it is picked. That changes the list, but not what is picked.
		hands.click(recording.toString());
		core.ok("recording_rename", "--recording_id", recording.toString(), "--name", "Evening walk");
		hands.until("the name from outside", () -> hands.recordings().stream().anyMatch(one -> one.id().equals(recording) && one.name().equals("Evening walk")));
		// Somebody holds the key too long: one recording goes, not all of them, and both can come back.
		int all = hands.recordings().size();
		hands.hold(KEY_DELETE);
		hands.until("it is in the trash", () -> mine().equals(List.of(short_)));
		hands.hold(KEY_DELETE);
		hands.breath();
		check(mine().equals(List.of(short_)) && hands.recordings().size() == all - 1, "no other one is gone");
		hands.click(short_.toString());
		hands.hold(KEY_DELETE);
		hands.until("both are in the trash", () -> mine().isEmpty());
		hands.click("restore");
		hands.until("the last one is back", () -> mine().size() == 1);
		hands.click("restore");
		hands.until("both are back", () -> mine().size() == 2);
		check(hands.recordings().size() == all, "as many as before");
		// A file that is no recording of another mod: picked, dropped, and nobody picks any.
		Path other = core.data.resolveSibling("other.zip");
		try {
			Files.writeString(other, "a text");
		} catch (IOException e) {
			throw new AssertionError(e);
		}
		teseract.editor.windows.WindowHands system = context.computeOnClient(_ -> teseract.editor.windows.WindowHands.begin());
		hands.click("import");
		hands.breath();
		check(hands.said().isEmpty(), "somebody who gives up hears nothing: " + hands.said());
		system.picks = other.toString();
		hands.click("import");
		hands.until("the reason", () -> hands.said().startsWith("other.zip: ") && hands.said().contains("Flashback"));
		hands.drop(other.resolveSibling("not there.zip"));
		hands.until("the reason of the other one", () -> hands.said().contains("cannot be read"));
		check(hands.recordings().size() == all, "no recording came of it");
		hands.click(recording.toString());
		hands.press(KEY_RETURN);
		hands.until("the editor, with the key", hands::isOpen);
		hands.shown();
		check(hands.look(studio -> studio.shelf().scenes().size()) > 0, "with its scenes");
	}

	// ---- a video and an AI

	private String video(ClientGameTestContext context, String scene) {
		var args = TestScene.json("{\"scene_ids\": [\"" + scene + "\"], \"settings\": " + ExportTest.settings(1280, 720, 60, "png_sequence", "") + "}");
		var asked = context.computeOnClient(_ -> teseract.core.Core.client().tool("export_start", args));
		GameCore.until(context, "the order", asked::isDone);
		var item = asked.join().getAsJsonObject().getAsJsonArray("items").get(0).getAsJsonObject();
		check(item.has("job_id"), item.toString());
		// It was not ordered in the window for videos, so the editor asks first.
		hands.until("the question", () -> hands.has("ask/yes"));
		EditorHands.pause(1000);
		hands.click("ask/yes");
		return item.get("job_id").getAsString();
	}

	private com.google.gson.JsonObject status(String job) {
		return core.tool("export_status", "--job_id", job);
	}

	private List<Path> pictures(ClientGameTestContext context, String job) {
		GameCore.until(context, "the video", () -> status(job).get("state").getAsString().equals("done"));
		hands.until("the editor is back", hands::isOpen);
		hands.shown();
		return ExportTest.pictures(Path.of(status(job).getAsJsonArray("output_paths").get(0).getAsString()));
	}

	/** The game of the person draws a video. Meanwhile an AI gets the scene and changes all of it. The video stays what was ordered, and the editor shows afterwards whose turn it is. */
	private void given(ClientGameTestContext context) {
		String scene = newScene();
		for (int t : new int[] {0, 6}) {
			hands.go(t);
			if (t > 0) hands.fly(60, 10, KEY_W, 6);
			hands.click("put");
			hands.shown();
		}
		hands.settled();
		List<Path> alone = pictures(context, video(context, scene));
		if (hands.turn().equals("I am editing")) hands.handOver();
		hands.until("nobody has it", () -> hands.turn().equals("Nobody is editing"));
		String job = video(context, scene);
		GameCore.until(context, "some pictures", () -> status(job).get("frames_done").getAsLong() >= 20);
		core.ok("turn_take", "--scene_id", scene);
		String camera = core.ok("scene_get", "--scene_id", scene).getAsJsonArray("tracks").get(0).getAsJsonObject().get("id").getAsString();
		core.ok("track_remove", "--scene_id", scene, "--track_id", camera);
		String track = core.ok("track_add", "--scene_id", scene, "--kind", "fov").get("track_id").getAsString();
		core.ok("keyframes_set_bulk", "--scene_id", scene, "--keyframes", keys(track, 1, 30, 4, 110, 5, 60));
		var now = status(job);
		check(now.get("state").getAsString().equals("running") && now.get("drawn_by").getAsString().equals("main"), "the video was over too early: " + now);
		long at = now.get("frames_done").getAsLong();
		List<Path> meanwhile = pictures(context, job);
		check(alone.size() > 340 && meanwhile.size() == alone.size(), alone.size() + " and " + meanwhile.size() + " pictures");
		double most = java.util.stream.IntStream.range(0, alone.size()).parallel().mapToDouble(i -> ExportTest.picture(alone.get(i)).difference(ExportTest.picture(meanwhile.get(i)))).max().orElseThrow();
		check(most < 0.01, "the video shows what the AI did: " + most);
		check(hands.turn().equals("AI (claude-code) is editing this scene"), "whose turn: " + hands.turn());
		check(hands.times(Kind.FOV).equals(List.of(1.0, 4.0, 5.0)) && hands.scene().first(Kind.CAMERA) == null, "the editor shows what the AI did: " + hands.scene().tracks());
		say("given: an AI took the scene and changed all of it at %d of %d pictures; the video differs in at most %.3f%% of the pixels from one without that, and the editor shows the turn and the work of the AI", at, alone.size(), 100 * most);
		core.ok("turn_release", "--scene_id", scene);
	}

	// ---- every way out

	/** With the mouse, as a person does it: the editor hears a click while the game is in the middle of a frame. */
	private void out(ClientGameTestContext context) {
		java.util.Map<String, Runnable> ways = new java.util.LinkedHashMap<>();
		ways.put("the button", () -> hands.click("back"));
		ways.put("the menu", () -> {
			hands.click("menu");
			hands.item(1);
		});
		ways.put("Escape and the menu", () -> {
			hands.press(KEY_ESCAPE);
			hands.item(1);
		});
		ways.put("closing it", () -> {
			hands.press(KEY_ESCAPE);
			hands.click("item" + hands.names().stream().filter(name -> name.matches("item\\d+")).mapToInt(name -> Integer.parseInt(name.substring(4))).max().orElseThrow());
		});
		ways.put("the button after a video", () -> {
			hands.look(studio -> {
				for (int i = 0; i < 2; i++) {
					studio.clock().seek(i);
					studio.putCamera();
				}
				return 0;
			});
			hands.settled();
			var args = TestScene.json("{\"scene_ids\": [\"" + hands.scene().id() + "\"], \"settings\": " + ExportTest.settings(320, 180, 20, "mp4_h264", "") + "}");
			var asked = context.computeOnClient(_ -> teseract.core.Core.client().tool("export_start", args));
			GameCore.until(context, "the order", asked::isDone);
			var item = asked.join().getAsJsonObject().getAsJsonArray("items").get(0).getAsJsonObject();
			check(item.has("job_id"), item.toString());
			String job = item.get("job_id").getAsString();
			// It was not ordered in the window for videos, so the editor asks first.
			String yes = hands.ending("ask/yes");
			EditorHands.pause(1000);
			hands.click(yes);
			try {
				GameCore.until(context, "the video", () -> core.tool("export_status", "--job_id", job).get("state").getAsString().equals("done"));
			} catch (AssertionError e) {
				throw new AssertionError(core.tool("export_status", "--job_id", job) + ", on the screen " + context.computeOnClient(game -> game.gui.screen()), e);
			}
			hands.until("the editor is back", hands::isOpen);
			hands.shown();
			hands.click("back");
		});
		for (var way : ways.entrySet()) {
			way.getValue().run();
			boolean closed = way.getKey().equals("closing it");
			hands.until("out with " + way.getKey(), () -> closed ? context.computeOnClient(game -> game.gui.screen() instanceof net.minecraft.client.gui.screens.TitleScreen) : hands.isAtRecordings());
			context.waitTicks(5);
			check(context.computeOnClient(game -> game.level == null && game.player == null && game.gameMode == null && !teseract.replay.Replays.isOn() && teseract.replay.Replays.current() == null), "nothing of the recording is left after " + way.getKey());
			if (closed) context.clickScreenButton("teseract.replay.button.recordings");
			hands.until("the list", hands::isAtRecordings);
			hands.breath();
			hands.click(recording.toString());
			hands.click("open");
			hands.until("the editor", hands::isOpen);
			hands.shown();
		}
		// Whoever does it in the middle of a frame, another recording can be opened, and one can be closed.
		for (UUID next : new UUID[] {short_, null}) {
			context.runOnClient(game -> game.gui.setScreen(new InAFrame(() -> {
				if (next == null) teseract.replay.Replays.close();
				else teseract.replay.Replays.open(next, null);
			})));
			hands.until("it is done", () -> context.computeOnClient(_ -> next == null ? teseract.replay.Replays.current() == null : teseract.replay.Replays.isOn() && teseract.replay.Replays.current().info().id().equals(next) && teseract.replay.Replays.current().isShown()));
			context.waitTicks(5);
		}
		check(context.computeOnClient(game -> game.level == null && game.gui.screen() instanceof net.minecraft.client.gui.screens.TitleScreen), "back at the title screen");
		say("out: %s, and another recording and closing in the middle of a frame", ways.keySet());
		open(context);
	}

	/** Does something once, while it is drawn. */
	private static final class InAFrame extends net.minecraft.client.gui.screens.Screen {
		private Runnable what;

		InAFrame(Runnable what) {
			super(net.minecraft.network.chat.Component.empty());
			this.what = what;
		}

		@Override
		public void extractRenderState(net.minecraft.client.gui.GuiGraphicsExtractor graphics) {
			Runnable now = what;
			what = () -> {};
			now.run();
		}
	}

	// ---- again and again

	private void again(ClientGameTestContext context) {
		long[] used = new long[10];
		int threads = 0;
		List<java.lang.ref.WeakReference<Studio>> old = new java.util.ArrayList<>();
		for (int i = 0; i < 10; i++) {
			old.add(hands.look(java.lang.ref.WeakReference::new));
			context.runOnClient(_ -> EditorHands.toRecordings());
			hands.until("the list", hands::isAtRecordings);
			check(context.computeOnClient(game -> game.level == null), "nothing of the recording is left");
			hands.breath();
			hands.click(recording.toString());
			hands.click("open");
			hands.until("the editor", hands::isOpen);
			hands.shown();
			System.gc();
			EditorHands.pause(150);
			used[i] = (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) >> 20;
			int now = Thread.activeCount();
			if (i == 1) threads = now;
			if (i > 1) check(now <= threads + 4, "threads: " + threads + " to " + now);
		}
		var data = context.computeOnClient(_ -> teseract.core.DataFolder.find()).resolve("pictures");
		hands.until("the small pictures are on the disk", () -> Files.exists(data.resolve(hands.scene().id() + ".png")) && Files.exists(data.resolve("recordings").resolve(recording + ".png")));
		// A damaged one is made again.
		Path damaged = data.resolve("recordings").resolve(recording + ".png");
		context.runOnClient(_ -> EditorHands.toRecordings());
		hands.until("the list", hands::isAtRecordings);
		try {
			Files.writeString(damaged, "no picture");
		} catch (java.io.IOException e) {
			throw new AssertionError(e);
		}
		hands.breath();
		hands.click(recording.toString());
		hands.click("open");
		hands.until("the editor", hands::isOpen);
		hands.shown();
		hands.until("a new picture of the recording", () -> teseract.editor.ui.Picture.isWhole(damaged));
		say("opened ten times: MB in use %s", Arrays.toString(used));
		check(used[9] < used[2] + 40, "memory grows: " + Arrays.toString(used));
		long kept = old.stream().filter(one -> one.get() != null).count();
		check(kept <= 1, kept + " closed editors are still in memory");
	}

	// ---- a recording of another Minecraft

	/** There is no picture of it in this game, and everything else works. */
	private void otherVersion(ClientGameTestContext context) {
		context.runOnClient(_ -> EditorHands.toRecordings());
		hands.until("the list", hands::isAtRecordings);
		var old = core.process();
		core.kill();
		Path info = core.data.resolve("recordings").resolve(recording.toString()).resolve("info.json");
		try {
			Files.writeString(info, Files.readString(info).replaceAll("\"mc_version\"\\s*:\\s*\"26\\.4\\.1\"", "\"mc_version\": \"26.3.1\""));
		} catch (java.io.IOException e) {
			throw new AssertionError(e);
		}
		GameCore.until(context, "the next core", () -> core.process() != null && !core.process().equals(old));
		hands.until("the list says so", () -> hands.recordings().stream().anyMatch(one -> one.id().equals(recording) && one.mcVersion().equals("26.3.1")));
		hands.click(recording.toString());
		hands.click("open");
		hands.until("the editor", hands::isOpen);
		hands.settled();
		check(hands.look(studio -> studio.replay() == null && studio.noPicture() != null), "without a picture");
		// The keys for the camera say that there is none.
		hands.expectsTrouble = true;
		int before = hands.scene().tracks().size();
		hands.breath();
		hands.click("addtrack");
		hands.click("kindROLL");
		hands.until("a track all the same", () -> hands.scene().tracks().size() == before + 1);
		hands.settled();
		hands.press(KEY_SPACE);
		hands.press(KEY_C);
		hands.press(KEY_V);
		shot(context, PICTURES.resolveSibling("editor-work").resolve("other-version.png"));
		hands.breath();
		hands.command(KEY_Z);
		hands.settled();
		check(hands.scene().tracks().size() == before, "undone");

		hands.expectsTrouble = false;
		// Out of a world as well: nobody has to leave it, and it is there afterwards.
		context.runOnClient(_ -> EditorHands.close());
		GameCore.until(context, "the title screen", () -> context.computeOnClient(game -> game.gui.screen() instanceof TitleScreen));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			world.getConnection().waitForChunksRender(false, 2400);
			hands.press(KEY_F6);
			hands.until("the list", hands::isAtRecordings);
			hands.ready();
			hands.click(recording.toString());
			hands.click("open");
			hands.until("the editor", hands::isOpen);
			hands.settled();
			check(hands.look(studio -> studio.noPicture() != null) && context.computeOnClient(game -> game.level != null && teseract.core.Core.play().place() == teseract.link.Facts.Place.WORLD), "in the world");
			shot(context, PICTURES.resolveSibling("editor-work").resolve("other-version-world.png"));
			context.runOnClient(_ -> EditorHands.close());
			context.waitTicks(3);
			check(context.computeOnClient(game -> game.gui.screen() == null && game.level != null), "back in the game");
		}
	}

	/** What happens to the player while somebody looks at recordings. */
	private void world(ClientGameTestContext context) {
		if (hands.isOpen()) context.runOnClient(_ -> EditorHands.close());
		GameCore.until(context, "the title screen", () -> context.computeOnClient(game -> game.gui.screen() instanceof TitleScreen));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			world.getConnection().waitForChunksRender(false, 2400);
			hands.press(KEY_F6);
			hands.until("the list", hands::isAtRecordings);
			context.waitTicks(5);
			long then = world.getServer().computeOnServer(server -> server.overworld().getGameTime());
			context.waitTicks(20);
			check(context.computeOnClient(net.minecraft.client.Minecraft::isPaused) && world.getServer().computeOnServer(server -> server.overworld().getGameTime()) <= then + 1, "the world waits");
			// The editor breaks down. The world is still there.
			context.runOnClient(_ -> EditorHands.broke());
			GameCore.until(context, "a word about it", () -> context.computeOnClient(game -> game.gui.screen() instanceof net.minecraft.client.gui.screens.AlertScreen));
			context.waitTicks(25);
			context.clickScreenButton("gui.back");
			check(context.computeOnClient(game -> game.level != null && game.gui.screen() == null), "back in the world: " + context.computeOnClient(game -> game.gui.screen()));

			// The same where the world does not wait. A real server would need somebody who agrees to its licence.
			world.getServer().runCommand("gamemode survival @a");
			context.runOnClient(_ -> EditorHands.shared(true));
			try {
				hands.press(KEY_F6);
				hands.until("the list", hands::isAtRecordings);
				long before = world.getServer().computeOnServer(server -> server.overworld().getGameTime());
				context.waitTicks(20);
				shot(context, PICTURES.resolveSibling("editor-work").resolve("on-a-server.png"));
				check(hands.isAtRecordings() && world.getServer().computeOnServer(server -> server.overworld().getGameTime()) > before + 5, "the world goes on, and nothing has happened yet");
				world.getServer().runCommand("damage @p 1");
				GameCore.until(context, "the game is there", () -> context.computeOnClient(game -> game.gui.screen() == null && game.level != null));
				check(RecordTest.corner(context).stream().anyMatch(text -> text.startsWith("You got hurt")), RecordTest.corner(context).toString());
				// The key leads back.
				hands.press(KEY_F6);
				hands.until("the list again", hands::isAtRecordings);
				hands.press(KEY_ESCAPE);
			} finally {
				context.runOnClient(_ -> EditorHands.shared(false));
			}
		}
	}

	/** The game closes right after an edit: it waits until the core has it. */
	private void quit(ClientGameTestContext context) {
		GameCore.until(context, "the title screen", () -> context.computeOnClient(game -> game.gui.screen() instanceof TitleScreen));
		context.clickScreenButton("teseract.replay.button.recordings");
		hands.until("the list", hands::isAtRecordings);
		hands.click(short_.toString());
		hands.click("open");
		hands.until("the editor", hands::isOpen);
		hands.shown();
		String scene = hands.scene().id().toString();
		long took = hands.look(studio -> {
			for (int i = 0; i < 20; i++) {
				studio.clock().seek(i / 10.0);
				studio.putCamera();
			}
			long since = System.nanoTime();
			EditorHands.quit();
			return System.nanoTime() - since;
		});
		int there = core.ok("scene_get", "--scene_id", scene).getAsJsonArray("tracks").asList().stream().map(one -> one.getAsJsonObject()).filter(one -> one.get("kind").getAsString().equals("camera")).findFirst().orElseThrow().getAsJsonArray("keyframes").size();
		say("closing the game right after 20 edits takes %d ms, and the core has %d of them", took / 1_000_000, there);
		check(there == 20, "all of them");
	}

	// ---- where the editor cannot be drawn

	/** Then the plain list of recordings is there, and a word in the corner. */
	private void plain(ClientGameTestContext context) {
		if (hands.isOpen()) context.runOnClient(_ -> EditorHands.close());
		GameCore.until(context, "the title screen", () -> context.computeOnClient(game -> game.gui.screen() instanceof TitleScreen));
		hands.withoutImGui(() -> {
			context.clickScreenButton("teseract.replay.button.recordings");
			context.waitTicks(3);
			check(!hands.isAtRecordings() && context.computeOnClient(game -> game.gui.screen() != null && !(game.gui.screen() instanceof TitleScreen)), "the plain list is open");
			check(RecordTest.corner(context).stream().anyMatch(text -> text.startsWith("The Teseract editor cannot be drawn")), RecordTest.corner(context).toString());
			shot(context, PICTURES.resolveSibling("editor-work").resolve("plain.png"));
			context.runOnClient(game -> game.gui.setScreen(new TitleScreen()));
			context.waitTicks(2);
		});
		context.clickScreenButton("teseract.replay.button.recordings");
		hands.until("the list of the editor", hands::isAtRecordings);
		check(RecordTest.corner(context).stream().noneMatch(text -> text.startsWith("The Teseract editor cannot be drawn")), "it can, so nothing says that it cannot");
		context.runOnClient(game -> game.gui.setScreen(new TitleScreen()));
		context.waitTicks(2);
	}

	// ---- what it costs

	private void cost(ClientGameTestContext context) {
		context.runOnClient(game -> {
			game.options.enableVsync().set(false);
			game.options.framerateLimit().set(260);
		});
		// The first time only gets Java going: after a while everybody works with what it has made of the code.
		for (int round = 0; round < 3; round++) {
			boolean compact = round == 1;
			hands.compact(compact);
			hands.shown();
			long[] build = new long[round == 0 ? 2000 : 400], whole = new long[build.length];
			context.runOnClient(game -> {
				for (int i = -60; i < build.length; i++) {
					long since = System.nanoTime();
					DeltaTracker tick = game.getDeltaTracker();
					game.gameRenderer.update(tick);
					game.gameRenderer.extract(tick, true);
					game.gameRenderer.render();
					RenderSystem.getDevice().createCommandEncoder().submit();
					if (i < 0) continue;
					build[i] = EditorHands.built();
					whole[i] = System.nanoTime() - since;
				}
			});
			Arrays.sort(build);
			Arrays.sort(whole);
			say("%s: building a frame %.3f ms, 95%% %.3f ms; the whole frame of the game %.2f ms", compact ? "compact" : "wide", build[build.length / 2] / 1e6, build[build.length * 19 / 20] / 1e6, whole[build.length / 2] / 1e6);
			check(build[build.length / 2] < 3_000_000, "too slow");
		}
		hands.compact(false);
	}
}
