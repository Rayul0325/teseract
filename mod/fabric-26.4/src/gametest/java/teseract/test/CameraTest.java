package teseract.test;

import static teseract.test.TestScene.key;
import static teseract.test.TestScene.moments;
import static teseract.test.TestScene.place;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.DoubleStream;
import java.util.stream.IntStream;
import javax.imageio.ImageIO;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.Holder;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.clock.ClockInstance;
import net.minecraft.world.timeline.Timeline;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import teseract.camera.ScenePlayer;
import teseract.core.Corner;
import teseract.link.Facts;
import teseract.replay.Replay;
import teseract.replay.ReplayCheck.Picture;
import teseract.test.ReplayTest.Story;

/** The core's camera on the game, with the real core: the numbers that the game draws with, where bright blocks land in the pictures of this game and of a hidden one, and a scene that plays. */
public final class CameraTest implements FabricClientGameTest {
	private static final Logger LOG = LoggerFactory.getLogger("teseract-test");
	static final Path PICTURES = Path.of(System.getProperty("teseract.test.dir", ".")).resolveSibling("pictures").resolve(ReplayTest.GRAPHICS);

	@Override
	public void runTest(ClientGameTestContext context) {
		if (Only.leavesOut(CameraTest.class) || !RealCore.isThere()) return;
		part("values", () -> values(context));
		part("blocks", () -> blocks(context));
	}

	private static void part(String name, Runnable test) {
		if (!Only.leavesOut(CameraTest.class, name)) test.run();
	}

	private static void check(boolean fine, String what) {
		if (!fine) throw new AssertionError(what);
	}

	static void say(String text, Object... with) {
		LOG.info("RESULT {} camera {}", ReplayTest.GRAPHICS, String.format(Locale.ROOT, text, with));
	}

	// ---- the numbers

	/** Every kind of track, some of them at the same time. */
	private static TestScene everything(RealCore core, Story story) {
		TestScene scene = new TestScene(core::ok, story.id());
		var first = story.truths().firstEntry().getValue();
		UUID target = first.creatures().entrySet().stream().filter(one -> one.getValue().kind().equals("mob")).findFirst().orElseThrow().getKey();
		var there = first.creatures().get(target);
		double x = there.x(), y = there.y(), z = there.z();
		scene.track("camera", null, List.of(key(0, place(x + 6, y + 4, z - 9, 350, 12), "smooth"), key(3, place(x - 8, y + 9, z - 5, 10, 60), "smooth"), key(6, place(x - 4, y + 3, z + 10, 170, -30), "linear"),
				key(14, place(x + 12, y + 12, z + 3, 460, 45), "smooth")));
		scene.track("fov", null, List.of(key(0, "70", "smooth"), key(4, "12.5", "smooth"), key(9, "118", "linear")));
		scene.track("roll", null, List.of(key(1, "170", "linear"), key(5, "-170", "linear"), key(13, "35", "smooth")));
		scene.track("speed", null, List.of(key(0, "1", "smooth"), key(2, "0", "hold"), key(3.5, "0.4", "linear"), key(8, "2", "smooth")));
		scene.track("time_of_day", null, List.of(key(0, "18000", "linear"), key(8, "30000.5", "linear")));
		scene.track("timelapse", null, List.of(key(9, "300", "linear"), key(10, "420", "linear")));
		scene.track("track_entity", "{\"target_uuid\": \"" + target + "\", \"anchor\": \"head\", \"follow_rotation\": true}", List.of(key(6.5, "{\"offset\": [1.5, 1, -4]}", "smooth"), key(8, "{\"offset\": [-1.5, 0.5, -3]}", "smooth")));
		scene.track("orbit", "{\"target_uuid\": \"" + target + "\", \"start_angle\": 40}", List.of(key(10.5, "{\"radius\": 6, \"height\": 2, \"degrees_per_second\": 90}", "linear"), key(12, "{\"radius\": 9, \"height\": 5, \"degrees_per_second\": 300}", "linear")));
		scene.track("camera_shake", "{\"seed\": 7}", List.of(key(2, "{\"intensity\": 3, \"frequency\": 2}", "smooth"), key(13, "{\"intensity\": 6, \"frequency\": 5}", "smooth")));
		return scene;
	}

	/** Farthest off so far: place in blocks, the way a point goes into the picture, the moment in ticks, time of day in ticks, the ears. */
	private static final double[] worst = new double[5];

	/** The last picture against the core. {@code aspect} is that of the camera. */
	private static void compare(DrawnWith drawn, SpecCamera said, double aspect, String when) {
		Random random = new Random(11);
		double far = Math.abs(drawn.eye().x - said.x()) + Math.abs(drawn.eye().y - said.y()) + Math.abs(drawn.eye().z - said.z());
		double ndc = 0;
		for (int i = 0; i < 40; i++) {
			// Anywhere in the picture and a little beyond, at any distance.
			double[] point = said.point(random.nextDouble() * 2.2 - 1.1, random.nextDouble() * 2.2 - 1.1, Math.exp(random.nextDouble() * 5), aspect);
			double[] real = drawn.see(point[0], point[1], point[2]), wanted = said.see(point[0], point[1], point[2], aspect);
			ndc = Math.max(ndc, Math.max(Math.abs(real[0] - wanted[0]), Math.abs(real[1] - wanted[1])));
		}
		double[] forward = said.forward(), up = said.up();
		double ears = Math.abs(drawn.ears().distanceTo(drawn.eye())) + drawn.earsForward().distanceTo(new net.minecraft.world.phys.Vec3(forward[0], forward[1], forward[2])) + drawn.earsUp().distanceTo(new net.minecraft.world.phys.Vec3(up[0], up[1], up[2]));
		double clock = Math.abs(Math.floorMod(drawn.clock(), 24_000L) - Math.floor(said.timeOfDay()));
		long tickOfDay = (long) said.timeOfDay();
		double before = suns[(int) tickOfDay], after = before + Math.IEEEremainder(suns[(int) tickOfDay + 1] - before, 360);
		double sun = Math.abs(Math.IEEEremainder(Math.toDegrees(drawn.sunAngle()) - before - (after - before) * (said.timeOfDay() - tickOfDay), 360));
		// The recording ends with its last row; the core counts one further.
		double moment = Math.min(said.worldTick(), last), tick = Math.abs(drawn.partial() - (moment == Math.floor(moment) ? 1 : moment - Math.floor(moment)));
		double[] now = {far, ndc, tick, Math.max(clock, sun), ears};
		for (int i = 0; i < now.length; i++) worst[i] = Math.max(worst[i], now[i]);
		check(far < 1e-9 && ndc < 2e-4 && tick < 1e-4 && clock == 0 && sun < 1e-3 && ears < 1e-5, when + ": " + java.util.Arrays.toString(now) + " off; drawn with " + drawn + ", the core says " + said);
	}

	/** Where the sun is at every tick of a day, in degrees, straight from the data of the game. */
	private static double[] suns = {};

	private static double sun(long tick) {
		ClockInstance still = new ClockInstance() {
			@Override
			public long totalTicks() {
				return tick;
			}

			@Override
			public float partialTick() {
				return 0;
			}

			@Override
			public float rate() {
				return 0;
			}

			@Override
			public boolean isPaused() {
				return true;
			}
		};
		Timeline day = Minecraft.getInstance().level.dimensionType().timelines().stream().map(Holder::value).filter(one -> one.attributes().contains(EnvironmentAttributes.SUN_ANGLE)).findFirst().orElseThrow();
		return day.createTrackSampler(EnvironmentAttributes.SUN_ANGLE, _ -> still).applyTimeBased(0F, 0);
	}

	private static double aspect(ClientGameTestContext context) {
		return context.computeOnClient(game -> (double) game.getWindow().getWidth() / game.getWindow().getHeight());
	}

	/** Goes there and lets the game draw. */
	static DrawnWith at(ClientGameTestContext context, ScenePlayer player, double time) {
		context.runOnClient(_ -> player.clock().seek(time));
		shown(context, player);
		return DrawnWith.last;
	}

	private static void shown(ClientGameTestContext context, ScenePlayer player) {
		GameCore.until(context, "the moment is on the screen", () -> context.computeOnClient(_ -> player.isShown()));
		context.waitTick();
	}

	private static void values(ClientGameTestContext context) {
		try (RealCore core = new RealCore(context, "")) {
			Story story = ReplayTest.life(context, core);
			TestScene scene = everything(core, story);
			Replay replay = ReplayTest.open(context, story.id());
			last = context.computeOnClient(_ -> replay.last());
			ScenePlayer player = context.computeOnClient(_ -> new ScenePlayer(replay, Facts.CameraSource.scene(scene.id)));
			suns = context.computeOnClient(_ -> IntStream.rangeClosed(0, 24_000).mapToDouble(CameraTest::sun).toArray());
			Random random = new Random(5);
			double[] times = DoubleStream.concat(DoubleStream.of(0, 2, 2.75, 3, 6.5, 7.2, 8, 9, 9.5, 10, 10.5, 11.1, 12, 13, 14, 20), random.doubles(44, 0, 15)).toArray();
			List<SpecCamera> said = scene.cameras(times);
			double aspect = aspect(context);
			for (int i = 0; i < times.length; i++) {
				DrawnWith drawn = at(context, player, times[i]);
				compare(drawn, said.get(i), aspect, "at " + times[i]);
				// Row t of the recording is the world after t + 1 ticks.
				long gameTime = drawn.gameTime(), tick = (long) Math.ceil(Math.min(said.get(i).worldTick(), last));
				if (i == 0) firstTime = gameTime - tick;
				check(gameTime - tick == firstTime, "the world is at " + gameTime + " for tick " + tick);
			}
			say("values: %d moments of a scene with every kind of track, drawn with what the core says: place off by %.1e blocks, points of the picture by %.1e of half its size, the moment by %.1e ticks, the sun by %.1e degrees, the ears by %.1e", times.length, worst[0], worst[1], worst[2], worst[3], worst[4]);
			// Another shape than that of the window.
			context.runOnClient(_ -> player.aspect(2.39));
			compare(at(context, player, 4.2), scene.cameras(4.2).getFirst(), 2.39, "with another shape");
			context.runOnClient(_ -> player.aspect(0));
			steps(context, scene, player, aspect);
			plays(context, scene, player, aspect);
			changes(context, core, scene, player, aspect);
			context.runOnClient(_ -> player.throughCamera(false));
			context.waitTicks(3);
			check(context.computeOnClient(_ -> replay.viewer().camera().fov() != replay.viewer().camera().fov()), "it flies freely");
			context.runOnClient(_ -> player.throughCamera(true));
			core.ok("scene_delete", "--scene_id", scene.id.toString());
			GameCore.until(context, "the scene is gone", () -> context.computeOnClient(_ -> player.ended() != null));
			check(context.computeOnClient(_ -> player.ended().error()).equals("not_found") || context.computeOnClient(_ -> !player.ended().message().isBlank()), "why it ended");
			context.runOnClient(_ -> player.close());
			context.waitTicks(3);
			check(context.computeOnClient(_ -> replay.isShown() && !teseract.camera.Shots.isOn()), "the replay goes on without the scene");
			ReplayTest.close(context);
		}
	}

	private static long firstTime;
	private static double last;

	private static void steps(ClientGameTestContext context, TestScene scene, ScenePlayer player, double aspect) {
		context.runOnClient(_ -> {
			player.clock().frames(0.5, 24);
			player.clock().seek(0.5 + 40 / 24.0);
		});
		double[] times = IntStream.rangeClosed(41, 46).mapToDouble(i -> 0.5 + i / 24.0).toArray();
		List<SpecCamera> said = scene.cameras(times);
		for (int i = 0; i < times.length; i++) {
			context.runOnClient(_ -> player.clock().step(1));
			shown(context, player);
			compare(DrawnWith.last, said.get(i), aspect, "step " + i);
		}
		context.runOnClient(_ -> player.clock().frames(0, 60));
	}

	private record Seen(double time, DrawnWith with) {}

	/** Real time, at whatever pace this computer draws. Every single picture has to be one of the core's, and time never stands or leaps. */
	private static void plays(ClientGameTestContext context, TestScene scene, ScenePlayer player, double aspect) {
		at(context, player, 1);
		List<Seen> seen = new ArrayList<>();
		context.runOnClient(_ -> {
			player.clock().end(6);
			player.clock().play();
			FrameWatch.after = () -> {
				if (player.clock().isPlaying() && player.isShown()) seen.add(new Seen(player.clock().time(), DrawnWith.last));
			};
		});
		long since = System.nanoTime();
		GameCore.until(context, "it plays to the end", () -> context.computeOnClient(_ -> !player.clock().isPlaying()));
		double real = (System.nanoTime() - since) / 1e9;
		context.runOnClient(_ -> FrameWatch.after = null);
		check(context.computeOnClient(_ -> player.clock().time()) == 6, "it stopped at " + player.clock().time());
		// The camera of a frame is that of the nearest of 240 moments in a second.
		double[] times = seen.stream().mapToDouble(one -> 1 + Math.round((one.time - 1) * 240) / 240.0).toArray();
		List<SpecCamera> said = new ArrayList<>();
		for (int from = 0; from < times.length; from += 1000) said.addAll(scene.cameras(java.util.Arrays.copyOfRange(times, from, Math.min(times.length, from + 1000))));
		double longest = 0;
		for (int i = 0; i < times.length; i++) {
			compare(seen.get(i).with, said.get(i), aspect, "playing at " + seen.get(i).time);
			if (i > 0) longest = Math.max(longest, seen.get(i).time - seen.get(i - 1).time);
			check(i == 0 || seen.get(i).time > seen.get(i - 1).time, "time stands still or runs back at " + seen.get(i).time);
		}
		say("plays: 5 seconds in %.2f real ones with %d frames, every one drawn with a camera of the core; the longest way between two frames was %.0f ms", real, times.length, longest * 1000);
		check(times.length > 60, "hardly a frame");
		context.runOnClient(_ -> player.clock().end(Double.POSITIVE_INFINITY));
	}

	/** Somebody changes the scene while it is on the screen, also with a new core. */
	private static void changes(ClientGameTestContext context, RealCore core, TestScene scene, ScenePlayer player, double aspect) {
		at(context, player, 13.5);
		String roll = scene.track("roll", null, List.of(key(0, "5", "linear")));
		core.ok("track_update", "--scene_id", scene.id.toString(), "--track_id", roll, "--order", "0");
		for (double angle : new double[] {-20, 77}) {
			scene.set(roll, List.of(key(0, Double.toString(angle), "linear")));
			SpecCamera wanted = scene.cameras(13.5).getFirst();
			GameCore.until(context, "the picture follows", () -> context.computeOnClient(_ -> player.camera().roll() == wanted.roll()));
			context.waitTicks(2);
			compare(DrawnWith.last, wanted, aspect, "after a change");
			if (angle < 0) core.killAndReturn();
			if (angle < 0) core.ok("turn_take", "--scene_id", scene.id.toString());
		}
		compare(at(context, player, 5.25), scene.cameras(5.25).getFirst(), aspect, "somewhere else with the next core");
		check(context.computeOnClient(_ -> player.warnings().isEmpty()), "a warning for nothing");
		String nobody = scene.track("track_entity", "{\"target_uuid\": \"" + UUID.randomUUID() + "\", \"anchor\": \"head\"}", List.of(key(5, "{\"offset\": [0, 0, 0]}", "linear"), key(6, "{\"offset\": [0, 0, 0]}", "linear")));
		GameCore.until(context, "the warning", () -> context.computeOnClient(_ -> player.warnings().stream().anyMatch(one -> one.trackId().toString().equals(nobody) && one.kind().equals("target_missing"))));
		say("changes: the picture follows a change of the scene, also when the core was killed in between");
	}

	// ---- the pictures

	/** Known cameras, each for a second, while the recording stands still at {@code tick}. */
	private static TestScene looksAround(TestScene.Tools core, UUID recording, List<double[]> cameras, long tick) {
		TestScene scene = new TestScene(core, recording);
		scene.track("camera", null, IntStream.range(0, cameras.size()).mapToObj(i -> key(i, place(cameras.get(i)[0], cameras.get(i)[1], cameras.get(i)[2], cameras.get(i)[3], cameras.get(i)[4]), "hold")).toList());
		scene.track("roll", null, IntStream.range(0, cameras.size()).mapToObj(i -> key(i, Double.toString(cameras.get(i)[5]), "hold")).toList());
		scene.track("fov", null, IntStream.range(0, cameras.size()).mapToObj(i -> key(i, Double.toString(cameras.get(i)[6]), "hold")).toList());
		scene.track("time_of_day", null, List.of(key(0, "6000", "hold")));
		scene.track("timelapse", null, List.of(key(0, Long.toString(tick), "linear"), key(cameras.size(), Long.toString(tick), "linear")));
		return scene;
	}

	/** Place, yaw, pitch, roll and angle of view: straight up and down, the narrowest and the widest, upside down, and by chance. */
	static List<double[]> cameras(long seed, int count) {
		List<double[]> all = new ArrayList<>(List.of(new double[] {0.5, -40, 0.5, 0, 90, 0, 90}, new double[] {0.5, -40, 0.5, 215, 90, 33, 100}, new double[] {0.5, -58, 0.5, 0, -90, 0, 100}, new double[] {0.5, -57, 0.5, -70, -90, -120, 130},
				new double[] {2, -50, 1, 77, -15, 180, 80}, new double[] {1, -52, -3, 3600 + 20, 5, 725, 70}, new double[] {0, -45, 0, 100, 10, 12, 170}, new double[] {0, -45, 0, -30, -20, 90, 160}));
		Random random = new Random(seed);
		while (all.size() < count) all.add(new double[] {random.nextDouble() * 12 - 6, -56 + random.nextDouble() * 26, random.nextDouble() * 12 - 6, random.nextDouble() * 720 - 360, random.nextDouble() * 140 - 70, random.nextDouble() * 360 - 180, Math.exp(Math.log(8) + random.nextDouble() * Math.log(16))});
		return all;
	}

	/** The narrowest angles look at one block each, a little beside it. */
	static List<double[]> narrow(BrightBlocks bright) {
		List<double[]> all = new ArrayList<>();
		for (double fov : new double[] {1, 1.5, 2.5, 4}) {
			BrightBlocks.Block at = bright.blocks.stream().max(java.util.Comparator.comparingDouble(one -> one.x() * (double) one.x() + one.z() * (double) one.z() + fov * one.x())).orElseThrow();
			double x = at.x() + 0.5, y = at.y() + 0.5, z = at.z() + 0.5, flat = Math.hypot(x, z);
			all.add(new double[] {-x, -50, -z, Math.toDegrees(Math.atan2(-2 * x, 2 * z)) + fov / 5, Math.toDegrees(-Math.atan2(y + 50, 2 * flat)) - fov / 7, 25, fov});
		}
		return all;
	}

	private static final boolean shaders = teseract.camera.ShaderPacks.isInUse();

	/** So many times, each in a new recording. More with {@code -Prounds=10}. */
	private static final int ROUNDS = Integer.getInteger("teseract.test.rounds", 1);

	private static void blocks(ClientGameTestContext context) {
		for (int round = 1; round <= ROUNDS; round++) blocks(context, ROUNDS == 1 ? "" : ", round " + round);
	}

	/** Nothing but the blocks and the player, who stands still: {@link RecordTest#prepare} has left animals, a campfire and a player with an effect that sparkles. */
	private static void onlyBlocks(ClientGameTestContext context, TestServerContext server, BrightBlocks bright) {
		for (String command : List.of("difficulty peaceful", "gamerule spawn_mobs false", "kill @e[type=!player]", "fill -14 -60 -14 14 -58 14 minecraft:air", "effect clear @p", "clear @p", "tp @p 0.5 -60 0.5 0 0")) server.runCommand(command);
		// The smoke of a campfire stays in the air for up to 130 ticks and hides whole blocks from a camera beside it.
		context.waitTicks(150);
		// What the animals have dropped.
		server.runCommand("kill @e[type=!player]");
		bright.place(server::runCommand);
		context.waitTicks(40);
	}

	private static void blocks(ClientGameTestContext context, String round) {
		BrightBlocks bright = new BrightBlocks(4, 60);
		List<double[]> cameras = cameras(9, 28);
		cameras.addAll(narrow(bright));
		double[] times = IntStream.range(0, cameras.size()).mapToDouble(i -> i + 0.5).toArray();
		try (RealCore core = new RealCore(context, "")) {
			Story story = ReplayTest.record(context, core, "blocks", world -> onlyBlocks(context, world.getServer(), bright));
			TestScene scene = looksAround(core::ok, story.id(), cameras, story.truths().size() - 5);
			List<SpecCamera> said = scene.cameras(times);
			Replay replay = ReplayTest.open(context, story.id());
			ScenePlayer player = context.computeOnClient(_ -> new ScenePlayer(replay, Facts.CameraSource.scene(scene.id)));
			BrightBlocks.Result here = BrightBlocks.Result.NOTHING;
			for (int i = 0; i < times.length; i++) {
				Picture picture = picture(context, replay, player, times[i]);
				if (i == 0) {
					List<String> loose = context.computeOnClient(InTheWay::loose);
					check(loose.size() == 1 && loose.getFirst().contains("player"), "there is more in this world than blocks and the player: " + loose);
				}
				BrightBlocks.Result result = bright.compare(said.get(i), picture.width(), picture.height(), (x, y) -> picture.pixels()[y * picture.width() + x], shaders, "picture " + i);
				if (i < 8 || i >= 28) picture.save(PICTURES.resolve("blocks-" + i + ".png"));
				if (!result.wrong().isEmpty()) {
					Path file = PICTURES.resolve("blocks-wrong-" + i + "-" + System.currentTimeMillis() + ".png");
					picture.save(file);
					SpecCamera camera = said.get(i);
					for (BrightBlocks.Wrong one : result.wrong()) {
						List<String> between = context.computeOnClient(game -> InTheWay.between(game, camera, one.block()));
						say("blocks in this game: WRONG: %s; before it: %s; see %s", one.text(), between.isEmpty() ? "nothing" : between, file);
					}
				}
				here = here.and(result);
			}
			say("blocks in this game%s: %d single blocks in %d pictures, the farthest %.3f pixels from where the spec has it; %d more are too blurred to tell", round, here.compared(), times.length, here.farthest(), here.blurred());
			check(here.farthest() < 1 && here.compared() > 100, here.wrong().toString());
			context.runOnClient(_ -> player.close());
			ReplayTest.close(context);
			inAHiddenGame(context, core, scene, bright, said, times, round);
		}
	}

	private static void inAHiddenGame(ClientGameTestContext context, RealCore core, TestScene scene, BrightBlocks bright, List<SpecCamera> said, double[] times, String round) {
		WatchTest.tellHow(context);
		BrightBlocks.Result there = BrightBlocks.Result.NOTHING;
		Path out = PICTURES.resolve("blocks-hidden-" + System.currentTimeMillis());
		var items = core.ok("preview_frames", "--scene_id", scene.id.toString(), "--t", moments(times), "--width", "1280", "--height", "720", "--out", out.toString()).getAsJsonArray("items");
		check(items.size() == times.length, items.toString());
		for (int i = 0; i < times.length; i++) {
			Path file = Path.of(items.get(i).getAsJsonObject().get("path").getAsString());
			BufferedImage image = read(file);
			check(image.getWidth() == 1280 && image.getHeight() == 720, "a picture of another size");
			BrightBlocks.Result result = bright.compare(said.get(i), 1280, 720, image::getRGB, shaders, "preview " + i);
			for (BrightBlocks.Wrong one : result.wrong()) say("blocks in a hidden game: WRONG: %s; see %s", one.text(), file);
			there = there.and(result);
		}
		say("blocks in a hidden game%s: %d single blocks in %d pictures, the farthest %.3f pixels from where the spec has it; %d more are too blurred to tell", round, there.compared(), times.length, there.farthest(), there.blurred());
		check(there.farthest() < 1 && there.compared() > 100, there.wrong().toString());
	}

	static BufferedImage read(Path file) {
		try {
			return ImageIO.read(Files.newInputStream(file));
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	/** What is on the screen at this moment of the video, once all of it is drawn. */
	static Picture picture(ClientGameTestContext context, Replay replay, ScenePlayer player, double time) {
		CompletableFuture<Picture> done = new CompletableFuture<>();
		Corner.Hidden hidden = context.computeOnClient(_ -> Corner.hide());
		int[] good = {0};
		context.runOnClient(_ -> {
			player.clock().seek(time);
			FrameWatch.after = () -> {
				good[0] = player.isShown() && replay.isDrawn() ? good[0] + 1 : 0;
				if (good[0] != Math.max(3, teseract.camera.ShaderPacks.settle())) return;
				FrameWatch.after = null;
				Screenshot.takeScreenshot(Minecraft.getInstance().gameRenderer.mainRenderTarget(), image -> {
					try (image) {
						done.complete(new Picture(image.getWidth(), image.getHeight(), image.getPixels()));
					}
				});
			};
		});
		GameCore.until(context, "the picture at " + time, done::isDone);
		context.runOnClient(_ -> hidden.close());
		return done.join();
	}
}
