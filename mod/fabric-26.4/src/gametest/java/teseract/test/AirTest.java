package teseract.test;

import static teseract.test.TestScene.key;
import static teseract.test.TestScene.place;

import com.google.gson.JsonObject;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.world.level.Level;
import org.slf4j.LoggerFactory;
import teseract.camera.ScenePlayer;
import teseract.camera.ShaderPacks;
import teseract.link.Cameras;
import teseract.link.Facts;
import teseract.record.StartState;
import teseract.replay.Replay;
import teseract.replay.ReplayCheck;
import teseract.replay.ReplayCheck.Picture;
import teseract.replay.Viewer;
import teseract.test.ReplayTest.Story;

/** Fog, sky, weather and light of a scene, in pictures. */
public final class AirTest implements FabricClientGameTest {
	private static final int GREEN = 0x00B140;
	/** The same for the core. */
	private static final String SCREEN = "{\"red\": 0, \"green\": 177, \"blue\": 64}", NO_WEATHER = "{\"rain\": 0, \"thunder\": 0}", RAIN = "{\"rain\": 1, \"thunder\": 0}";
	/** Before a white wall 40 blocks away, in the meadow and in the desert; past its edge there is the sky. In the dark room. Into the lava. Away from everything, with the horizon in the middle. */
	private static final String WALL = place(0.5, -50, 5.5, 0, 0), DESERT = place(100.5, -50, 5.5, 0, 0), ROOM = place(-39.5, -57, 2, 0, 0), LAVA = place(43.5, -57.2, 3.5, 30, 10), HORIZON = place(0.5, -40, 5.5, 180, 0), NETHER = place(0.5, 160, 0.5, 30, 0);

	/** Ticks of the recording: clear, in the rain, in the dark with night vision, and above the nether. */
	private long clear, rainy, sees, nether;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (Only.leavesOut(AirTest.class) || !RealCore.isThere()) return;
		List<String> wrong = new ArrayList<>();
		try (RealCore core = new RealCore(context, "")) {
			part(wrong, "leave", () -> leave(context, core));
			Story story = story(context, core);
			Replay replay = ReplayTest.open(context, story.id());
			part(wrong, "fog", () -> fog(context, core, story, replay));
			part(wrong, "sky", () -> sky(context, core, story, replay));
			part(wrong, "around", () -> around(context, core, story, replay));
			part(wrong, "weather", () -> weather(context, core, story, replay));
			part(wrong, "dark", () -> dark(context, core, story, replay));
			part(wrong, "water", () -> water(context, core, story, replay));
			part(wrong, "cost", () -> cost(context, core, story, replay));
			part(wrong, "points", () -> points(context, core, story, replay));
			part(wrong, "gone", () -> gone(context, story, replay));
			ReplayTest.close(context);
			part(wrong, "same", () -> same(context, core, story));
			part(wrong, "rainsound", () -> rainsound(context, core, story));
			part(wrong, "clash", () -> clash(context, core, story));
		}
		check(wrong.isEmpty(), wrong.toString());
	}

	private static void part(List<String> wrong, String name, Runnable test) {
		if (Only.leavesOut(AirTest.class, name)) return;
		try {
			test.run();
		} catch (AssertionError e) {
			say("%s: WRONG: %s", name, e.getMessage());
			wrong.add(name + ": " + e.getMessage());
		}
	}

	private static void check(boolean fine, String what) {
		if (!fine) throw new AssertionError(what);
	}

	private static void say(String text, Object... with) {
		LoggerFactory.getLogger("teseract-test").info("RESULT {} air {}", ReplayTest.GRAPHICS, String.format(Locale.ROOT, text, with));
	}

	// ---- the recording

	private Story story(ClientGameTestContext context, RealCore core) {
		return ReplayTest.record(context, core, "air", world -> {
			var server = world.getServer();
			class Now {
				long after(int ticks, String... commands) {
					for (String one : commands) server.runCommand(one);
					context.waitTicks(ticks);
					return context.computeOnClient(_ -> (long) RecordWatch.truths.size() - 1);
				}
			}
			Now now = new Now();
			now.after(60, "kill @e[type=!minecraft:player]");
			clear = now.after(60, "kill @e[type=!minecraft:player]", "time set 6000", "tp @p 0 -60 0 180 0", "bossbar remove test:boss", "fill -16 -60 -16 16 -58 16 minecraft:air",
					"fill -30 -60 45 30 -40 45 minecraft:white_concrete", "fill 80 -60 45 120 -40 45 minecraft:white_concrete", "fill 40 -60 0 46 -54 6 minecraft:lava",
					"fill -45 -60 0 -35 -53 12 minecraft:stone hollow", "fill -44 -59 11 -36 -54 11 minecraft:white_concrete", "fill -41 -58 11 -39 -56 11 minecraft:red_concrete",
					"fillbiome 84 -64 -12 116 -36 20 minecraft:desert");
			rainy = now.after(160, "weather rain");
			// A picture of the ticks before, too.
			rainy -= 20;
			sees = now.after(60, "weather clear", "tp @p -39.5 -59 2 0 0", "effect give @p minecraft:night_vision infinite 0 true");
			server.runCommand("effect clear @p");
			server.runCommand("execute in minecraft:the_nether run forceload add -20 -20 19 19");
			server.runCommand("execute in minecraft:the_nether run fill -8 128 -8 8 128 8 minecraft:stone");
			server.runCommand("execute in minecraft:the_nether run tp @p 0 129 0");
			GameCore.until(context, "the player is there", () -> context.computeOnClient(game -> game.level != null && game.level.dimension() == Level.NETHER));
			nether = now.after(60);
		});
	}

	// ---- pictures

	/** A scene with one camera that stands, at noon. */
	private static TestScene from(RealCore core, Story story, String place) {
		TestScene scene = new TestScene(core::ok, story.id());
		if (place != null) scene.track("camera", null, List.of(key(0, place, "hold")));
		scene.track("time_of_day", null, List.of(key(0, "6000", "hold")));
		return scene;
	}

	private static TestScene with(TestScene scene, String kind, String settings, String value) {
		scene.track(kind, settings, List.of(key(0, value, "hold")));
		return scene;
	}

	private static Picture picture(ClientGameTestContext context, Replay replay, TestScene scene, long tick, String name) {
		ScenePlayer player = context.computeOnClient(_ -> new ScenePlayer(replay, Facts.CameraSource.scene(scene.id)));
		Picture picture = CameraTest.picture(context, replay, player, tick / 20.0);
		context.runOnClient(_ -> player.close());
		picture.save(CameraTest.PICTURES.resolve("air-" + name + ".png"));
		return picture;
	}

	/** Red, green and blue of a color. The pack of the tests exchanges red and blue. */
	private static int[] parts(int color) {
		int red = color >> 16 & 255, blue = color & 255;
		return ShaderPacks.isInUse() ? new int[] {blue, color >> 8 & 255, red} : new int[] {red, color >> 8 & 255, blue};
	}

	private static int[] middle(Picture of) {
		return parts(of.pixels()[of.height() / 2 * of.width() + of.width() / 2]);
	}

	private static boolean near(int[] a, int[] b, int by) {
		return Math.abs(a[0] - b[0]) <= by && Math.abs(a[1] - b[1]) <= by && Math.abs(a[2] - b[2]) <= by;
	}

	/** How bright a part of the picture is, 0 to 255. */
	private static double brightness(Picture of, double from, double to) {
		return Arrays.stream(of.pixels(), (int) (from * of.height()) * of.width(), (int) (to * of.height()) * of.width()).mapToDouble(one -> ((one >> 16 & 255) + (one >> 8 & 255) + (one & 255)) / 3.0).average().orElseThrow();
	}

	/** Pixels in the upper part that are not exactly this color. */
	private static long others(Picture of, double to, int color) {
		int[] wanted = {color >> 16 & 255, color >> 8 & 255, color & 255};
		return Arrays.stream(of.pixels(), 0, (int) (to * of.height()) * of.width()).filter(one -> !Arrays.equals(parts(one), wanted)).count();
	}

	// ---- parts

	private void fog(ClientGameTestContext context, RealCore core, Story story, Replay replay) {
		String red = "{\"red\": 200, \"green\": 40, \"blue\": 40}";
		Picture plain = picture(context, replay, from(core, story, WALL), clear, "plain");
		Picture near = picture(context, replay, with(with(from(core, story, WALL), "fog", null, "{\"start\": 5, \"end\": 20}"), "fog_color", null, red), clear, "fog-near");
		Picture far = picture(context, replay, with(with(from(core, story, WALL), "fog", null, "{\"start\": 500, \"end\": 600}"), "fog_color", null, red), clear, "fog-far");
		Picture half = picture(context, replay, with(with(from(core, story, WALL), "fog", null, "{\"start\": 0, \"end\": 80}"), "fog_color", null, red), clear, "fog-half");
		say("fog: a white wall 40 blocks away is %s without a wish, %s in fog from 5 to 20, %s in fog from 0 to 80, %s in fog from 500 to 600", Arrays.toString(middle(plain)), Arrays.toString(middle(near)), Arrays.toString(middle(half)), Arrays.toString(middle(far)));
		// The setting that takes the color of the fog from the sky.
		boolean usual = context.computeOnClient(game -> {
			boolean was = game.options.improvedFog().get();
			game.options.improvedFog().set(true);
			return was;
		});
		context.waitTicks(20);
		Picture improved = picture(context, replay, with(with(from(core, story, WALL), "fog", null, "{\"start\": 5, \"end\": 20}"), "fog_color", null, red), clear, "fog-improved");
		Picture screen = picture(context, replay, with(with(from(core, story, HORIZON), "sky_color", null, SCREEN), "weather", null, NO_WEATHER), clear, "sky-improved");
		// A Sodium that chooses its fog at another place: then the setting stays as it is, or the game would end, and the note of the scene says so.
		follows(context, false);
		Picture deaf = picture(context, replay, with(with(from(core, story, WALL), "fog", null, "{\"start\": 5, \"end\": 20}"), "fog_color", null, red), clear, "fog-deaf");
		List<String> missing = context.computeOnClient(_ -> teseract.air.Air.without(new Cameras.Look(null, new Cameras.Color(200, 40, 40), null, null, null)));
		follows(context, null);
		say("fog: beside a Sodium that does not hear of it the wall is %s, and what is said to be missing is %s", Arrays.toString(middle(deaf)), missing);
		check(missing.equals(List.of("fog_color")), "nobody hears that the color of the fog is missing");
		boolean kept = context.computeOnClient(game -> {
			boolean on = game.options.improvedFog().get();
			game.options.improvedFog().set(usual);
			return on;
		});
		context.waitTicks(20);
		long others = others(screen, 0.49, GREEN);
		say("fog: with improved fog the wall is %s, %d pixels of a green sky are not green, and the setting is still on: %s", Arrays.toString(middle(improved)), others, kept);
		check(near(middle(improved), new int[] {200, 40, 40}, 1) && others == 0 && kept, "improved fog has its own color");
		check(near(middle(near), new int[] {200, 40, 40}, 1), "the wall does not have the color of the fog");
		check(near(middle(far), middle(plain), 8), "there is fog before the wall");
		check(!near(middle(half), middle(near), 20) && !near(middle(half), middle(far), 20), "fog does not grow with the distance");
	}

	private static void follows(ClientGameTestContext context, Boolean answer) {
		context.runOnClient(_ -> {
			try {
				var field = teseract.air.Air.class.getDeclaredField("follows");
				field.setAccessible(true);
				field.set(null, answer);
			} catch (ReflectiveOperationException e) {
				throw new AssertionError(e);
			}
		});
	}

	/** One color above the horizon, whatever the game would have there. */
	private void sky(ClientGameTestContext context, RealCore core, Story story, Replay replay) {
		List<String> wrong = new ArrayList<>();
		record Case(String name, String place, String time, long tick) {}
		for (Case one : List.of(new Case("noon", HORIZON, "6000", clear), new Case("sunset", place(0.5, -40, 5.5, 90, 0), "12600", clear), new Case("midnight", HORIZON, "18000", clear), new Case("up", place(0.5, -40, 5.5, 180, -80), "6000", clear), new Case("rain", HORIZON, "6000", rainy),
				new Case("nether", NETHER, "6000", nether), new Case("eyes", null, "6000", clear))) {
			TestScene scene = new TestScene(core::ok, story.id());
			if (one.place != null) scene.track("camera", null, List.of(key(0, one.place, "hold")));
			with(with(with(scene, "time_of_day", null, one.time), "sky_color", null, SCREEN), "weather", null, NO_WEATHER);
			Picture picture = picture(context, replay, scene, one.tick, "sky-" + one.name);
			// The horizon itself lies a little below the middle, and land far away in the fog has the same color.
			double to = one.name.equals("up") ? 1 : 0.49;
			long others = others(picture, to, GREEN);
			say("sky: %s: %d of %d pixels above the horizon are not 0/177/64, the first is %s", one.name, others, (long) (to * picture.height()) * picture.width(), Arrays.toString(parts(picture.pixels()[0])));
			if (others > 0) wrong.add(one.name + ": " + others);
		}
		// Another color for the fog than for the sky: the wall gets the one, what is above it the other.
		String close = "{\"start\": 5, \"end\": 20}";
		// From the same place before: Sodium then knows only the land in the fog.
		picture(context, replay, with(with(from(core, story, WALL), "sky_color", null, SCREEN), "fog", null, close), clear, "sky-in-fog");
		Picture two = picture(context, replay, with(with(with(from(core, story, WALL), "sky_color", null, SCREEN), "fog_color", null, "{\"red\": 40, \"green\": 40, \"blue\": 200}"), "fog", null, close), clear, "sky-and-fog");
		say("sky: with blue fog the wall is %s and the sky %s", Arrays.toString(middle(two)), Arrays.toString(parts(two.pixels()[0])));
		// Iris fills the picture by itself, with the color of the fog. The note of a scene says that the sky may be missing.
		if (!near(middle(two), new int[] {40, 40, 200}, 1) || !ShaderPacks.isInUse() && !near(parts(two.pixels()[0]), new int[] {0, 177, 64}, 0)) wrong.add("two colors");
		check(wrong.isEmpty(), wrong.toString());
	}

	/** The user flies around in the scene. */
	private void around(ClientGameTestContext context, RealCore core, Story story, Replay replay) {
		TestScene scene = with(with(from(core, story, HORIZON), "sky_color", null, SCREEN), "weather", null, NO_WEATHER);
		ScenePlayer player = context.computeOnClient(_ -> new ScenePlayer(replay, Facts.CameraSource.scene(scene.id)));
		CameraTest.picture(context, replay, player, clear / 20.0);
		context.runOnClient(_ -> {
			player.throughCamera(false);
			replay.viewer().look(new Viewer.Camera(5, -40, 5, 200, -10, 0, 70));
		});
		context.waitTicks(5);
		Picture free = CameraTest.picture(context, replay, player, clear / 20.0);
		context.runOnClient(_ -> player.close());
		free.save(CameraTest.PICTURES.resolve("air-sky-free.png"));
		long others = others(free, 0.49, GREEN);
		say("around: %d pixels are not green around a free camera", others);
		check(others == 0, others + " pixels are not green around a free camera");
	}

	/** After all of these scenes the recording looks as if there never had been one. */
	private void gone(ClientGameTestContext context, Story story, Replay replay) {
		Viewer.Camera there = new Viewer.Camera(0.5, -40, 5.5, 180, 0, 0, 70);
		Picture after = WatchTest.picture(context, replay, clear / 20.0, viewer -> viewer.look(there), "air-after-scenes");
		ReplayTest.close(context);
		Replay fresh = ReplayTest.open(context, story.id());
		Picture before = WatchTest.picture(context, fresh, clear / 20.0, viewer -> viewer.look(there), "air-before-scenes");
		say("gone: without a scene %.3f%% of the recording look different from one that was just opened", 100 * after.difference(before));
		check(after.difference(before) < PreviewTest.LIKE, "something stays when the scene is left");
	}

	/** How many columns of rain and of snow the last picture had. */
	private static int[] columns(ClientGameTestContext context) {
		return context.computeOnClient(game -> {
			var weather = game.gameRenderer.gameRenderState().levelRenderState.weatherRenderState;
			return new int[] {weather.rainColumns.size(), weather.snowColumns.size()};
		});
	}

	private void weather(ClientGameTestContext context, RealCore core, Story story, Replay replay) {
		record Case(String name, String place, long tick, String settings, String value, boolean rain, boolean snow) {}
		String snow = "{\"falls\": \"snow\"}", rain = "{\"falls\": \"rain\"}";
		List<String> wrong = new ArrayList<>();
		java.util.Map<String, Picture> all = new java.util.HashMap<>();
		for (Case one : List.of(new Case("clear", WALL, clear, null, null, false, false), new Case("rainy", WALL, rainy, null, null, true, false), new Case("clear-rain", WALL, clear, null, RAIN, true, false), new Case("rainy-clear", WALL, rainy, null, NO_WEATHER, false, false),
				new Case("clear-snow", WALL, clear, snow, RAIN, false, true), new Case("desert", DESERT, clear, null, RAIN, false, false), new Case("desert-snow", DESERT, clear, snow, RAIN, false, true), new Case("desert-rain", DESERT, clear, rain, RAIN, true, false),
				new Case("clear-thunder", WALL, clear, null, "{\"rain\": 1, \"thunder\": 1}", true, false))) {
			TestScene scene = from(core, story, one.place);
			if (one.value != null) with(scene, "weather", one.settings, one.value);
			ScenePlayer player = context.computeOnClient(_ -> new ScenePlayer(replay, Facts.CameraSource.scene(scene.id)));
			Picture picture = CameraTest.picture(context, replay, player, one.tick / 20.0);
			int[] columns = columns(context);
			context.runOnClient(_ -> player.close());
			picture.save(CameraTest.PICTURES.resolve("air-weather-" + one.name + ".png"));
			all.put(one.name, picture);
			say("weather: %s: %d columns of rain, %d of snow, sky %.0f bright", one.name, columns[0], columns[1], brightness(picture, 0, 0.1));
			if (columns[0] > 0 != one.rain || columns[1] > 0 != one.snow) wrong.add(one.name + ": " + Arrays.toString(columns));
		}
		double falls = all.get("clear").difference(all.get("clear-rain")), alike = all.get("rainy").difference(all.get("clear-rain")), gone = all.get("clear").difference(all.get("rainy-clear")), snows = all.get("clear-rain").difference(all.get("clear-snow")), desert = all.get("desert").difference(all.get("desert-snow"));
		say("weather: rain changes %.0f%% of a clear picture, which then is %.1f%% apart from the recorded rain; without its rain the rainy one is %.1f%% apart from the clear one; snow instead of rain changes %.1f%%, snow in the desert %.1f%%", 100 * falls, 100 * alike, 100 * gone, 100 * snows, 100 * desert);
		if (falls < 0.3 || snows < 0.01 || desert < 0.01) wrong.add("the rain or the snow cannot be seen");
		if (gone > 0.05) wrong.add("something of the recorded rain is left");
		double grey = brightness(all.get("clear-rain"), 0, 0.1), thunder = brightness(all.get("clear-thunder"), 0, 0.1);
		if (thunder > 0.8 * grey) wrong.add("thunder does not make the sky dark: " + thunder + ", " + grey);
		check(wrong.isEmpty(), wrong.toString());
	}

	private void dark(ClientGameTestContext context, RealCore core, Story story, Replay replay) {
		double plain = brightness(picture(context, replay, from(core, story, ROOM), clear, "dark-plain"), 0, 1), none = brightness(picture(context, replay, with(from(core, story, ROOM), "night_vision", null, "0"), clear, "dark-0"), 0, 1),
				some = brightness(picture(context, replay, with(from(core, story, ROOM), "night_vision", null, "0.5"), clear, "dark-half"), 0, 1), all = brightness(picture(context, replay, with(from(core, story, ROOM), "night_vision", null, "1"), clear, "dark-1"), 0, 1);
		double recorded = brightness(picture(context, replay, from(core, story, null), sees, "dark-eyes"), 0, 1), taken = brightness(picture(context, replay, with(from(core, story, null), "night_vision", null, "0"), sees, "dark-eyes-0"), 0, 1);
		say("dark: a closed room is %.1f bright without a wish, %.1f with 0, %.1f with 0.5, %.1f with 1; through eyes with night vision %.1f, and %.1f with 0", plain, none, some, all, recorded, taken);
		check(none < 25 && Math.abs(plain - none) < 1, "it is not dark");
		check(some > none + 10 && all > some + 10 && all > 60, "one does not see more in the dark");
		check(recorded > 80 && taken < 25, "the night vision of the recorded player stays");
	}

	/** An eye in lava sees no farther than before, whatever the scene says about the air. */
	private void water(ClientGameTestContext context, RealCore core, Story story, Replay replay) {
		Picture plain = picture(context, replay, from(core, story, LAVA), clear, "lava-plain"), wishes = picture(context, replay, with(with(from(core, story, LAVA), "fog", null, "{\"start\": 500, \"end\": 600}"), "sky_color", null, SCREEN), clear, "lava");
		say("water: the inside of lava is %.3f%% different with far fog and a green sky", 100 * plain.difference(wishes));
		check(plain.difference(wishes) < 0.001, "the camera sees through lava");
	}

	/** What a scene without any wish costs: the question that every place in the game asks. */
	private void cost(ClientGameTestContext context, RealCore core, Story story, Replay replay) {
		double none = asking(context);
		TestScene plain = from(core, story, WALL);
		ScenePlayer player = context.computeOnClient(_ -> new ScenePlayer(replay, Facts.CameraSource.scene(plain.id)));
		CameraTest.picture(context, replay, player, clear / 20.0);
		double scene = asking(context);
		context.runOnClient(_ -> player.close());
		say("cost: asking for the rain takes %.1f ns without a scene, %.1f ns in a scene without wishes", none, scene);
		check(Math.max(none, scene) < 200, "asking is slow");
	}

	private static double asking(ClientGameTestContext context) {
		return context.computeOnClient(_ -> {
			int count = 5_000_000;
			double best = Double.MAX_VALUE;
			for (int round = 0; round < 5; round++) {
				float sum = 0;
				long since = System.nanoTime();
				for (int i = 0; i < count; i++) sum += teseract.air.Air.rain(i & 1);
				long took = System.nanoTime() - since;
				if (sum != count / 2) throw new AssertionError("the rain is not the recorded one: " + sum);
				best = Math.min(best, (double) took / count);
			}
			return best;
		});
	}

	/** The user's game keeps restart points while a scene is open. They are the world of the recording, and not that of the scene. */
	private void points(ClientGameTestContext context, RealCore core, Story story, Replay replay) {
		TestScene scene = with(new TestScene(core::ok, story.id()), "weather", null, "{\"rain\": 1, \"thunder\": 1}");
		scene.track("time_of_day", null, List.of(key(0, "18000", "hold")));
		scene.track("night_vision", null, List.of(key(0, "1", "hold")));
		scene.track("camera", null, List.of(key(0, WALL, "hold")));
		ScenePlayer player = context.computeOnClient(_ -> new ScenePlayer(replay, Facts.CameraSource.scene(scene.id)));
		CameraTest.picture(context, replay, player, clear / 20.0);
		StartState with = context.computeOnClient(game -> {
			check(game.level.getRainLevel(1) == 1, "the scene does not make it rain");
			return ReplayCheck.now(replay);
		});
		context.runOnClient(_ -> player.close());
		// The scene is left with the next frame.
		context.waitTicks(3);
		StartState without = context.computeOnClient(game -> {
			ReplayCheck.go(replay, clear);
			check(game.level.getRainLevel(1) < 0.5, "it still rains: " + game.level.getRainLevel(1));
			return ReplayCheck.now(replay);
		});
		check(with.packets().size() == without.packets().size(), with.packets().size() + " packets and " + without.packets().size());
		List<Integer> others = new ArrayList<>();
		for (int i = 0; i < with.packets().size(); i++) if (!Arrays.equals(with.packets().get(i), without.packets().get(i))) others.add(i);
		check(others.isEmpty(), "a scene gets into restart points, in the packets " + others);
		say("points: night, rain and thunder of a scene are not in a restart point that is kept meanwhile");
	}

	/** All of it one after the other, here and in a hidden game, whose first picture is right at once. And the first picture of a video. */
	private void same(ClientGameTestContext context, RealCore core, Story story) {
		TestScene scene = new TestScene(core::ok, story.id());
		core.ok("scene_set_range", "--scene_id", scene.id.toString(), "--start_tick", Long.toString(clear - 20));
		scene.track("camera", null, List.of(key(0, WALL, "hold"), key(1, DESERT, "hold"), key(1.5, HORIZON, "hold"), key(3, HORIZON, "hold")));
		scene.track("time_of_day", null, List.of(key(0, "6000", "linear"), key(3, "13000", "linear")));
		scene.track("weather", "{\"falls\": \"snow\"}", List.of(key(0, RAIN, "hold"), key(1.5, NO_WEATHER, "hold")));
		scene.track("fog", null, List.of(key(0, "{\"start\": 0, \"end\": 200}", "linear"), key(3, "{\"start\": 40, \"end\": 100}", "linear")));
		scene.track("fog_color", null, List.of(key(0, "{\"red\": 200, \"green\": 120, \"blue\": 120}", "linear"), key(3, "{\"red\": 40, \"green\": 60, \"blue\": 160}", "linear")));
		scene.track("sky_color", null, List.of(key(0, "{\"red\": 220, \"green\": 200, \"blue\": 160}", "linear"), key(3, SCREEN, "linear")));
		scene.track("night_vision", null, List.of(key(0, "0", "linear"), key(3, "1", "linear")));
		List<Picture> here = PreviewTest.same(context, core, story, scene, "air", 0.2, 0, 1.2, 2.5);
		// The recorded rain is asked for as rain in a clear part, and begins with the first picture.
		TestScene rain = with(with(new TestScene(core::ok, story.id()), "time_of_day", null, "6000"), "weather", null, RAIN);
		rain.track("camera", null, List.of(key(0, WALL, "hold"), key(0.5, WALL, "hold")));
		core.ok("scene_set_range", "--scene_id", rain.id.toString(), "--start_tick", Long.toString(clear));
		int width = here.getFirst().width(), height = here.getFirst().height();
		Replay replay = ReplayTest.open(context, story.id());
		Picture first = picture(context, replay, rain, 0, "rain-here");
		ReplayTest.close(context);
		Picture preview = PreviewTest.pictures(PreviewTest.ask(core, rain, "air-rain", width, height, 0)).getFirst();
		Picture video = read(ExportTest.pictures(new ExportTest.Job(context, core, rain.id, ExportTest.settings(width, height, 20, "png_sequence", "")).done()).getFirst());
		preview.save(CameraTest.PICTURES.resolve("air-rain-preview.png"));
		video.save(CameraTest.PICTURES.resolve("air-rain-video.png"));
		say("same: rain from the first picture on: %.3f%% of the preview and %.3f%% of the first picture of the video differ", 100 * first.difference(preview), 100 * first.difference(video));
		check(first.difference(preview) < PreviewTest.LIKE && first.difference(video) < PreviewTest.LIKE, "the rain comes in slowly");
	}

	private static Picture read(Path file) {
		var image = CameraTest.read(file);
		return new Picture(image.getWidth(), image.getHeight(), image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth()));
	}

	/** Two seconds of video beside nothing that makes a sound. */
	private void rainsound(ClientGameTestContext context, RealCore core, Story story) {
		PreviewTest.prepare(context);
		double[] loud = new double[4];
		for (int i = 0; i < 4; i++) {
			TestScene scene = new TestScene(core::ok, story.id());
			core.ok("scene_set_range", "--scene_id", scene.id.toString(), "--start_tick", Long.toString(i < 2 ? clear - 40 : rainy - 20));
			scene.track("camera", null, List.of(key(0, WALL.replace("-50", "-58"), "hold"), key(2, WALL.replace("-50", "-58"), "hold")));
			if (i % 2 == 1) with(scene, "weather", null, i == 1 ? RAIN : NO_WEATHER);
			loud[i] = ExportTest.loud(ExportTest.listen(context, core, scene, ""), 0.2, 2);
		}
		say("rainsound: a clear recording is %.5f loud and %.5f with the rain of a scene; a rainy one %.5f and %.5f without its rain", loud[0], loud[1], loud[2], loud[3]);
		check(loud[1] > 0.0005 && loud[1] > 20 * loud[0], "the rain of the scene is not heard");
		check(loud[2] > 0.0005 && loud[3] < loud[2] / 20, "a clear scene sounds like rain");
	}

	/** Another mod holds one of the places. The hidden game says so and draws the scene without all of this. */
	private void clash(ClientGameTestContext context, RealCore core, Story story) {
		context.runOnClient(game -> game.options.save());
		WatchTest.tellHow(context, "-Dmisfit=air");
		TestScene plain = from(core, story, WALL), wishes = from(core, story, WALL);
		with(with(with(with(with(wishes, "fog", null, "{\"start\": 5, \"end\": 20}"), "fog_color", null, SCREEN), "sky_color", null, SCREEN), "weather", null, RAIN), "night_vision", null, "1");
		JsonObject usual = PreviewTest.ask(core, plain, "air-clash-plain", 320, 180, clear / 20.0), told = PreviewTest.ask(core, wishes, "air-clash", 320, 180, clear / 20.0);
		double apart = PreviewTest.pictures(usual).getFirst().difference(PreviewTest.pictures(told).getFirst());
		say("clash: beside a mod in its way %.3f%% of the picture differ from one without wishes, and the note is: %s", 100 * apart, told.get("note"));
		check(!usual.has("note"), usual.toString());
		String note = told.has("note") ? told.get("note").getAsString() : "";
		// The first sentence has five names in the language of this computer. The rarer ones carry the name of the track, too.
		check(note.split("\\.")[0].split(", ").length == 5 && List.of("fog_color", "sky_color", "night_vision").stream().allMatch(note::contains), "not all is said: " + note);
		check(apart < PreviewTest.LIKE, "a part of the wishes is drawn");
		WatchTest.tellHow(context);
	}

	/** The user's own world looks after a scene as it did before, though the recording and the scene had all that there is. */
	private void leave(ClientGameTestContext context, RealCore core) {
		Picture[] own = new Picture[2];
		var world = context.worldBuilder().create();
		try {
			world.getConnection().waitForChunksRender();
			for (String one : List.of("time set 6000", "gamerule advance_time false", "gamerule advance_weather false", "gamerule spawn_mobs false", "tp @p 0 -60 0 180 -5", "fill -4 -60 -12 4 -55 -12 minecraft:white_concrete")) world.getServer().runCommand(one);
			context.waitTicks(40);
			world.getServer().runCommand("kill @e[type=!minecraft:player]");
			context.waitTicks(40);
			own[0] = own(context, "own-before");
		} finally {
			world.close();
		}
		Story story = ReplayTest.record(context, core, "leave", _ -> context.waitTicks(40));
		Replay replay = ReplayTest.open(context, story.id());
		TestScene scene = from(core, story, HORIZON);
		with(with(with(with(with(scene, "fog", null, "{\"start\": 0, \"end\": 30}"), "fog_color", null, "{\"red\": 200, \"green\": 40, \"blue\": 40}"), "sky_color", null, SCREEN), "weather", "{\"falls\": \"snow\"}", "{\"rain\": 1, \"thunder\": 1}"), "night_vision", null, "1");
		ScenePlayer player = context.computeOnClient(_ -> new ScenePlayer(replay, Facts.CameraSource.scene(scene.id)));
		CameraTest.picture(context, replay, player, 1).save(CameraTest.PICTURES.resolve("air-leave-scene.png"));
		// Straight out of the scene.
		ReplayTest.close(context);
		try (var again = world.getWorldSave().open()) {
			again.getConnection().waitForChunksRender();
			context.waitTicks(20);
			own[1] = own(context, "own-after");
		}
		say("leave: %.3f%% of the user's own world look different after a scene, %d colors", 100 * own[0].difference(own[1]), own[1].colors());
		check(own[0].difference(own[1]) < PreviewTest.LIKE, "something of the scene is left");
	}

	/** Without clouds, which drive on, and without the hand. */
	private static Picture own(ClientGameTestContext context, String name) {
		CompletableFuture<Picture> done = new CompletableFuture<>();
		var clouds = context.computeOnClient(game -> game.options.cloudStatus().get());
		context.runOnClient(game -> game.options.cloudStatus().set(net.minecraft.client.CloudStatus.OFF));
		context.getInput().pressKey(options -> options.keyToggleGui);
		context.waitTicks(5);
		context.runOnClient(_ -> FrameWatch.after = () -> {
			FrameWatch.after = null;
			Screenshot.takeScreenshot(Minecraft.getInstance().gameRenderer.mainRenderTarget(), image -> {
				try (image) {
					done.complete(new Picture(image.getWidth(), image.getHeight(), image.getPixels()));
				}
			});
		});
		GameCore.until(context, "the picture " + name, done::isDone);
		context.getInput().pressKey(options -> options.keyToggleGui);
		context.runOnClient(game -> game.options.cloudStatus().set(clouds));
		done.join().save(CameraTest.PICTURES.resolve("air-" + name + ".png"));
		return done.join();
	}
}
