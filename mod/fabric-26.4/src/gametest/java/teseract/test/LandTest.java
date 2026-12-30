package teseract.test;

import static teseract.test.TestScene.key;
import static teseract.test.TestScene.place;

import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.world.level.levelgen.Heightmap;
import org.slf4j.LoggerFactory;
import teseract.camera.ScenePlayer;
import teseract.camera.Shots;
import teseract.link.Facts;
import teseract.record.RecordKeys;
import teseract.record.Recording;
import teseract.replay.Replay;
import teseract.replay.ReplayCheck.Picture;
import teseract.replay.Shows;
import teseract.replay.Viewer;
import teseract.replay.Visible;
import teseract.test.ReplayTest.Story;

/** Blocks that a scene hides, in pictures. Later in the recording the same blocks are really taken away, and that is what it should look like. */
public final class LandTest implements FabricClientGameTest {
	/** Before a wall with gold behind it; before a glass tank with kelp and a fence; before a chest, a torch, a campfire and a beacon; and inside of a pool. */
	private static final String WALL = place(0.5, -58, 0.5, 0, 0), TANK = place(0.5, -58, -4.5, 180, 0), THINGS = place(30.5, -57, 0.5, 0, 0), POOL = place(-35, -56.5, 5.5, 90, 0);

	/** Ticks of the recording: before anything stands there, with all of it, without the blocks, and without the water in the tank. */
	private long before, full, gone, dry;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (Only.leavesOut(LandTest.class) || !RealCore.isThere()) return;
		List<String> wrong = new ArrayList<>();
		try (RealCore core = new RealCore(context, "")) {
			Story story = story(context, core);
			Replay replay = ReplayTest.open(context, story.id());
			Stage stage = new Stage(context, core, story, replay);
			part(wrong, "kinds", () -> kinds(stage));
			part(wrong, "water", () -> water(stage));
			part(wrong, "things", () -> things(stage));
			part(wrong, "back", () -> back(stage));
			part(wrong, "leap", () -> leap(stage));
			part(wrong, "slow", () -> slow(stage));
			part(wrong, "shadow", () -> shadow(stage));
			part(wrong, "without", () -> without(context));
			ReplayTest.close(context);
			part(wrong, "next", () -> next(context, core, story));
			part(wrong, "room", () -> room(context, core));
			part(wrong, "clash", () -> clash(context, core, story));
			// Takes some minutes: only for who asks for it by name. -Ptimes=32 for another distance than 12.
			if (Only.names(LandTest.class, "wide")) part(wrong, "wide", () -> wide(context, core, Integer.getInteger("teseract.test.times", 12)));
		}
		check(wrong.isEmpty(), wrong.toString());
	}

	private static void part(List<String> wrong, String name, Runnable test) {
		if (Only.leavesOut(LandTest.class, name)) return;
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
		LoggerFactory.getLogger("teseract-test").info("RESULT {} land {}", ReplayTest.GRAPHICS, String.format(Locale.ROOT, text, with));
	}

	// ---- the recording

	private Story story(ClientGameTestContext context, RealCore core) {
		return ReplayTest.record(context, core, "land", world -> {
			var server = world.getServer();
			class Now {
				long after(int ticks, String... commands) {
					for (String one : commands) server.runCommand(one);
					context.waitTicks(ticks);
					return context.computeOnClient(_ -> (long) RecordWatch.truths.size() - 1);
				}
			}
			Now now = new Now();
			now.after(20, "kill @e[type=!minecraft:player]", "time set 6000", "tp @p 0 -60 -2 0 0", "gamerule random_tick_speed 0", "fill -30 -60 14 46 -44 14 minecraft:white_concrete", "fill -20 -60 -22 20 -46 -22 minecraft:white_concrete");
			before = now.after(60, "kill @e[type=!minecraft:player]");
			now.after(20, "fill -6 -60 11 6 -55 11 minecraft:gold_block", "fill -6 -60 8 6 -54 10 minecraft:stone",
					// The tank, one block deep.
					"fill -6 -60 -14 6 -55 -12 minecraft:glass hollow", "fill -5 -59 -13 5 -56 -13 minecraft:water", "fill -3 -59 -13 -3 -57 -13 minecraft:kelp_plant", "setblock -3 -56 -13 minecraft:kelp", "fill 3 -59 -13 3 -57 -13 minecraft:oak_fence[waterlogged=true]",
					"setblock 26 -60 8 minecraft:chest[facing=north]", "setblock 29 -60 8 minecraft:torch", "setblock 32 -60 8 minecraft:campfire", "fill 35 -60 7 37 -60 9 minecraft:iron_block", "setblock 36 -59 8 minecraft:beacon",
					"fill -42 -60 0 -30 -54 11 minecraft:glass hollow", "fill -41 -59 1 -31 -55 10 minecraft:water");
			full = now.after(140, "kill @e[type=!minecraft:player]");
			// Nothing flows out of the pool, because its glass stays.
			gone = now.after(120, "fill -6 -60 8 6 -54 10 minecraft:air", "fill -3 -59 -13 -3 -56 -13 minecraft:water", "setblock 26 -60 8 minecraft:air", "setblock 29 -60 8 minecraft:air", "setblock 32 -60 8 minecraft:air", "setblock 36 -59 8 minecraft:air",
					"fill -41 -59 1 -31 -55 10 minecraft:air", "kill @e[type=!minecraft:player]");
			dry = now.after(60, "fill -5 -59 -13 5 -56 -13 minecraft:air", "fill 3 -59 -13 3 -57 -13 minecraft:oak_fence", "kill @e[type=!minecraft:player]");
		});
	}

	// ---- pictures

	/** Nobody stands in the way. */
	private static Shows hiding(Map<String, Boolean> blocks) {
		Map<String, Boolean> visible = new HashMap<>(blocks);
		visible.put("players", false);
		return new Shows(false, false, false, false, false, false, false, false, false, Visible.of(visible));
	}

	private static Shows hiding(String... kinds) {
		Map<String, Boolean> visible = new HashMap<>();
		for (String one : kinds) visible.put("block:minecraft:" + one, false);
		return hiding(visible);
	}

	private record Stage(ClientGameTestContext context, RealCore core, Story story, Replay replay) {
		Picture picture(String name, String place, long tick, Shows shows) {
			TestScene scene = scene(core, story, place, 0);
			ScenePlayer player = context.computeOnClient(_ -> {
				ScenePlayer of = new ScenePlayer(replay, Facts.CameraSource.scene(scene.id));
				replay.viewer().show(shows);
				return of;
			});
			Picture picture = CameraTest.picture(context, replay, player, tick / 20.0);
			context.runOnClient(_ -> player.close());
			picture.save(CameraTest.PICTURES.resolve("land-" + name + ".png"));
			return picture;
		}
	}

	private static TestScene scene(RealCore core, Story story, String place, long start) {
		TestScene scene = new TestScene(core::ok, story.id());
		core.ok("scene_set_range", "--scene_id", scene.id.toString(), "--start_tick", Long.toString(start));
		scene.track("camera", null, List.of(key(0, place, "hold"), key(0.2, place, "hold")));
		scene.track("time_of_day", null, List.of(key(0, "6000", "hold")));
		return scene;
	}

	/** Which part of the pixels in this part of the picture is more than {@code by} of 255 apart. */
	private static double apart(Picture a, Picture b, double left, double top, double right, double bottom, int by) {
		int count = 0, all = 0;
		for (int y = (int) (top * a.height()); y < bottom * a.height(); y++) {
			for (int x = (int) (left * a.width()); x < right * a.width(); x++) {
				int p = a.pixels()[y * a.width() + x], q = b.pixels()[y * a.width() + x], most = 0;
				for (int shift = 0; shift < 24; shift += 8) most = Math.max(most, Math.abs((p >> shift & 255) - (q >> shift & 255)));
				all++;
				if (most > by) count++;
			}
		}
		return (double) count / all;
	}

	private static double apart(Picture a, Picture b) {
		return apart(a, b, 0, 0, 1, 1, 26);
	}

	/** The same where the wall is and what lies behind it. Smoke rises beside it. That it is a little darker there has a check of its own. */
	private static double behind(Picture a, Picture b) {
		return apart(a, b, 0.15, 0, 0.85, 0.7, 64);
	}

	/** How bright the middle of the picture is. */
	private static double bright(Picture of) {
		long sum = 0, count = 0;
		for (int y = (int) (0.3 * of.height()); y < 0.6 * of.height(); y++) {
			for (int x = (int) (0.35 * of.width()); x < 0.65 * of.width(); x++) {
				int p = of.pixels()[y * of.width() + x];
				sum += (p >> 16 & 255) + (p >> 8 & 255) + (p & 255);
				count += 3;
			}
		}
		return (double) sum / count;
	}

	// ---- parts

	/** Behind the wall there is gold, a little darker than if the wall had never been there, and the ground below it has its grass. */
	private void kinds(Stage stage) {
		Picture wall = stage.picture("wall", WALL, full, hiding()), hidden = stage.picture("wall-hidden", WALL, full, hiding("stone")), real = stage.picture("wall-gone", WALL, gone, hiding());
		Picture nothing = stage.picture("nothing", WALL, full, hiding(Map.of("blocks", false))), gold = stage.picture("gold", WALL, full, hiding(Map.of("blocks", false, "block:minecraft:gold_block", true)));
		say("kinds: with the wall hidden %.2f%% are apart from a recording without it, %.2f%% with the wall there; the gold behind it is %.0f bright instead of %.0f; with no blocks at all there are %d colors, and gold alone is %.2f%% of that", 100 * behind(hidden, real), 100 * behind(wall, real), bright(hidden), bright(real), nothing.colors(), 100 * apart(gold, nothing));
		check(behind(wall, real) > 0.05, "there is no wall");
		check(behind(hidden, real) < 0.001, "it does not look as without the wall");
		check(bright(hidden) > 0.75 * bright(real), "it is dark behind the wall");
		check(apart(gold, nothing) > 0.02 && apart(gold, nothing) < 0.3, "it is not the gold alone");
	}

	private void water(Stage stage) {
		Picture tank = stage.picture("tank", TANK, full, hiding()), kelpless = stage.picture("tank-kelp", TANK, full, hiding("kelp", "kelp_plant")), real = stage.picture("tank-kelp-gone", TANK, gone, hiding());
		Picture waterless = stage.picture("tank-water", TANK, full, hiding("water")), dried = stage.picture("tank-water-gone", TANK, dry, hiding()), both = stage.picture("tank-both", TANK, full, hiding("water", "kelp", "kelp_plant"));
		say("water: without kelp %.2f%% are apart from water alone, %.2f%% with it; without water and kelp %.2f%% are apart from a dry tank, %.2f%% with them; the kelp alone is %.2f%%", 100 * apart(kelpless, real), 100 * apart(tank, real), 100 * apart(both, dried), 100 * apart(tank, dried), 100 * apart(waterless, both));
		Picture under = stage.picture("pool", POOL, full, hiding()), air = stage.picture("pool-hidden", POOL, full, hiding("water")), empty = stage.picture("pool-gone", POOL, gone, hiding());
		say("water: from inside of hidden water %.2f%% are apart from an empty pool, %.2f%% from inside of water", 100 * apart(air, empty, 0, 0, 1, 1, 64), 100 * apart(under, empty, 0, 0, 1, 1, 64));
		check(apart(tank, real) > 0.002 && apart(kelpless, real) < 0.002, "the water around the kelp");
		check(apart(tank, dried) > 0.02 && apart(both, dried) < 0.002, "the fence in the water");
		check(apart(waterless, both) > 0.002, "the kelp is gone with the water");
		// A shader pack draws less of the fog in water.
		check(apart(under, empty, 0, 0, 1, 1, 64) > 0.05 && apart(air, empty, 0, 0, 1, 1, 64) < 0.001, "one still sees through water");
	}

	/** From left to right on the picture: beacon, campfire, torch, chest. */
	private void things(Stage stage) {
		Picture all = stage.picture("things", THINGS, full, hiding()), hidden = stage.picture("things-hidden", THINGS, full, hiding("chest", "torch", "campfire", "beacon")), real = stage.picture("things-gone", THINGS, gone, hiding());
		Picture beamless = stage.picture("things-beamless", THINGS, full, hiding(Map.of("beacon_beams", false)));
		double beam = PreviewTest.part(all, beamless, 0, 0, 0.35, 0.3), rest = PreviewTest.part(all, beamless, 0.35, 0, 1, 1), beacon = apart(beamless, real, 0, 0.3, 0.35, 1, 26);
		say("things: hidden they are %.3f%% apart from a recording without them, %.2f%% when they are there; the beam is %.2f%% of its place and %.3f%% of the rest, and the beacon below it is still %.2f%%", 100 * apart(hidden, real), 100 * apart(all, real), 100 * beam, 100 * rest, 100 * beacon);
		check(apart(all, real) > 0.02 && apart(hidden, real) < 0.0005, "something of the hidden things is there: fire, smoke, or a beam");
		check(beam > 0.03 && rest == 0 && beacon > 0.005, "not the beam alone");
	}

	/** Everything is shown again, and it looks as before, also with land that nobody has seen in between. */
	private void back(Stage stage) {
		Picture first = stage.picture("back-first", WALL, full, hiding());
		long since = System.nanoTime();
		stage.picture("back-hidden", WALL, full, hiding("stone", "grass_block"));
		double took = (System.nanoTime() - since) / 1e9;
		Picture again = stage.picture("back-again", WALL, full, hiding());
		stage.picture("back-none", THINGS, full, hiding(Map.of("blocks", false)));
		Picture later = stage.picture("back-later", WALL, full, hiding());
		say("back: %.3f%% differ after two kinds were hidden, %.3f%% after all blocks were, seen from somewhere else; a picture after a change took %.2f s", 100 * first.difference(again), 100 * first.difference(later), took);
		check(first.difference(again) < 0.0001 && first.difference(later) < 0.0001, "not all has come back");
	}

	/** The land changes while it is hidden, and time leaps over that in both directions. */
	private void leap(Stage stage) {
		Shows shows = hiding("stone");
		Picture none = stage.picture("leap-before", WALL, before, shows), first = stage.picture("leap-full", WALL, full, shows), after = stage.picture("leap-gone", WALL, gone, shows), again = stage.picture("leap-back", WALL, full, shows), start = stage.picture("leap-start", WALL, before, shows);
		say("leap: hidden stone is %.3f%% different after a leap back, the time before it %.3f%%, and %.2f%% lie between it and the time without stone", 100 * first.difference(again), 100 * none.difference(start), 100 * behind(first, after));
		check(first.difference(again) < 0.0001 && none.difference(start) < 0.0001 && behind(first, after) < 0.001 && behind(none, first) > 0.02, "a leap changes what is hidden");
	}

	/** Those who build the land are slow, and take longer than anything else on a picture may. No picture is taken before they are done, also not when the wish changes again while they work. */
	private void slow(Stage stage) {
		Shows ground = hiding("stone", "grass_block", "dirt");
		Picture right = first(stage, "slow-right", ground), plain = first(stage, "slow-plain", hiding());
		Slow.inTurn = 60;
		// All land together takes many times as long as this. A single piece is quicker.
		long usual = patience(stage.context, 400_000_000L);
		try {
			long since = System.nanoTime();
			Picture hidden = first(stage, "slow-hidden", ground);
			double took = (System.nanoTime() - since) / 1e9;
			boolean whole = stage.context.computeOnClient(_ -> stage.replay.isWhole());
			stage.context.runOnClient(_ -> stage.replay.viewer().show(hiding("grass_block", "gold_block")));
			stage.context.waitTicks(2);
			Picture back = first(stage, "slow-back", hiding());
			say("slow: with slow builders the ground is hidden after %.1f s, whole: %s, %.3f%% of it differ, and %.3f%% after it is back", took, whole, 100 * hidden.difference(right), 100 * back.difference(plain));
			check(whole && hidden.difference(right) < 0.0001 && back.difference(plain) < 0.0001, "a picture was taken too early");
		} finally {
			Slow.inTurn = 0;
			patience(stage.context, usual);
		}
	}

	/** The first picture that counts as finished, as previews and videos take it. {@link CameraTest#picture} wants three in a row, and would never see one that came too early. */
	private Picture first(Stage stage, String name, Shows shows) {
		return WatchTest.picture(stage.context, stage.replay, full / 20.0, viewer -> {
			viewer.look(new Viewer.Camera(0.5, -58, 0.5, 0, 0, 0, 70));
			viewer.show(shows);
		}, "land-" + name);
	}

	/** Sets how long a picture waits for what does not come, and says how long it was before. */
	private static long patience(ClientGameTestContext context, long nanos) {
		return context.computeOnClient(_ -> {
			try {
				var field = Class.forName("teseract.replay.Drawn").getDeclaredField("longest");
				field.setAccessible(true);
				long before = field.getLong(null);
				field.setLong(null, nanos);
				return before;
			} catch (ReflectiveOperationException e) {
				throw new AssertionError(e);
			}
		});
	}

	/** With {@code -Pshadows}: a hidden wall throws no shadow of a pack, and neither does a hidden chest. */
	private void shadow(Stage stage) {
		if (!HideTest.SHADOWS) return;
		Picture wall = stage.picture("shadow", WALL, full, hiding()), hidden = stage.picture("shadow-hidden", WALL, full, hiding("stone", "chest", "torch", "campfire", "beacon")), real = stage.picture("shadow-gone", WALL, gone, hiding("chest", "torch", "campfire", "beacon"));
		say("shadow: the wall is %.2f%% of what the sun sees, %.3f%% when it is hidden", 100 * wall.difference(real), 100 * hidden.difference(real));
		check(wall.difference(real) > 0.01, "there are no shadows");
		check(hidden.difference(real) < 0.0005, "what is hidden throws a shadow");
	}

	private void without(ClientGameTestContext context) {
		List<String> told = context.computeOnClient(_ -> Shots.without(null, new Shows(false, false, true, false, false, false, false, false, false, Visible.of(Map.of("blocks", false, "block:minecraft:stone", true, "block:minecraft:stnoe", false, "beacon_beams", false)))));
		say("without: %s", told);
		check(told.equals(List.of("block:minecraft:stnoe")), told.toString());
	}

	/** A hidden game draws a scene without some blocks, a scene with all of them, and a video. */
	private void next(ClientGameTestContext context, RealCore core, Story story) {
		PreviewTest.prepare(context);
		Replay replay = ReplayTest.open(context, story.id());
		Stage stage = new Stage(context, core, story, replay);
		Picture here = stage.picture("next-here", WALL, full, hiding("stone")), plain = stage.picture("next-plain", WALL, full, hiding());
		ReplayTest.close(context);
		TestScene hides = scene(core, story, WALL, full), usual = scene(core, story, WALL, full);
		core.ok("scene_set_visible", "--scene_id", hides.id.toString(), "--visible", "{\"block:minecraft:stone\": false, \"players\": false}");
		core.ok("scene_set_visible", "--scene_id", usual.id.toString(), "--visible", "{\"players\": false}");
		int width = here.width(), height = here.height();
		Picture first = PreviewTest.pictures(PreviewTest.ask(core, hides, "land", width, height, 0)).getFirst(), second = PreviewTest.pictures(PreviewTest.ask(core, usual, "land-next", width, height, 0)).getFirst(), third = PreviewTest.pictures(PreviewTest.ask(core, hides, "land-third", width, height, 0)).getFirst();
		Picture video = HideTest.read(ExportTest.pictures(new ExportTest.Job(context, core, hides.id, ExportTest.settings(width, height, 20, "png_sequence", "")).done()).getFirst());
		first.save(CameraTest.PICTURES.resolve("land-next-preview.png"));
		video.save(CameraTest.PICTURES.resolve("land-next-video.png"));
		say("next: %.3f%% of the preview, %.3f%% of one after another scene and %.3f%% of the video differ from this game; the scene between, with all blocks, is %.3f%% apart", 100 * here.difference(first), 100 * here.difference(third), 100 * here.difference(video), 100 * plain.difference(second));
		check(here.difference(first) < 0.001 && here.difference(third) < 0.001 && here.difference(video) < 0.001, "they do not look the same");
		check(plain.difference(second) < 0.001, "the next scene hides something");
	}

	/**
	 * From inside of a closed room the game finds no land outside. If the walls are hidden, the search for land has to begin anew, and once more when they are back, though the camera stands still and nothing of the recording
	 * changes. It finds then what it finds where the room was really taken away.
	 */
	private void room(ClientGameTestContext context, RealCore core) {
		// Sodium searches in its own way, and the game's list stays empty.
		if (net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("sodium")) return;
		long[] ticks = new long[2];
		Story story = ReplayTest.record(context, core, "room", world -> {
			var server = world.getServer();
			for (String one : List.of("kill @e[type=!minecraft:player]", "time set 6000", "gamerule random_tick_speed 0", "tp @p 88 -60 88 0 0")) server.runCommand(one);
			context.waitTicks(60);
			// Three pieces of land wide, with the walls at their outer edges: the game goes on in all directions from the piece where the camera is, whatever stands in it.
			List<String> walls = List.of("64 -60 64 111 -17 64", "64 -60 111 111 -17 111", "64 -60 64 64 -17 111", "111 -60 64 111 -17 111", "64 -17 64 111 -17 111");
			for (String one : walls) server.runCommand("fill " + one + " minecraft:stone");
			context.waitTicks(60);
			ticks[0] = context.computeOnClient(_ -> (long) RecordWatch.truths.size() - 1);
			for (String one : walls) server.runCommand("fill " + one + " minecraft:air");
			context.waitTicks(60);
			ticks[1] = context.computeOnClient(_ -> (long) RecordWatch.truths.size() - 1);
		});
		Replay replay = ReplayTest.open(context, story.id());
		Stage stage = new Stage(context, core, story, replay);
		String inside = place(88, -40, 88, 0, 0);
		var closed = found(stage, "room", inside, ticks[0], hiding());
		var open = found(stage, "room-hidden", inside, ticks[0], hiding("stone"));
		var again = found(stage, "room-back", inside, ticks[0], hiding());
		var real = found(stage, "room-gone", inside, ticks[1], hiding());
		ReplayTest.close(context);
		say("room: %d pieces of land are found from inside, %d with its walls hidden, %d when they are back, and %d without the room", closed.size(), open.size(), again.size(), real.size());
		check(real.size() > closed.size(), "one sees out of the room");
		check(open.equals(real), "with hidden walls the search finds something else than without them");
		check(again.equals(closed), "what was found through hidden walls is still there");
	}

	/** The pieces of land that the game draws for a finished picture. Of those without anything to draw it lists some and others not. */
	private static java.util.Set<Long> found(Stage stage, String name, String place, long tick, Shows shows) {
		stage.picture(name, place, tick, shows);
		return stage.context.computeOnClient(game -> {
			java.util.Set<Long> all = new java.util.HashSet<>();
			for (var one : game.levelRenderer.visibleSections()) if (one.getSectionMesh().hasRenderableLayers()) all.add(one.getSectionNode());
			return all;
		});
	}

	/** Real land, with hills, woods and caves: how long it takes until all of it is built anew, and that all of it comes back. */
	private void wide(ClientGameTestContext context, RealCore core, int distance) {
		int before = context.computeOnClient(game -> game.options.renderDistance().get());
		context.runOnClient(game -> game.options.renderDistance().set(distance));
		UUID id;
		try (var world = context.worldBuilder().setUseConsistentSettings(false).adjustSettings(settings -> settings.setSeed("teseract")).create()) {
			GameCore.untilAllLand(context, world);
			context.waitTicks(40);
			context.getInput().pressKey(RecordKeys.START);
			id = context.computeOnClient(_ -> Recording.id());
			context.waitTicks(40);
			context.getInput().pressKey(RecordKeys.START);
		}
		GameCore.until(context, "the recording is saved", () -> core.ok("recording_info", "--recording_id", id.toString()).get("state").getAsString().equals("finished"));
		Replay replay = ReplayTest.open(context, id);
		WatchTest.moment(context, replay, 1);
		Viewer.Camera camera = context.computeOnClient(game -> {
			var at = replay.viewer().players().getFirst().place();
			return new Viewer.Camera(at.x, game.level.getHeight(Heightmap.Types.WORLD_SURFACE, (int) Math.floor(at.x), (int) Math.floor(at.z)) + 25, at.z, 30, 25, 0, 70);
		});
		List<String> wrong = new ArrayList<>();
		Picture first = WatchTest.picture(context, replay, 1, viewer -> {
			viewer.look(camera);
			viewer.show(hiding());
		}, "land-wide");
		Map<String, Shows> all = new java.util.LinkedHashMap<>();
		all.put("nothing-new", hiding());
		all.put("trees", hiding("oak_leaves", "oak_log", "birch_leaves", "birch_log", "spruce_leaves", "spruce_log", "dark_oak_leaves", "dark_oak_log", "cherry_leaves", "cherry_log"));
		all.put("ground", hiding("stone", "dirt", "grass_block", "deepslate", "sand", "gravel", "water", "granite", "diorite", "andesite", "tuff"));
		all.put("everything", hiding(Map.of("blocks", false)));
		all.forEach((name, shows) -> {
			double[] took = new double[2];
			for (int i = 0; i < 2; i++) {
				Shows wanted = i == 0 ? shows : hiding();
				long since = System.nanoTime();
				Picture picture = WatchTest.picture(context, replay, 1, viewer -> {
					viewer.look(camera);
					viewer.show(wanted);
				}, "land-wide-" + (i == 0 ? name : name + "-back"));
				took[i] = (System.nanoTime() - since) / 1e9;
				if (i == 1 && picture.difference(first) > 0.0005) wrong.add(name + ": " + picture.difference(first));
			}
			boolean whole = context.computeOnClient(_ -> replay.isWhole());
			say("wide: %d chunks far, %s: hidden after %.2f s, back after %.2f s, whole: %s", distance, name, took[0], took[1], whole);
			if (!whole) wrong.add(name + " is not whole");
		});
		ReplayTest.close(context);
		context.runOnClient(game -> game.options.renderDistance().set(before));
		check(wrong.isEmpty(), "not all has come back: " + wrong);
	}

	/** Another mod builds the land in its own way. The hidden game says so and draws all blocks, not some of them. */
	private void clash(ClientGameTestContext context, RealCore core, Story story) {
		context.runOnClient(game -> game.options.save());
		WatchTest.tellHow(context, "-Dmisfit=builder");
		TestScene plain = scene(core, story, THINGS, full), wishes = scene(core, story, THINGS, full);
		core.ok("scene_set_visible", "--scene_id", wishes.id.toString(), "--visible", "{\"block:minecraft:chest\": false, \"beacon_beams\": false}");
		JsonObject usual = PreviewTest.ask(core, plain, "land-clash-plain", 320, 180, 0), told = PreviewTest.ask(core, wishes, "land-clash", 320, 180, 0);
		double apart = PreviewTest.pictures(usual).getFirst().difference(PreviewTest.pictures(told).getFirst());
		String note = told.has("note") ? told.get("note").getAsString() : "";
		say("clash: beside a mod in its way %.3f%% of the picture differ from one without wishes, and the note is: %s", 100 * apart, note);
		check(!usual.has("note"), usual.toString());
		check(note.contains("minecraft:chest") && note.split("\\.")[0].split(", ").length == 2, "not all is said: " + note);
		check(apart < 0.001, "a part of the wishes is drawn");
		WatchTest.tellHow(context);
	}
}
