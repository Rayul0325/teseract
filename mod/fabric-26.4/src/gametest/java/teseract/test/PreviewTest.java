package teseract.test;

import static teseract.test.TestScene.key;
import static teseract.test.TestScene.moments;
import static teseract.test.TestScene.place;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.IntStream;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import teseract.camera.ScenePlayer;
import teseract.core.LaunchCheck;
import teseract.link.Facts;
import teseract.preview.Thumbnails;
import teseract.replay.Replay;
import teseract.replay.ReplayCheck.Picture;
import teseract.test.ReplayTest.Story;

/** Preview pictures from the command line to the file, drawn by a hidden game that the real core starts, held against the picture of this game. */
public final class PreviewTest implements FabricClientGameTest {
	private static final Logger LOG = LoggerFactory.getLogger("teseract-test");
	private static final Path PICTURES = CameraTest.PICTURES;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (Only.leavesOut(PreviewTest.class) || !RealCore.isThere()) return;
		part("same", () -> looksTheSame(context));
		part("nether", () -> looksTheSameElsewhere(context));
		part("inside", () -> looksTheSameInside(context));
		part("wishes", () -> givesWhatIsWanted(context));
		part("told", () -> tellsWhatItCannotShow(context));
		part("gaps", () -> saysWhatIsMissing(context));
		part("strict", () -> refusesAndStops(context));
		// Takes two minutes, so only when it is asked for by name.
		if (System.getProperty("teseract.test.only", "").contains("PreviewTest.limit")) givesUp(context);
	}

	private static void part(String name, Runnable test) {
		if (!Only.leavesOut(PreviewTest.class, name)) test.run();
	}

	private static void check(boolean fine, String what) {
		if (!fine) throw new AssertionError(what);
	}

	static void say(String text, Object... with) {
		LOG.info("RESULT {} preview {}", ReplayTest.GRAPHICS, String.format(Locale.ROOT, text, with));
	}

	/** Tells the core how this game was started, with the settings it has now. */
	static void prepare(ClientGameTestContext context) {
		context.runOnClient(game -> game.options.save());
		WatchTest.tellHow(context);
	}

	static JsonObject ask(RealCore core, TestScene scene, String name, int width, int height, double... times) {
		List<String> args = new ArrayList<>(List.of("--scene_id", scene.id.toString(), "--t", moments(times), "--out", PICTURES.resolve(name + "-" + System.nanoTime()).toString()));
		if (width > 0) args.addAll(List.of("--width", Integer.toString(width), "--height", Integer.toString(height)));
		return core.tool("preview_frames", args.toArray(String[]::new));
	}

	static List<Picture> pictures(JsonObject answer) {
		check(answer.has("items"), answer.toString());
		List<Picture> all = new ArrayList<>();
		for (var one : answer.getAsJsonArray("items")) {
			BufferedImage image = CameraTest.read(Path.of(one.getAsJsonObject().get("path").getAsString()));
			all.add(new Picture(image.getWidth(), image.getHeight(), image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth())));
		}
		return all;
	}

	// ---- the same moment, the same picture

	static UUID recorder(Story story) {
		return story.truths().firstEntry().getValue().creatures().entrySet().stream().filter(one -> one.getValue().kind().equals("player")).findFirst().orElseThrow().getKey();
	}

	private static void looksTheSame(ClientGameTestContext context) {
		try (RealCore core = new RealCore(context, "")) {
			Story story = ReplayTest.life(context, core);
			TestScene scene = new TestScene(core::ok, story.id());
			scene.track("track_entity", "{\"target_uuid\": \"" + recorder(story) + "\", \"anchor\": \"head\", \"follow_rotation\": true}", List.of(key(0, "{\"offset\": [2, 2, -5]}", "linear"), key(30, "{\"offset\": [-3, 3, -8]}", "linear")));
			scene.track("roll", null, List.of(key(0, "0", "linear"), key(30, "20", "linear")));
			scene.track("time_of_day", null, List.of(key(0, "3000", "linear"), key(30, "14500", "linear")));
			same(context, core, story, scene, "life", 0.3, 21.3, 2.525, 11.7, 16.5, 28);
		}
	}

	/** A room of our own in the nether, closed on all sides, so that nothing of the land there is seen. Its ticks: before the way there, and twice inside. */
	private static Story room(ClientGameTestContext context, RealCore core, long[] ticks) {
		return ReplayTest.record(context, core, "nether", world -> {
			var server = world.getServer();
			context.waitTicks(20);
			ticks[0] = tick(context) - 5;
			server.runCommand("difficulty peaceful");
			server.runCommand("execute in minecraft:the_nether run forceload add -20 -20 19 19");
			waitFor(context, server, "the land in the nether", game -> {
				var nether = game.getLevel(Level.NETHER);
				return IntStream.rangeClosed(-2, 1).allMatch(x -> IntStream.rangeClosed(-2, 1).allMatch(z -> nether.isLoaded(new BlockPos(x * 16 + 8, 100, z * 16 + 8))));
			});
			for (String command : List.of("fill -20 96 -20 19 112 19 minecraft:nether_bricks hollow", "fill -20 101 19 19 102 19 minecraft:glowstone", "fill -20 101 -20 19 102 -20 minecraft:glowstone", "fill 6 97 6 7 104 7 minecraft:gold_block",
					"fill -12 97 4 -11 103 5 minecraft:diamond_block", "fill 3 97 -12 9 98 -9 minecraft:crimson_planks", "fill -15 97 -15 -13 107 -13 minecraft:quartz_block")) server.runCommand("execute in minecraft:the_nether run " + command);
			waitFor(context, server, "the room", game -> game.getLevel(Level.NETHER).getBlockState(new BlockPos(-14, 107, -14)).is(Blocks.QUARTZ_BLOCK) && game.getLevel(Level.NETHER).getBlockState(new BlockPos(6, 104, 6)).is(Blocks.GOLD_BLOCK));
			server.runCommand("execute in minecraft:the_nether run tp @p 0 97 0");
			GameCore.until(context, "the player is there", () -> context.computeOnClient(game -> game.level != null && game.level.dimension() == Level.NETHER && game.level.getBlockState(new BlockPos(6, 104, 6)).is(Blocks.GOLD_BLOCK)));
			context.waitTicks(40);
			ticks[1] = tick(context);
			context.waitTicks(40);
			ticks[2] = tick(context);
			server.runCommand("execute in minecraft:overworld run tp @p 20 -60 20");
			context.waitTicks(40);
		});
	}

	private static long tick(ClientGameTestContext context) {
		return context.computeOnClient(_ -> (long) RecordWatch.truths.size() - 1);
	}

	static void waitFor(ClientGameTestContext context, TestServerContext server, String what, Predicate<MinecraftServer> there) {
		GameCore.until(context, what, () -> server.computeOnServer(there::test));
	}

	/** Another dimension has another sky, another light and no clock. */
	private static void looksTheSameElsewhere(ClientGameTestContext context) {
		try (RealCore core = new RealCore(context, "")) {
			long[] ticks = new long[3];
			Story story = room(context, core, ticks);
			double before = ticks[0] / 20.0, one = ticks[1] / 20.0, two = ticks[2] / 20.0;
			TestScene scene = new TestScene(core::ok, story.id());
			scene.track("camera", null, List.of(key(0, place(3, -56, -6, 20, 20), "hold"), key(before + 0.1, place(-9, 104, -9, -40, 15), "hold"), key((one + two) / 2, place(15, 107, 14, 140, 25), "hold")));
			// Seen from a room of many colors, not from inside of something.
			for (Picture each : same(context, core, story, scene, "nether", 0.1, one, before, two)) check(each.colors() > 200, "only " + each.colors() + " colors");
		}
	}

	/** In water, at its surface, in lava, in snow, in fire and in stone, while the world stands still. Nothing of where the camera was before is left. */
	private static void looksTheSameInside(ClientGameTestContext context) {
		try (RealCore core = new RealCore(context, "")) {
			Story story = ReplayTest.record(context, core, "inside", world -> {
				for (String command : List.of("fill 20 -60 0 28 -54 8 minecraft:glass hollow", "fill 21 -59 1 27 -56 7 minecraft:water", "fill 30 -60 0 34 -56 4 minecraft:lava", "fill 36 -60 0 38 -58 2 minecraft:powder_snow", "setblock 40 -61 1 minecraft:netherrack", "setblock 40 -60 1 minecraft:fire",
						"fill 42 -60 0 44 -57 3 minecraft:stone")) world.getServer().runCommand(command);
				context.waitTicks(30);
			});
			TestScene scene = new TestScene(core::ok, story.id());
			scene.track("speed", null, List.of(key(0, "1", "hold"), key(1, "0", "hold")));
			double[][] places = {{24.5, -57.5, 4.5}, {24.5, -50, -6}, {24.5, -56.1, 4.5}, {32.5, -58, 2.5}, {37.5, -58.5, 1.5}, {40.5, -59.5, 1.5}, {43.5, -58.5, 1.5}, {24.5, -55.6, 4.5}};
			scene.track("camera", null, IntStream.range(0, places.length).mapToObj(i -> key(2 + i, place(places[i][0], places[i][1], places[i][2], 20 + 40 * i, 10), "hold")).toList());
			// In stone nothing but the sky is to be seen, and in lava and snow only their color.
			same(context, core, story, scene, "inside", 0.05, 2.5, 3.5, 4.5, 5.5, 6.5, 7.5, 8.5, 9.5);
		}
	}

	/** Draws each moment here, here again after others, in a hidden game, and there again. {@code apart}: so much of the picture changes at least from one moment to the next. */
	static List<Picture> same(ClientGameTestContext context, RealCore core, Story story, TestScene scene, String name, double apart, double... times) {
		prepare(context);
		Replay replay = ReplayTest.open(context, story.id());
		ScenePlayer player = context.computeOnClient(_ -> new ScenePlayer(replay, Facts.CameraSource.scene(scene.id)));
		List<Picture> here = new ArrayList<>(), again = new ArrayList<>();
		for (double time : times) here.add(CameraTest.picture(context, replay, player, time));
		for (int i = 0; i < times.length; i++) {
			CameraTest.picture(context, replay, player, times[(i + 2) % times.length]);
			again.add(CameraTest.picture(context, replay, player, times[i]));
		}
		long since = System.nanoTime();
		int width = here.getFirst().width(), height = here.getFirst().height();
		List<Picture> there = pictures(ask(core, scene, name, width, height, times));
		double first = (System.nanoTime() - since) / 1e9;
		List<Picture> thereAgain = pictures(ask(core, scene, name, width, height, IntStream.range(0, times.length).mapToDouble(i -> times[times.length - 1 - i]).toArray())).reversed();
		double worst = 0;
		for (int i = 0; i < times.length; i++) {
			here.get(i).save(PICTURES.resolve(name + "-" + i + "-here.png"));
			there.get(i).save(PICTURES.resolve(name + "-" + i + "-hidden.png"));
			double a = here.get(i).difference(again.get(i)), b = here.get(i).difference(there.get(i)), c = there.get(i).difference(thereAgain.get(i)), other = here.get(i).difference(here.get((i + 1) % times.length));
			say("%s: at %.3f s %.3f%% of the pixels differ when this game draws it again, %.3f%% in a hidden game, %.3f%% when that one draws it again; %.0f%% from another moment, %d colors", name, times[i], 100 * a, 100 * b, 100 * c, 100 * other, here.get(i).colors());
			worst = Math.max(worst, Math.max(a, Math.max(b, c)));
			check(other > apart, "that is not a picture of this moment");
		}
		say("%s: the first pictures came after %.1f s, with the start of the hidden game", name, first);
		check(worst < LIKE, "the same moment looks different: " + worst);
		context.runOnClient(_ -> player.close());
		ReplayTest.close(context);
		return here;
	}

	/** The part of the pixels that may differ by more than 6 of 255: bits of smoke and splashes, which depend on where the camera was before. */
	static final double LIKE = 0.01;

	/** A scene hides a kind of block that no game has. The picture and the video come all the same, and a word about it with them. A scene without such a wish hears nothing. */
	private static void tellsWhatItCannotShow(ClientGameTestContext context) {
		try (RealCore core = new RealCore(context, "")) {
			Story story = ReplayTest.life(context, core);
			prepare(context);
			TestScene plain = new TestScene(core::ok, story.id()), wishes = new TestScene(core::ok, story.id());
			for (TestScene one : List.of(plain, wishes)) {
				one.track("camera", null, List.of(key(0, place(3, -56, -6, 20, 20), "hold"), key(0.5, place(3, -56, -6, 20, 20), "hold")));
				core.ok("scene_set_export_settings", "--scene_id", one.id.toString(), "--settings", "{\"width\": 64, \"height\": 36, \"fps\": 10, \"format\": \"png_sequence\", \"audio\": false}");
			}
			core.ok("scene_set_visible", "--scene_id", wishes.id.toString(), "--visible", "{\"block:minecraft:grss\": false}");
			JsonObject usual = ask(core, plain, "told-plain", 0, 0, 0.2), told = ask(core, wishes, "told", 0, 0, 0.2);
			check(!usual.has("note"), usual.toString());
			check(told.has("note") && told.get("note").getAsString().contains("minecraft:grss"), told.toString());
			double apart = pictures(usual).getFirst().difference(pictures(told).getFirst());
			for (TestScene one : List.of(plain, wishes)) {
				String job = core.ok("export_start", "--scene_ids", one.id.toString()).getAsJsonArray("items").get(0).getAsJsonObject().get("job_id").getAsString();
				JsonObject[] last = {new JsonObject()};
				GameCore.until(context, "the video", () -> {
					last[0] = core.tool("export_status", "--job_id", job);
					return List.of("done", "failed").contains(last[0].get("state").getAsString());
				});
				check(last[0].get("state").getAsString().equals("done"), last[0].toString());
				boolean said = last[0].has("note") && last[0].get("note").getAsString().contains("minecraft:grss");
				check(said == (one == wishes) && (one == wishes || !last[0].has("note")), last[0].toString());
			}
			say("told: a name that no game has is mentioned with the picture and with the video; %.3f%% of the picture differ", 100 * apart);
			check(apart < LIKE, "a wish that cannot be done changes the picture");
		}
	}

	// ---- what one may want

	private static void givesWhatIsWanted(ClientGameTestContext context) {
		try (RealCore core = new RealCore(context, "")) {
			Story story = ReplayTest.life(context, core);
			prepare(context);
			// While the user is somewhere else.
			TestScene eyes = new TestScene(core::ok, story.id());
			List<Picture> plain = pictures(ask(core, eyes, "eyes", 0, 0, 5, 14));
			check(plain.size() == 2 && plain.getFirst().width() == 640 && plain.getFirst().height() == 360, "the usual size");
			Picture body = plain.getFirst();
			check(body.colors() > 100, "the camera looks at the inside of a head");
			core.ok("scene_set_export_settings", "--scene_id", eyes.id.toString(), "--settings", "{\"show_hud\": true, \"show_hand\": true}");
			Picture screen = pictures(ask(core, eyes, "screen", 0, 0, 5)).getFirst();
			body.save(PICTURES.resolve("eyes-bare.png"));
			screen.save(PICTURES.resolve("eyes-screen.png"));
				double hand = part(body, screen, 0.7, 0.55, 1, 0.85), corner = part(body, screen, 0.35, 0.05, 0.65, 0.45), below = part(body, screen, 0.3, 0.88, 0.7, 1);
			say("wishes: with the screen and the hands of the recorded player %.0f%% of the lower edge, %.0f%% of the place of the hand and %.2f%% of the middle are different", 100 * below, 100 * hand, 100 * corner);
			check(below > 0.3 && hand > 0.05 && corner < 0.03, "the hotbar or the hand is not there, or more than that changed");
			core.ok("scene_set_export_settings", "--scene_id", eyes.id.toString(), "--settings", "{\"show_hand\": false}");
			Picture handless = pictures(ask(core, eyes, "handless", 0, 0, 5)).getFirst();
			handless.save(PICTURES.resolve("eyes-handless.png"));
			check(part(body, handless, 0.7, 0.55, 1, 0.85) < 0.01 && part(screen, handless, 0.3, 0.88, 0.7, 1) < 0.02, "the hand is there, or the hotbar is not");
			// The user sees what the AI saw.
			GameCore.until(context, "the small picture is here", () -> context.computeOnClient(_ -> Thumbnails.of(eyes.id) != null));
			var small = context.computeOnClient(_ -> Thumbnails.of(eyes.id));
			check("claude-code".equals(small.by().aiName()) && small.png().length > 1000 && small.at() != null, small.toString());
			var loaded = context.computeOnClient(_ -> Thumbnails.load(story.id()));
			GameCore.until(context, "the small pictures of the recording", loaded::isDone);
			check(loaded.join() == 1, loaded.join() + " small pictures");
			// Odd sizes, a large one and tiny ones.
			for (int[] size : new int[][] {{333, 777}, {4096, 2160}, {1, 1}, {31, 17}}) {
				Picture picture = pictures(ask(core, eyes, "size", size[0], size[1], 5)).getFirst();
				check(picture.width() == size[0] && picture.height() == size[1], size[0] + "x" + size[1] + " became " + picture.width() + "x" + picture.height());
			}
			dives(core, story);
			together(context, core, story);
			check(ask(core, eyes, "wrong", 5000, 10, 5).get("error").getAsString().equals("invalid_argument"), "too large");
			check(core.tool("preview_frames", "--scene_id", UUID.randomUUID().toString(), "--t", "0").get("error").getAsString().equals("not_found"), "no such scene");
			String status = core.ok("status").toString();
			check(!context.computeOnClient(game -> game.level != null) && status.contains("\"worker\""), "this game was not asked for anything: " + status);
			say("wishes: sizes from 1x1 to 4096x2160, the small picture for the editor, two wishes at the same time, and wrong ones");
		}
	}

	/** Which part of the pixels in this part of the picture differs. */
	static double part(Picture a, Picture b, double left, double top, double right, double bottom) {
		int count = 0, all = 0;
		for (int y = (int) (top * a.height()); y < bottom * a.height(); y++) {
			for (int x = (int) (left * a.width()); x < right * a.width(); x++) {
				int p = a.pixels()[y * a.width() + x], q = b.pixels()[y * a.width() + x];
				all++;
				if (Math.abs((p >> 16 & 255) - (q >> 16 & 255)) + Math.abs((p >> 8 & 255) - (q >> 8 & 255)) + Math.abs((p & 255) - (q & 255)) > 20) count++;
			}
		}
		return (double) count / all;
	}

	/** Night and day, straight away and for the same moment of the recording. */
	private static void dives(RealCore core, Story story) {
		TestScene scene = new TestScene(core::ok, story.id());
		var at = story.truths().firstEntry().getValue().creatures().get(recorder(story));
		scene.track("camera", null, List.of(key(0, place(at.x(), at.y() + 4, at.z() - 8, 0, 10), "hold")));
		scene.track("speed", null, List.of(key(0, "0", "hold")));
		scene.track("time_of_day", null, List.of(key(0, "6000", "hold"), key(1, "18000", "hold"), key(2, "12500", "hold")));
		List<Picture> all = pictures(ask(core, scene, "late", 640, 360, 0.5, 1.5, 2.5, 0.7));
		double noon = light(all.get(0)), night = light(all.get(1)), evening = light(all.get(2));
		say("wishes: the same moment of the recording at noon, at midnight and in the evening: brightness %.0f, %.0f, %.0f", noon, night, evening);
		check(noon > 100 && night < 50 && evening > night && evening < noon && all.get(0).difference(all.get(3)) < 0.001, "the time of day");
		all.get(1).save(PICTURES.resolve("late-night.png"));
		all.get(2).save(PICTURES.resolve("late-evening.png"));
	}

	private static double light(Picture of) {
		return java.util.Arrays.stream(of.pixels()).mapToDouble(pixel -> ((pixel >> 16 & 255) + (pixel >> 8 & 255) + (pixel & 255)) / 3.0).average().orElseThrow();
	}

	/** Two AIs at the same moment, about different scenes. */
	private static void together(ClientGameTestContext context, RealCore core, Story story) {
		TestScene one = new TestScene(core::ok, story.id()), two = new TestScene(core::ok, story.id());
		one.track("time_of_day", null, List.of(key(0, "6000", "hold")));
		two.track("time_of_day", null, List.of(key(0, "18000", "hold")));
		List<Process> both = List.of(core.begin("preview_frames", "--scene_id", one.id.toString(), "--t", "1,2,3,4,5,6,7,8", "--out", PICTURES.resolve("together-1-" + System.nanoTime()).toString()),
				core.begin("preview_frames", "--scene_id", two.id.toString(), "--t", "8,7,6,5,4,3,2,1", "--out", PICTURES.resolve("together-2-" + System.nanoTime()).toString()));
		GameCore.until(context, "both are done", () -> both.stream().noneMatch(Process::isAlive));
		List<Picture> day = pictures(core.answer(both.get(0))), night = pictures(core.answer(both.get(1)));
		// Moment by moment, because an animal may stand before the camera.
		check(day.size() == 8 && night.size() == 8 && IntStream.range(0, 8).allMatch(i -> light(day.get(i)) > 1.5 * light(night.get(7 - i))), "the pictures of two wishes are mixed up");
	}

	// ---- what is missing

	private static String note(JsonObject answer) {
		return answer.has("note") ? answer.get("note").getAsString() : "";
	}

	/** Land that had not come when it was recorded, seen by some cameras and not by others, in pictures and in a video; a flight; and a picture that the game gives up. */
	private static void saysWhatIsMissing(ClientGameTestContext context) {
		try (RealCore core = new RealCore(context, Film.setting())) {
			UUID late;
			Slow.land = true;
			try (var world = context.worldBuilder().create()) {
				GameCore.until(context, "some of the land", () -> context.computeOnClient(game -> game.level.getChunkSource().getLoadedChunksCount() >= 60));
				context.getInput().pressKey(teseract.record.RecordKeys.START);
				late = context.computeOnClient(_ -> teseract.record.Recording.id());
				GameCore.untilAllLand(context, world);
				context.waitTicks(40);
				context.getInput().pressKey(teseract.record.RecordKeys.START);
			} finally {
				Slow.land = false;
			}
			saved(context, core, late);
			prepare(context);
			var at = core.ok("summary_at", "--recording_id", late.toString(), "--tick", "0").getAsJsonObject("recorder").getAsJsonArray("eye_pos");
			double x = at.get(0).getAsDouble(), z = at.get(2).getAsDouble();
			TestScene scene = new TestScene(core::ok, late), sky = new TestScene(core::ok, late), near = new TestScene(core::ok, late);
			scene.track("camera", null, List.of(key(0, place(x + 100, 0, z, 90, 30), "hold"), key(2, place(x + 100, 0, z, 90, 30), "hold")));
			sky.track("camera", null, List.of(key(0, place(x + 100, 0, z, 90, -60), "hold")));
			near.track("camera", null, List.of(key(0, place(x, -50, z, 90, 80), "hold")));
			JsonObject answer = ask(core, scene, "gaps", 0, 0, 0, 0.1, 9);
			String note = note(answer);
			say("gaps: from outside of land that came late: %s", note);
			var tick = java.util.regex.Pattern.compile("(?:tick (\\d+)|(\\d+)틱)\\)").matcher(note);
			check(note.contains("0, 0.1") && tick.find(), "nobody says that the land came later: " + answer);
			long from = Long.parseLong(tick.group(1) == null ? tick.group(2) : tick.group(1));
			check(from > 2 && from < 200, "from tick " + from);
			check(!answer.getAsJsonArray("items").get(0).getAsJsonObject().has("incomplete"), "the picture is as the recording");
			String then = note(ask(core, scene, "gaps", 0, 0, from / 20.0)), before = note(ask(core, scene, "gaps", 0, 0, (from - 1) / 20.0)), up = note(ask(core, sky, "gaps", 0, 0, 0)), down = note(ask(core, near, "gaps", 0, 0, 0));
			say("gaps: one tick before that: \"%s\"; from then on: \"%s\"; at the sky: \"%s\"; at the ground below: \"%s\"", before, then, up, down);
			check(then.isEmpty() && up.isEmpty() && down.isEmpty(), "a word too many");
			var job = new ExportTest.Job(context, core, scene.id, ExportTest.settings(320, 180, 20, "png_sequence", ""));
			job.done();
			String video = note(job.last);
			say("gaps: the video: %s", video);
			check(video.contains("0:00") && video.contains("start_tick"), "the video says nothing: " + job.last);
			core.ok("scene_set_range", "--scene_id", scene.id.toString(), "--start_tick", Long.toString(from));
			job = new ExportTest.Job(context, core, scene.id, ExportTest.settings(320, 180, 20, "png_sequence", ""));
			job.done();
			check(!job.last.has("note") || job.last.get("note").isJsonNull(), "what helps does not help: " + job.last);

			// A flight as fast as one can, while the server is slow: the land before the player is always a little late.
			Slow.land = true;
			UUID flight;
			try (var world = context.worldBuilder().create()) {
				GameCore.untilAllLand(context, world);
				world.getServer().runCommand("tp @p ~ -40 ~ 0 10");
				context.waitTicks(10);
				context.runOnClient(game -> game.player.getAbilities().flying = true);
				context.getInput().pressKey(teseract.record.RecordKeys.START);
				flight = context.computeOnClient(_ -> teseract.record.Recording.id());
				context.getInput().holdKey(options -> options.keyUp);
				context.getInput().holdKey(options -> options.keySprint);
				context.waitTicks(200);
				context.getInput().releaseKey(options -> options.keySprint);
				context.getInput().releaseKey(options -> options.keyUp);
				context.getInput().pressKey(teseract.record.RecordKeys.START);
			} finally {
				Slow.land = false;
			}
			saved(context, core, flight);
			TestScene eyes = new TestScene(core::ok, flight);
			JsonObject flown = ask(core, eyes, "gaps-flight", 0, 0, 1, 2, 3, 4, 5, 6, 7, 8, 9);
			say("gaps: nine moments of a quick flight, from the player's eyes: \"%s\"", note(flown));
			check(note(flown).isEmpty(), "it speaks up in every flight: " + note(flown));

			if (net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("sodium")) {
				say("gaps: NOT CHECKED with Sodium: a picture that the game gives up. An error within its search ends the game");
				return;
			}
			// The search for land fails, so the hidden game gives up after its half minute, once for each picture.
			long since = System.nanoTime();
			JsonObject given;
			try {
				List<Path> signs = new ArrayList<>();
				try (var all = Files.list(core.data.resolve("workers"))) {
					for (Path one : all.filter(Files::isDirectory).toList()) signs.add(Files.writeString(one.resolve(FrameWatch.SEARCH_FAILS), ""));
				}
				given = ask(core, eyes, "gaps-given-up", 0, 0, 9.5);
				for (Path one : signs) Files.delete(one);
			} catch (IOException e) {
				throw new AssertionError(e);
			}
			double seconds = (System.nanoTime() - since) / 1e9;
			say("gaps: a picture without its land after %.0f s: %s", seconds, note(given));
			check(given.has("items") && given.getAsJsonArray("items").get(0).getAsJsonObject().has("incomplete") && note(given).contains("9.5"), "nobody says that the picture is not complete: " + given);
			check(seconds < 45, "it waits more than once");
			check(!ask(core, eyes, "gaps-again", 0, 0, 9.5).toString().contains("incomplete"), "the next one is complete");
		} finally {
			Slow.land = false;
		}
	}

	static void saved(ClientGameTestContext context, RealCore core, UUID id) {
		GameCore.until(context, "the recording is saved", () -> core.ok("recording_info", "--recording_id", id.toString()).get("state").getAsString().equals("finished"));
	}

	// ---- what cannot be done

	private static String body(double... ticks) {
		ByteBuffer cameras = ByteBuffer.allocate(72 * ticks.length).order(ByteOrder.LITTLE_ENDIAN);
		for (double tick : ticks) for (double number : new double[] {0, 64, 0, 0, 0, 0, 70, tick, 6000}) cameras.putDouble(number);
		return HexFormat.of().formatHex(cameras.array());
	}

	private static String request(int count) {
		return "{\"type\": \"preview_request\", \"recording_id\": \"" + new UUID(1, 2) + "\", \"count\": " + count + ", \"width\": 64, \"height\": 36, \"show_hud\": false, \"show_hand\": false, \"show_nametags\": false}";
	}

	/** A hidden game beside a pretend core that is not nice to it. */
	private static void refusesAndStops(ClientGameTestContext context) {
		Path data = StandInCore.folder().resolveSibling("strict");
		String script = "{\"rules\": [{\"on\": \"replay_open\", \"where\": {}, \"times\": 1, \"do\": [{\"wait_ms\": 4000}, {\"reply_error\": {\"error\": \"internal\", \"message\": \"late\", \"hint\": \"\"}}]}]}";
		JsonObject profile = context.computeOnClient(_ -> TestScene.json(new com.google.gson.Gson().toJson(teseract.test.PreviewTest.told(LaunchCheck.ofThisGame(ReplayTest.GRAPHICS)))));
		try (StandInCore core = new StandInCore(data, "strict", script).start()) {
			GameCore.until(context, "the pretend core", () -> !core.heard().isEmpty());
			try (WorkerProcess worker = new WorkerProcess(profile, WorkerTest.development(), data, data.resolve("workers").resolve("1"), List.of())) {
				GameCore.until(context, "the hidden game is ready", () -> core.heard("worker_state").stream().anyMatch(one -> one.head().get("state").getAsString().equals("ready")) || !worker.process.isAlive());
				check(worker.process.isAlive(), worker.end());
				check(ask(context, core, request(2), body(5)).getAsJsonObject("error").get("error").getAsString().equals("invalid_argument"), "one camera for two pictures");
				// The recording takes its time. Both wishes for it are called off before it comes, and the next one hears that there is no such recording.
				long before = answers(core);
				core.act("{\"ask\": {\"head\": " + request(1) + ", \"body\": \"" + body(5) + "\"}}");
				GameCore.until(context, "it wants to open the recording", () -> !core.heard("replay_open").isEmpty());
				core.act("{\"ask\": {\"head\": " + request(1) + ", \"body\": \"" + body(6) + "\"}}");
				context.waitTicks(10);
				check(answers(core) == before, "an answer too early");
				for (int id = 1; id < 20; id++) core.send("{\"type\": \"cancel\", \"request\": " + id + "}");
				GameCore.until(context, "both are answered", () -> answers(core) == before + 2);
				List<String> said = core.heard().stream().filter(one -> one.what().equals("answer")).map(one -> one.head().toString()).toList();
				check(said.getLast().contains("internal"), said.toString());
				String after = ask(context, core, request(1), body(7)).toString();
				check(after.contains("not_found"), after);
				GameCore.until(context, "it rests again", () -> core.heard("worker_state").getLast().head().get("state").getAsString().equals("ready"));
				say("strict: wrong wishes are refused, those that are called off stop, and the next one gets its turn");
			}
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	/** A core that never says what is in the recording. */
	private static void givesUp(ClientGameTestContext context) {
		Path data = StandInCore.folder().resolveSibling("strict");
		JsonObject profile = context.computeOnClient(_ -> TestScene.json(new com.google.gson.Gson().toJson(told(LaunchCheck.ofThisGame(ReplayTest.GRAPHICS)))));
		try (StandInCore core = new StandInCore(data, "limit", "{\"rules\": [{\"on\": \"replay_open\", \"do\": [{\"wait_ms\": 115000}]}]}").start();
				WorkerProcess worker = new WorkerProcess(profile, WorkerTest.development(), data, data.resolve("workers").resolve("1"), List.of())) {
			GameCore.until(context, "the hidden game is ready", () -> core.heard("worker_state").stream().anyMatch(one -> one.head().get("state").getAsString().equals("ready")));
			long since = System.nanoTime();
			core.act("{\"ask\": {\"head\": " + request(1) + ", \"body\": \"" + body(5) + "\"}}");
			while (answers(core) == 0) {
				check(System.nanoTime() - since < 150_000_000_000L && worker.process.isAlive(), "no answer\n" + worker.end());
				context.waitTicks(20);
				StandInCore.sleep(200);
			}
			check(worker.log().contains("was not open after 100 seconds"), worker.end());
			say("limit: %s after %.0f s", core.heard().stream().filter(one -> one.what().equals("answer")).toList().getLast().head(), (System.nanoTime() - since) / 1e9);
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	private static long answers(StandInCore core) {
		return core.count(one -> one.what().equals("answer"));
	}

	private static JsonObject ask(ClientGameTestContext context, StandInCore core, String head, String body) {
		long before = answers(core);
		core.act("{\"ask\": {\"head\": " + head + ", \"body\": \"" + body + "\"}}");
		GameCore.until(context, "the hidden game answers", () -> answers(core) > before);
		return core.heard().stream().filter(one -> one.what().equals("answer")).toList().getLast().head();
	}

	/** As it goes over the wire. */
	private static JsonObject told(teseract.link.ToCore.Launch launch) {
		JsonObject profile = new JsonObject();
		profile.addProperty("java", launch.java());
		profile.addProperty("main_class", launch.mainClass());
		for (var part : java.util.Map.of("jvm_args", launch.jvmArgs().stream().filter(arg -> !arg.startsWith("-Dteseract.")).toList(), "class_path", launch.classPath(), "game_args", launch.gameArgs()).entrySet()) {
			JsonArray all = new JsonArray();
			part.getValue().forEach(all::add);
			profile.add(part.getKey(), all);
		}
		return profile;
	}
}
