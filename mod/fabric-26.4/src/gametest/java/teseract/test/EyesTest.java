package teseract.test;

import static teseract.test.TestScene.key;
import static teseract.test.TestScene.place;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import org.slf4j.LoggerFactory;
import teseract.camera.ScenePlayer;
import teseract.link.Facts;
import teseract.replay.Replay;
import teseract.replay.ReplayCheck.Picture;
import teseract.test.ReplayTest.Story;

/** Whose eyes a scene is seen with: those of the one who recorded with everything that belongs to seeing, or a free camera, which sees what anybody would see there. */
public final class EyesTest implements FabricClientGameTest {
	/** Ticks of the recording. */
	private long nothing, invisible, visible, crawls, stands, sees, blind;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (Only.leavesOut(EyesTest.class) || !RealCore.isThere()) return;
		try (RealCore core = new RealCore(context, "")) {
			Story story = story(context, core);
			UUID recorder = PreviewTest.recorder(story);
			Replay replay = ReplayTest.open(context, story.id());
			List<String> wrong = new ArrayList<>();
			part(wrong, "ghosts", () -> ghosts(context, core, story, replay));
			part(wrong, "lava", () -> lava(context, core, story, replay));
			part(wrong, "pose", () -> pose(context, core, story, replay, new TestScene(core::ok, story.id()), "without a camera"));
			part(wrong, "follow", () -> {
				TestScene scene = new TestScene(core::ok, story.id());
				scene.track("track_entity", "{\"target_uuid\": \"" + recorder + "\", \"anchor\": \"head\", \"follow_rotation\": true}", List.of(key(0, "{\"offset\": [0, 0, 0]}", "linear"), key(100, "{\"offset\": [0, 0, 0]}", "linear")));
				pose(context, core, story, replay, scene, "behind the eyes");
			});
			part(wrong, "effects", () -> effects(context, core, story, replay, recorder));
			part(wrong, "aside", () -> aside(context, core, story, replay, recorder));
			part(wrong, "release", () -> release(context, core, story, replay));
			ReplayTest.close(context);
			part(wrong, "hidden", () -> hidden(context, core, story));
			check(wrong.isEmpty(), wrong.toString());
		}
	}

	private static void part(List<String> wrong, String name, Runnable test) {
		if (Only.leavesOut(EyesTest.class, name)) return;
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
		LoggerFactory.getLogger("teseract-test").info("RESULT {} eyes {}", ReplayTest.GRAPHICS, String.format(Locale.ROOT, text, with));
	}

	private Story story(ClientGameTestContext context, RealCore core) {
		return ReplayTest.record(context, core, "eyes", world -> {
			class Now {
				long after(int ticks, String... commands) {
					for (String one : commands) world.getServer().runCommand(one);
					context.waitTicks(ticks);
					return context.computeOnClient(_ -> (long) RecordWatch.truths.size() - 1);
				}
			}
			Now now = new Now();
			// The smoke of the animals goes, and what they drop is taken away.
			now.after(60, "kill @e[type=!minecraft:player]");
			nothing = now.after(40, "kill @e[type=!minecraft:player]", "time set midnight", "tp @p 0 -60 0 0 0", "fill -30 -60 12 30 -36 12 minecraft:white_concrete", "fill 40 -60 0 46 -54 6 minecraft:lava");
			invisible = now.after(20, "summon minecraft:armor_stand 0 -60 9 {Invisible:1b,NoGravity:1b}");
			visible = now.after(20, "summon minecraft:armor_stand 2 -60 9 {NoGravity:1b}");
			crawls = now.after(30, "setblock 0 -59 0 minecraft:glass") - 30;
			stands = now.after(30, "setblock 0 -59 0 minecraft:air");
			sees = now.after(100, "effect give @p minecraft:night_vision infinite 0 true", "effect give @p minecraft:nausea infinite 0 true");
			blind = now.after(60, "effect clear @p", "effect give @p minecraft:blindness infinite 0 true");
		});
	}

	private static ScenePlayer play(ClientGameTestContext context, Replay replay, TestScene scene, boolean overlays) {
		ScenePlayer player = context.computeOnClient(_ -> new ScenePlayer(replay, Facts.CameraSource.scene(scene.id)));
		context.runOnClient(_ -> replay.viewer().show(overlays, overlays, false));
		return player;
	}

	private static Picture picture(ClientGameTestContext context, Replay replay, TestScene scene, long tick, boolean overlays, String name) {
		ScenePlayer player = play(context, replay, scene, overlays);
		Picture picture = CameraTest.picture(context, replay, player, tick / 20.0);
		context.runOnClient(_ -> player.close());
		picture.save(CameraTest.PICTURES.resolve("eyes-" + name + ".png"));
		return picture;
	}

	private static TestScene free(RealCore core, Story story, String place) {
		TestScene scene = new TestScene(core::ok, story.id());
		scene.track("camera", null, List.of(key(0, place, "hold")));
		return scene;
	}

	private void ghosts(ClientGameTestContext context, RealCore core, Story story, Replay replay) {
		TestScene scene = free(core, story, place(1, -58.4, 5, 0, 0));
		scene.track("time_of_day", null, List.of(key(0, "6000", "hold")));
		Picture a = picture(context, replay, scene, nothing, false, "nothing"), b = picture(context, replay, scene, invisible, false, "invisible"), c = picture(context, replay, scene, visible, false, "visible");
		// Only where the two stand.
		double ghost = PreviewTest.part(a, b, 0.58, 0.42, 0.7, 0.8), real = PreviewTest.part(b, c, 0.3, 0.42, 0.42, 0.8);
		say("ghosts: where something invisible stands %.3f%% of the picture change, where something visible does %.0f%%", 100 * ghost, 100 * real);
		check(real > 0.1, "nothing is to be seen at all");
		check(ghost < 0.002, "one can see what is invisible");
	}

	/** An eye in lava sees no farther than a block. */
	private void lava(ClientGameTestContext context, RealCore core, Story story, Replay replay) {
		Picture picture = picture(context, replay, free(core, story, place(43.5, -57.2, 3.5, 30, 10)), nothing, false, "lava");
		// The same color everywhere, though shader packs darken the edges.
		int width = picture.width(), height = picture.height();
		int[] beside = new int[width * height];
		for (int i = 0; i < beside.length; i++) beside[i] = picture.pixels()[Math.min(i + 5, i / width * width + width - 1)];
		double other = picture.difference(new Picture(width, height, beside));
		say("lava: %.2f%% of the picture is not even fog, which has the color %06x", 100 * other, picture.pixels()[height / 2 * width + width / 2] & 0xFFFFFF);
		check(other < 0.01, "the camera sees through lava");
	}

	/** Goes over the moments at which the body lies down and gets up again, in tenths of a tick. The core blends the height of the eyes, the game does not. */
	private void pose(ClientGameTestContext context, RealCore core, Story story, Replay replay, TestScene scene, String what) {
		ScenePlayer player = play(context, replay, scene, true);
		double[] moments = java.util.stream.DoubleStream.concat(java.util.stream.IntStream.range(0, 100).mapToDouble(i -> crawls - 1 + i / 10.0), java.util.stream.IntStream.range(0, 100).mapToDouble(i -> stands - 31 + i / 10.0)).map(tick -> tick / 20).toArray();
		int[] seen = new int[3];
		double[] eyes = {Double.MAX_VALUE, -Double.MAX_VALUE};
		List<String> first = new ArrayList<>();
		CameraTest.at(context, player, moments[0]);
		context.runOnClient(_ -> FrameWatch.after = () -> {
			if (seen[0] == moments.length || !player.isShown() || player.clock().time() != moments[seen[0]]) return;
			seen[0]++;
			eyes[0] = Math.min(eyes[0], DrawnWith.last.eye().y);
			eyes[1] = Math.max(eyes[1], DrawnWith.last.eye().y);
			boolean body = DrawnWith.things.stream().anyMatch(one -> one.contains("player "));
			if (body) seen[1]++;
			if (!replay.viewer().showsHud() || !replay.viewer().showsHand()) seen[2]++;
			if (body && first.size() < 3) first.add(String.format(Locale.ROOT, "tick %.2f: %s", player.camera().worldTick(), DrawnWith.things));
			if (seen[0] < moments.length) player.clock().seek(moments[seen[0]]);
		});
		GameCore.until(context, "all moments were drawn", () -> context.computeOnClient(_ -> seen[0] == moments.length));
		context.runOnClient(_ -> {
			FrameWatch.after = null;
			player.close();
		});
		say("pose, %s: %d moments of a player who lies down and gets up, the eyes between %.2f and %.2f: its own body in %d of them, no screen or no hands in %d", what, seen[0], eyes[0], eyes[1], seen[1], seen[2]);
		check(eyes[1] - eyes[0] > 1, "it did not lie down");
		check(seen[1] == 0 && seen[2] == 0, "body in " + seen[1] + ", no screen in " + seen[2] + " of " + seen[0] + " moments " + first);
	}

	/** A camera in a head that looks back over the shoulder: the head is not in the way, and nothing of what these eyes see is on the picture. */
	private void aside(ClientGameTestContext context, RealCore core, Story story, Replay replay, UUID recorder) {
		for (int yaw : new int[] {0, 180}) {
			TestScene scene = new TestScene(core::ok, story.id());
			String value = "{\"offset\": [0, 0, 0], \"yaw\": " + yaw + "}";
			scene.track("track_entity", "{\"target_uuid\": \"" + recorder + "\", \"anchor\": \"head\"}", List.of(key(0, value, "hold"), key(100, value, "hold")));
			ScenePlayer player = play(context, replay, scene, true);
			CameraTest.picture(context, replay, player, sees / 20.0).save(CameraTest.PICTURES.resolve("eyes-aside-" + yaw + ".png"));
			boolean screen = context.computeOnClient(_ -> replay.viewer().showsHud() || replay.viewer().showsScreen()), hand = context.computeOnClient(_ -> replay.viewer().showsHand());
			boolean effects = context.computeOnClient(game -> !game.player.getActiveEffects().isEmpty()), body = DrawnWith.things.stream().anyMatch(one -> one.contains("player "));
			context.runOnClient(_ -> player.close());
			say("aside: turned by %d degrees: screen %s, hands %s, effects %s, own body %s", yaw, screen, hand, effects, body);
			boolean own = yaw == 0;
			check(screen == own && hand == own && effects == own, "turned by " + yaw + " degrees");
			check(!body, "the head is in the way, turned by " + yaw + " degrees");
		}
	}

	private void effects(ClientGameTestContext context, RealCore core, Story story, Replay replay, UUID recorder) {
		TestScene eyes = new TestScene(core::ok, story.id());
		for (long tick : new long[] {sees, blind}) {
			String name = tick == sees ? "night-vision" : "blindness";
			Picture bare = picture(context, replay, eyes, tick, false, name + "-bare");
			check(DrawnWith.bent == 0, name + ": the picture is bent by " + DrawnWith.bent);
			Picture screen = picture(context, replay, eyes, tick, true, name + "-screen");
			check(DrawnWith.bent == 0, name + ", with the screen: the picture is bent by " + DrawnWith.bent);
			SpecCamera there = eyes.cameras(tick / 20.0).getFirst();
			// Not inside of the head, which a free camera sees.
			double[] ahead = there.forward();
			Picture free = picture(context, replay, free(core, story, place(there.x() + ahead[0], there.y() + ahead[1], there.z() + ahead[2], there.yaw(), there.pitch())), tick, false, name + "-free");
			// Beside the crosshair. Farther out the game darkens the edges of the screen.
			double overlays = PreviewTest.part(bare, screen, 0.36, 0.42, 0.47, 0.58), seeing = PreviewTest.part(bare, free, 0.05, 0.15, 0.45, 0.6);
			say("effects: %s: with the screen and the hands %.2f%% of the world look different; a free camera a block ahead sees %.0f%% of it differently, brightness %.0f and %.0f", name, 100 * overlays, 100 * seeing, brightness(bare), brightness(free));
			check(overlays < 0.002, name + ": the screen and the hands change the world");
			check(seeing > 0.5, name + ": the eyes of the player see no more than a free camera");
			check(tick != sees || brightness(bare) > 1.5 * brightness(free), "night vision is not brighter");
		}
		// The same without a scene.
		context.runOnClient(_ -> {
			replay.playback().pause();
			replay.playback().go(sees);
			replay.viewer().through(recorder);
		});
		GameCore.until(context, "through the eyes", () -> context.computeOnClient(_ -> replay.isDrawn()));
		context.waitTicks(2);
		check(DrawnWith.bent == 0, "through the eyes: the picture is bent by " + DrawnWith.bent);
		context.runOnClient(_ -> replay.viewer().fly());
	}

	private static double brightness(Picture of) {
		return java.util.Arrays.stream(of.pixels()).mapToDouble(one -> ((one >> 16 & 255) + (one >> 8 & 255) + (one & 255)) / 3.0).average().orElseThrow();
	}

	/** An editor may open the next scene before it closes the last one. */
	private void release(ClientGameTestContext context, RealCore core, Story story, Replay replay) {
		TestScene one = free(core, story, place(1, -58, 5, 0, 0)), two = free(core, story, place(3, -57, 4, 20, 10));
		ScenePlayer old = play(context, replay, one, false);
		CameraTest.at(context, old, 1);
		ScenePlayer now = play(context, replay, two, true);
		context.runOnClient(_ -> {
			replay.viewer().show(true, false, false);
			old.close();
		});
		context.runOnClient(_ -> now.clock().seek(2));
		GameCore.until(context, "the new player shows its moment, which the old one took away if this fails", () -> context.computeOnClient(_ -> now.isShown()));
		context.waitTicks(2);
		check(context.computeOnClient(_ -> now.isShown()) && Math.abs(DrawnWith.last.eye().x - 3) < 1e-6, "the old player took the recording away from the new one, which is at " + DrawnWith.last.eye());
		check(context.computeOnClient(_ -> !replay.viewer().showsNames()), "the old player changed what the new one shows");
		context.runOnClient(_ -> now.close());
		context.waitTicks(3);
		check(context.computeOnClient(_ -> replay.isShown() && !teseract.camera.Shots.isOn()), "nobody gave the recording back");
		say("release: a player that is closed late leaves the recording to the next one");
	}

	/** The same in a hidden game, which hears it with the request. */
	private void hidden(ClientGameTestContext context, RealCore core, Story story) {
		PreviewTest.prepare(context);
		TestScene scene = new TestScene(core::ok, story.id());
		double[] times = {(crawls + 1.5) / 20, (crawls + 0.5) / 20, (crawls + 2.5) / 20, sees / 20.0, blind / 20.0};
		Replay replay = ReplayTest.open(context, story.id());
		ScenePlayer player = play(context, replay, scene, false);
		List<Picture> here = new ArrayList<>();
		for (double time : times) here.add(CameraTest.picture(context, replay, player, time));
		context.runOnClient(_ -> player.close());
		ReplayTest.close(context);
		List<Picture> there = PreviewTest.pictures(PreviewTest.ask(core, scene, "eyes", here.getFirst().width(), here.getFirst().height(), times));
		double worst = 0;
		for (int i = 0; i < times.length; i++) {
			there.get(i).save(CameraTest.PICTURES.resolve("eyes-hidden-" + i + ".png"));
			worst = Math.max(worst, here.get(i).difference(there.get(i)));
		}
		say("hidden: through the eyes of the recorded player at most %.3f%% of the pixels are different there", 100 * worst);
		check(worst < PreviewTest.LIKE, "the hidden game sees something else: " + worst);
	}
}
