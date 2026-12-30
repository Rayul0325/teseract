package teseract.test;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.TestInput;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import teseract.core.Core;
import teseract.core.CoreTexts;
import teseract.core.Corner;
import teseract.export.ExportCheck;
import teseract.link.CoreFailure;
import teseract.link.ToCore;
import teseract.record.PacksInUse;
import teseract.record.RecordKeys;
import teseract.record.Recording;
import teseract.replay.Playback;
import teseract.replay.Replay;
import teseract.replay.ReplayCheck;
import teseract.replay.ReplayCheck.Picture;
import teseract.replay.ReplayKeys;
import teseract.replay.ReplayMenus;
import teseract.replay.Replays;
import teseract.replay.Viewer;
import teseract.test.ReplayTest.Story;
import teseract.test.player.Recorded;
import teseract.test.player.Truth;

/** Watching a recording: odd times and speeds, pictures, eyes, what a viewer may try, opening and closing, resource packs, a core that goes away, and a hidden game at the same time. */
public final class WatchTest implements FabricClientGameTest {
	private static final Path PICTURES = Path.of(System.getProperty("teseract.test.dir", ".")).resolveSibling("pictures").resolve(ReplayTest.GRAPHICS);

	@Override
	public void runTest(ClientGameTestContext context) {
		if (Only.leavesOut(WatchTest.class) || !RealCore.isThere()) return;
		part("watch", () -> watches(context));
		part("places", () -> opensFromAnywhere(context));
		part("packs", () -> usesPacks(context));
		part("hidden", () -> sharesWithAHiddenGame(context));
		if (net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("iris")) part("shaders", () -> withShaders(context));
		part("sounds", () -> hears(context));
		part("outside", () -> seesTheLandFromOutside(context));
		part("search", () -> waitsForTheSearch(context));
		part("held", () -> neverWaitsForBuilders(context));
		part("leap", () -> leapsOutOfTheLand(context));
		part("late", () -> beginsBeforeItsLand(context));
		part("gone", () -> losesTheCore(context));
	}

	private static void part(String name, Runnable test) {
		if (!Only.leavesOut(WatchTest.class, name)) test.run();
	}

	private static void check(boolean fine, String what) {
		ReplayTest.check(fine, what);
	}

	private static void say(String text, Object... with) {
		ReplayTest.say(text, with);
	}

	static Picture picture(ClientGameTestContext context, Replay replay, double time, java.util.function.Consumer<Viewer> view, String name) {
		Corner.Hidden hidden = context.computeOnClient(_ -> Corner.hide());
		CompletableFuture<Picture> asked = context.computeOnClient(_ -> ReplayCheck.picture(replay, time, view));
		GameCore.until(context, "the picture " + name, asked::isDone);
		context.runOnClient(_ -> hidden.close());
		asked.join().save(PICTURES.resolve(name + ".png"));
		return asked.join();
	}

	// ---- one recording, many ways to look at it

	private static void watches(ClientGameTestContext context) {
		CompletableFuture<Picture> real = new CompletableFuture<>();
		double[] realTime = {0};
		try (RealCore core = new RealCore(context, "")) {
			Story story = ReplayTest.record(context, core, "watch", world -> {
				Corner.Hidden hidden = context.computeOnClient(_ -> Corner.hide());
				RecordTest.live(context, world.getServer(), world.getConnection());
				context.getInput().lookAt(0, 20);
				context.getInput().pressKey(options -> options.keyHotbarSlots[0]);
				context.waitTicks(20);
				context.runOnClient(game -> {
					realTime[0] = Recording.ticks() - 2 + game.getDeltaTracker().getGameTimeDeltaPartialTick(true);
					net.minecraft.client.Screenshot.takeScreenshot(game.gameRenderer.mainRenderTarget(), image -> {
						try (image) {
							real.complete(new Picture(image.getWidth(), image.getHeight(), image.getPixels()));
						}
					});
				});
				GameCore.until(context, "the real picture", real::isDone);
				context.runOnClient(_ -> hidden.close());
				context.waitTicks(10);
			});
			Replay replay = ReplayTest.open(context, story.id());
			fractions(context, replay, story);
			speeds(context, replay);
			real.join().save(PICTURES.resolve("eyes-real.png"));
			UUID me = context.computeOnClient(_ -> replay.viewer().players().stream().filter(Viewer.Watched::recorder).findFirst().orElseThrow().id());
			Picture eyes = picture(context, replay, realTime[0], viewer -> {
				viewer.show(true, true, true);
				viewer.through(me);
			}, "eyes-replay");
			say("eyes: %.2f%% of the pixels differ from the screen of the recording game at %.2f", 100 * eyes.difference(real.join()), realTime[0]);
			pictures(context, replay);
			tries(context, core, replay, story.id());
			ReplayTest.close(context);
			again(context, story.id());
		}
	}

	/** Between two ticks things are on their way from one to the other. */
	private static void fractions(ClientGameTestContext context, Replay replay, Story story) {
		context.runOnClient(game -> {
			Random random = new Random(7);
			double far = 0;
			int count = 0;
			for (int i = 0; i < 60; i++) {
				double time = random.nextDouble() * (story.truths().size() - 2);
				ReplayCheck.go(replay, time);
				float partial = game.getDeltaTracker().getGameTimeDeltaPartialTick(true);
				check(Math.abs(partial - (time - Math.floor(time))) < 1e-4 && ReplayCheck.ticks(replay) == (long) Math.floor(time) + 2, time + " is " + partial + " after " + ReplayCheck.ticks(replay) + " ticks");
				Map<UUID, Recorded.Creature> before = story.truths().get((long) time).creatures(), after = story.truths().get((long) time + 1).creatures();
				for (Entity one : game.level.entitiesForRendering()) {
					Recorded.Creature a = before.get(one.getUUID()), b = after.get(one.getUUID());
					if (a == null || b == null || Math.abs(a.x() - b.x()) + Math.abs(a.y() - b.y()) + Math.abs(a.z() - b.z()) > 3) continue;
					count++;
					far = Math.max(far, Math.abs(Mth.lerp(partial, one.xo, one.getX()) - Mth.lerp(partial, a.x(), b.x())) + Math.abs(Mth.lerp(partial, one.yo, one.getY()) - Mth.lerp(partial, a.y(), b.y())) + Math.abs(Mth.lerp(partial, one.zo, one.getZ()) - Mth.lerp(partial, a.z(), b.z())));
				}
			}
			say("fractions: 60 moments between two ticks, %d things, farthest %.5f blocks from the line between the two ticks of the recording game", count, far);
			check(far < 0.001 && count > 100, "things are not on their way: " + far);
		});
	}

	/** Played with the plain clock at odd speeds and with frames of odd lengths. */
	private static void speeds(ClientGameTestContext context, Replay replay) {
		context.runOnClient(_ -> {
			Random random = new Random(8);
			for (double speed : new double[] {0.37, 3.7, 1}) {
				ReplayCheck.go(replay, 100);
				Playback clock = replay.playback();
				replay.drive(null);
				clock.go(100);
				clock.speed(speed);
				clock.play(replay);
				double real = 0, last = 100;
				int frames = 0, wrong = 0;
				while (clock.time() < 200) {
					double seconds = random.nextDouble() * 0.12 + 0.002;
					ReplayCheck.frame(replay, seconds);
					real += seconds;
					frames++;
					if (clock.time() < last || Math.abs(clock.time() - (100 + real * 20 * speed)) > 1e-6) wrong++;
					last = clock.time();
				}
				Truth played = ReplayCheck.look(replay);
				double time = replay.time();
				clock.pause();
				for (int i = 0; i < 5; i++) ReplayCheck.frame(replay, 0.05);
				check(replay.time() == time, "it stands still when it is paused");
				ReplayCheck.go(replay, 500);
				ReplayCheck.go(replay, time);
				String difference = played.difference(ReplayCheck.look(replay), ReplayTest.FAR);
				check(difference == null && wrong == 0, "speed " + speed + ": " + wrong + " wrong times, " + difference);
				say("speed %s: %d frames from 100 to %.2f, the same world as by a leap", speed, frames, time);
				clock.speed(1);
			}
			long still = cost(replay, 0), playing = cost(replay, 0.01);
			say("cost: %d us in a frame that stands still, %d us on average in one that plays at 100 fps", still, playing);
			check(still < 1000, "it works although nothing moves");
		});
	}

	/** Microseconds of the replay's own work in a frame, without drawing. */
	private static long cost(Replay replay, double seconds) {
		ReplayCheck.go(replay, 300);
		replay.drive(null);
		replay.playback().go(300);
		if (seconds > 0) replay.playback().play(replay);
		long since = System.nanoTime();
		for (int i = 0; i < 1000; i++) ReplayCheck.frame(replay, seconds);
		long micros = (System.nanoTime() - since) / 1_000_000;
		replay.playback().pause();
		return micros;
	}

	/** The same moment looks the same however it was reached. */
	private static void pictures(ClientGameTestContext context, Replay replay) {
		for (int i = 0; i < 2; i++) {
			double time = i == 0 ? 330.4 : 470;
			ReplayCheck.Picture[] all = new Picture[4];
			var self = context.computeOnClient(_ -> {
				ReplayCheck.go(replay, time);
				return ReplayCheck.self(replay);
			});
			Viewer.Camera camera = new Viewer.Camera(self.x() - 6, self.y() + 5, self.z() - 7, -40, 25, 10, 60);
			java.util.function.Consumer<Viewer> view = viewer -> viewer.look(camera);
			// The camera is there before the world comes to this moment, or smoke and splashes would be those around the camera from before.
			picture(context, replay, time + 200 < replay.last() ? time + 200 : 0, view, "before");
			all[0] = picture(context, replay, time, view, "moment-" + i + "-a");
			// From the end, then from the beginning, then played for a while.
			picture(context, replay, replay.last(), view, "end");
			all[1] = picture(context, replay, time, view, "moment-" + i + "-b");
			picture(context, replay, 3, view, "beginning");
			for (double at = time - 90; at < time; at += 0.7) {
				double now = at;
				context.runOnClient(_ -> {
					replay.viewer().look(camera);
					ReplayCheck.go(replay, now);
				});
			}
			all[2] = picture(context, replay, time, view, "moment-" + i + "-c");
			all[3] = picture(context, replay, time + 6, view, "moment-" + i + "-later");
			double b = all[0].difference(all[1]), c = all[0].difference(all[2]), later = all[0].difference(all[3]);
			say("pictures at %.1f: %.3f%% of the pixels differ after leaps from the end, %.3f%% after playing for 90 ticks, %.2f%% six ticks later; %d colors", time, 100 * b, 100 * c, 100 * later, all[0].colors());
			check(b < 0.002 && c < 0.01 && later > c, "the same moment does not look the same");
			check(all[0].colors() > 100, "an empty picture");
		}
	}

	// ---- what a viewer may try

	private static void tries(ClientGameTestContext context, RealCore core, Replay replay, UUID id) {
		String before = contents(core.data.resolve("recordings").resolve(id.toString()));
		long land = context.computeOnClient(_ -> {
			replay.viewer().fly();
			ReplayCheck.go(replay, 200);
			replay.drive(null);
			replay.playback().go(200);
			replay.playback().pause();
			replay.viewer().visit(replay.viewer().players().getFirst().id());
			return ReplayCheck.digest(replay);
		});
		TestInput input = context.getInput();
		context.waitTicks(3);
		for (java.util.function.Function<net.minecraft.client.Options, net.minecraft.client.KeyMapping> key : List.<java.util.function.Function<net.minecraft.client.Options, net.minecraft.client.KeyMapping>>of(options -> options.keyAttack, options -> options.keyUse,
				options -> options.keyInventory, options -> options.keyChat, options -> options.keyCommand, options -> options.keyDrop, options -> options.keySwapOffhand, options -> options.keyPickItem, options -> options.keyAdvancements,
				options -> options.keyOtherPlayers, options -> options.keyTogglePerspective, options -> options.keyHotbarSlots[3], options -> options.keySpectatorHotbar)) {
			input.pressKey(key::apply);
			context.waitTicks(2);
			check(context.computeOnClient(game -> game.gui.screen()) == null, "a key opened " + context.computeOnClient(game -> game.gui.screen()));
		}
		input.holdKeyFor(options -> options.keyAttack, 15);
		context.runOnClient(game -> {
			// What a screen or another mod may do.
			game.getConnection().sendCommand("setblock ~ ~ ~ minecraft:stone");
			game.getConnection().sendChat("hello");
			game.gui.openChatScreen(net.minecraft.client.gui.components.ChatComponent.ChatMethod.MESSAGE);
			check(game.gui.screen() == null, "a chat");
			check(ReplayCheck.digest(replay) == land && game.options.getCameraType().isFirstPerson(), "the viewer changed the world");
			check(game.getConnection().getConnection().isConnected() || game.level != null, "still there");
		});
		// Flying, also while the world stands still.
		double[] from = context.computeOnClient(_ -> new double[] {replay.viewer().flight().x(), replay.viewer().flight().y(), replay.viewer().flight().z(), replay.viewer().flight().yaw(), replay.viewer().flight().speed()});
		input.holdKeyFor(options -> options.keyUp, 10);
		input.holdKeyFor(options -> options.keyJump, 10);
		context.runOnClient(WatchTest::turnsMouse);
		input.scroll(2);
		context.waitTicks(2);
		context.runOnClient(game -> {
			var flight = replay.viewer().flight();
			check(Math.hypot(flight.x() - from[0], flight.z() - from[2]) > 0.2 && flight.y() > from[1] + 0.2, "it does not fly");
			check(flight.yaw() != from[3] && flight.speed() > from[4], "it does not turn or get faster: " + flight.yaw() + " " + flight.speed());
			var camera = game.gameRenderer.mainCamera();
			check(camera.position().distanceTo(new net.minecraft.world.phys.Vec3(flight.x(), flight.y(), flight.z())) < 1e-3, "the camera is somewhere else");
			check(replay.time() == 200 && ReplayCheck.digest(replay) == land, "the world moved");
		});
		// Keys of the replay.
		input.pressKey(ReplayKeys.TICK_ON);
		context.waitTicks(2);
		check(context.computeOnClient(_ -> replay.time()) == 201, "one tick on");
		input.pressKey(ReplayKeys.TICK_BACK);
		input.pressKey(ReplayKeys.TICK_BACK);
		context.waitTicks(3);
		check(context.computeOnClient(_ -> replay.time() == 199 && replay.isShown()), "two ticks back");
		input.pressKey(ReplayKeys.PLAY);
		context.waitTicks(10);
		check(context.computeOnClient(_ -> replay.time()) > 199, "it plays");
		input.pressKey(ReplayKeys.PLAY);
		// The menu.
		context.runOnClient(game -> game.gui.setPauseScreen(false, false));
		context.waitTicks(2);
		context.takeScreenshot(ReplayTest.GRAPHICS + "-replay-menu");
		// The settings of the game, and back into this menu.
		var menu = context.computeOnClient(game -> game.gui.screen());
		context.clickScreenButton("teseract.replay.button.settings");
		context.waitTicks(2);
		check(context.computeOnClient(game -> game.gui.screen() instanceof net.minecraft.client.gui.screens.options.OptionsScreen), "the settings of the game do not open");
		context.clickScreenButton("gui.done");
		context.waitTicks(2);
		check(context.computeOnClient(game -> game.gui.screen() == menu), "the settings do not lead back to the menu");
		context.clickScreenButton("teseract.replay.button.players");
		context.waitTicks(2);
		context.takeScreenshot(ReplayTest.GRAPHICS + "-replay-players");
		context.clickScreenButton("teseract.replay.button.eyes");
		context.waitTicks(5);
		check(context.computeOnClient(game -> game.gui.screen() == null && replay.viewer().through() != null && game.getCameraEntity() != game.player), "through somebody's eyes");
		context.runOnClient(_ -> replay.viewer().fly());
		check(contents(core.data.resolve("recordings").resolve(id.toString())).equals(before), "the recording changed");
		say("a viewer who hits, uses, drops, chats and commands changes nothing, neither in the world nor in the files");
	}

	/** As the game does it when the mouse has moved. A window that is not in front, as in tests, gets no mouse. */
	private static void turnsMouse(Minecraft game) {
		try {
			var moved = net.minecraft.client.MouseHandler.class.getDeclaredField("accumulatedDX");
			moved.setAccessible(true);
			moved.setDouble(game.mouseHandler, 100);
			var turn = net.minecraft.client.MouseHandler.class.getDeclaredMethod("turnPlayer", double.class);
			turn.setAccessible(true);
			turn.invoke(game.mouseHandler, 0.05);
			moved.setDouble(game.mouseHandler, 0);
		} catch (ReflectiveOperationException e) {
			throw new AssertionError(e);
		}
	}

	private static String contents(Path folder) {
		try (var files = Files.walk(folder)) {
			StringBuilder all = new StringBuilder();
			for (Path one : files.filter(Files::isRegularFile).filter(file -> !file.toString().contains("jumps")).sorted().toList()) all.append(one.getFileName()).append(java.util.Arrays.hashCode(Files.readAllBytes(one))).append('\n');
			return all.toString();
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	// ---- again and again

	private static void again(ClientGameTestContext context, UUID id) {
		List<WeakReference<ClientLevel>> worlds = new ArrayList<>();
		List<WeakReference<Replay>> replays = new ArrayList<>();
		long[] memory = new long[21];
		double fade = context.computeOnClient(game -> game.options.chunkSectionFadeInTime().get());
		for (int i = 0; i <= 20; i++) {
			if (i > 0) {
				Replay replay = ReplayTest.open(context, id);
				worlds.add(new WeakReference<>(context.computeOnClient(game -> game.level)));
				replays.add(new WeakReference<>(replay));
				double time = i * 25;
				context.runOnClient(_ -> replay.playback().go(time));
				GameCore.until(context, "the moment", () -> context.computeOnClient(_ -> replay.isShown()));
				check(context.computeOnClient(game -> game.gameRenderer.gameRenderState().optionsRenderState.chunkSectionFadeInTime) == 0.0, "land fades in");
				check(context.computeOnClient(game -> game.options.chunkSectionFadeInTime().get()) == fade, "the setting of the user is another one meanwhile");
				ReplayTest.close(context);
			}
			context.waitTicks(3);
			System.gc();
			StandInCore.sleep(100);
			System.gc();
			memory[i] = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
		}
		long left = worlds.stream().filter(one -> one.get() != null).count(), open = replays.stream().filter(one -> one.get() != null).count();
		say("opened and closed 20 times: %d MB before, %d MB after 5, %d MB after 20; %d worlds and %d replays still in memory, %d threads", memory[0] >> 20, memory[5] >> 20, memory[20] >> 20, left, open, ReplayCheck.readers());
		check(context.computeOnClient(game -> game.options.chunkSectionFadeInTime().get()) == fade, "the setting is back");
		check(left <= 1 && open <= 1 && ReplayCheck.readers() == 0, "something is left over");
		check(memory[20] - memory[5] < 40L << 20, "it takes more memory each time");
	}

	// ---- where it can be opened from

	private static void opensFromAnywhere(ClientGameTestContext context) {
		try (RealCore core = new RealCore(context, "")) {
			Story story = ReplayTest.record(context, core, "places", _ -> context.waitTicks(60));
			// From the title screen, with the game's own buttons, in both languages.
			for (String language : List.of("ko_kr", "en_us")) {
				context.runOnClient(game -> {
					game.getLanguageManager().setSelected(language);
					game.options.languageCode = language;
					game.reloadResourcePacks();
				});
				GameCore.until(context, "the language", () -> context.computeOnClient(game -> game.gui.overlay() == null));
				context.setScreen(TitleScreen::new);
				context.takeScreenshot(ReplayTest.GRAPHICS + "-replay-title-" + language);
				context.clickScreenButton("teseract.replay.button.recordings");
				context.waitTicks(20);
				context.takeScreenshot(ReplayTest.GRAPHICS + "-replay-list-" + language);
			}
			context.setScreen(TitleScreen::new);
			// From a world: asked first, saved, left.
			TestSingleplayerContext world = context.worldBuilder().create();
			world.getConnection().waitForChunksRender();
			world.getServer().runCommand("setblock 1 -60 1 minecraft:gold_block");
			context.getInput().pressKey(RecordKeys.START);
			UUID running = context.computeOnClient(_ -> Recording.id());
			context.waitTicks(20);
			context.runOnClient(_ -> ReplayMenus.open(story.id(), null));
			context.waitForScreen(ConfirmScreen.class);
			context.takeScreenshot(ReplayTest.GRAPHICS + "-replay-leave");
			context.clickScreenButton("teseract.replay.leave.no");
			context.waitTicks(3);
			check(context.computeOnClient(game -> game.hasSingleplayerServer() && game.gui.screen() == null && Recording.id() != null), "nothing happened");
			Path saved = context.computeOnClient(game -> game.getSingleplayerServer().getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)).toAbsolutePath().normalize();
			context.runOnClient(_ -> ReplayMenus.open(story.id(), null));
			context.waitForScreen(ConfirmScreen.class);
			long[] left = {0};
			context.runOnClient(_ -> left[0] = System.currentTimeMillis());
			context.clickScreenButton("teseract.replay.leave.yes");
			GameCore.until(context, "the recording is shown", () -> context.computeOnClient(_ -> Replays.isOn() && Replays.current().isShown()));
			check(context.computeOnClient(game -> !game.hasSingleplayerServer() && game.gui.screen() == null && Core.play().place() == teseract.link.Facts.Place.REPLAY), "the replay is there and the world is gone");
			long written = saved.resolve("level.dat").toFile().lastModified();
			check(written >= left[0] - 1000, "the world was not saved: " + written + ", left at " + left[0]);
			GameCore.until(context, "the running recording was ended and saved", () -> core.ok("recording_info", "--recording_id", running.toString()).get("state").getAsString().equals("finished"));
			String status = core.ok("status").toString();
			check(status.contains(story.id().toString()), "the core does not know what is open: " + status);
			check(core.tool("recording_start").get("error").getAsString().equals("client_busy"), "nobody records a replay");
			check(core.tool("recording_delete", "--recording_id", story.id().toString()).get("error").getAsString().equals("in_use"), "an AI must not delete what is open");
			ReplayTest.close(context);
			otherVersion(context, core, running);
			say("opens from the title screen and out of a world, which is saved first; the core knows what is open");
		}
	}

	private static void otherVersion(ClientGameTestContext context, RealCore core, UUID id) {
		Path info = core.data.resolve("recordings").resolve(id.toString()).resolve("info.json");
		core.kill();
		try {
			Files.writeString(info, Files.readString(info).replaceAll("\"mc_version\"\\s*:\\s*\"26\\.4\\.1\"", "\"mc_version\": \"26.3.1\""));
		} catch (IOException e) {
			throw new AssertionError(e);
		}
		core.connected();
		var opened = context.computeOnClient(_ -> Replays.open(id, null));
		GameCore.until(context, "the refusal", opened::isDone);
		try {
			opened.join();
			throw new AssertionError("a recording of another version opened");
		} catch (CompletionException e) {
			CoreFailure failure = (CoreFailure) e.getCause();
			CoreTexts.Words words = CoreTexts.of(failure);
			check(failure.code().equals("version_mismatch") && words.message().getString().contains("26.3.1") && words.hint().getString().contains("26.3"), failure.code() + ": " + words);
			say("another version: \"%s %s\"", words.message().getString(), words.hint().getString());
		}
		check(context.computeOnClient(game -> game.level == null && Replays.current() == null), "nothing is open");
		context.runOnClient(_ -> ReplayMenus.open(id, null));
		context.waitTicks(20);
		context.takeScreenshot(ReplayTest.GRAPHICS + "-replay-version");
		context.setScreen(TitleScreen::new);
	}

	// ---- a core that goes away

	/** The core is ended by force in the middle. The next one goes on where it was. */
	private static void losesTheCore(ClientGameTestContext context) {
		try (RealCore core = new RealCore(context, "")) {
			Story story = ReplayTest.life(context, core);
			Replay replay = ReplayTest.open(context, story.id());
			TreeMap<Long, Truth> looks = ReplayTest.straight(context, replay, story);
			ReplayTest.close(context);
			Replay again = ReplayTest.open(context, story.id());
			context.runOnClient(_ -> {
				again.playback().go(50);
				again.playback().play(again);
			});
			context.waitTicks(20);
			core.killAndReturn();
			GameCore.until(context, "it plays on", () -> context.computeOnClient(_ -> again.time() > 200 && again.isShown()));
			ReplayTest.leaps(context, again, "after the core was killed", looks, 20);
			GameCore.until(context, "the new core knows what is open", () -> core.ok("status").toString().contains(story.id().toString()));
			ReplayTest.close(context);
		}
	}

	// ---- sounds

	private record Heard(long tick, String sound, double x, double y, double z, float volume, float pitch) {}

	/** The same sounds in the same ticks, however the moment was reached. */
	private static void hears(ClientGameTestContext context) {
		try (RealCore core = new RealCore(context, "")) {
			Story story = ReplayTest.life(context, core);
			Replay replay = ReplayTest.open(context, story.id());
			context.runOnClient(_ -> {
				List<Heard> all = new ArrayList<>();
				replay.viewer().look(new Viewer.Camera(0, -55, 0, 0, 30, 0, 70));
				replay.listen((sound, tick) -> {
					all.add(new Heard(tick, sound.getIdentifier().toString(), sound.getX(), sound.getY(), sound.getZ(), 0, 0));
					return true;
				});
				for (long tick = 0; tick < 500; tick++) ReplayCheck.go(replay, tick);
				List<Heard> straight = List.copyOf(all);
				int compared = 0;
				for (long from : new long[] {120, 260, 400}) {
					ReplayCheck.go(replay, 0);
					ReplayCheck.go(replay, from);
					all.clear();
					for (double time = from; time < from + 60; time += 0.35) ReplayCheck.go(replay, time);
					List<Heard> now = List.copyOf(all), before = straight.stream().filter(one -> one.tick > from && one.tick <= Math.ceil(from + 59.85)).toList();
					check(now.stream().filter(one -> one.tick <= from).toList().isEmpty(), "sounds from before");
					check(now.equals(before), "from " + from + ": " + now + "\nnot " + before);
					compared += now.size();
				}
				replay.listen(null);
				say("sounds: %d in 500 ticks, %d of them again after leaps in the same ticks and places; kinds: %d", straight.size(), compared, straight.stream().map(Heard::sound).distinct().count());
				check(compared > 5, "hardly a sound");
			});
			ReplayTest.close(context);
		}
	}

	// ---- beside the land

	/** A direction out of the land, and the turn that looks back. */
	private record Side(String name, int x, int z, float yaw) {}

	private static final List<Side> SIDES = List.of(new Side("east", 1, 0, 90), new Side("west", -1, 0, -90), new Side("south", 0, 1, 180), new Side("north", 0, -1, 0));

	private static Viewer.Camera besideLand(double[] middle, Side side, double far, double y, float pitch) {
		return new Viewer.Camera(side.x == 0 ? middle[0] + 7 : far, y, side.z == 0 ? middle[1] + 7 : far, side.yaw, pitch, 0, 70);
	}

	static double magenta(Picture picture) {
		return java.util.Arrays.stream(picture.pixels()).filter(one -> Math.min(one >> 16 & 255, one & 255) > (one >> 8 & 255) + 50).count() / (double) picture.pixels().length;
	}

	/** Towers and high floors all over the land. Later, at tick {@code changed}, a wall appears in the east of it. */
	static Story towers(ClientGameTestContext context, RealCore core, long[] changed) {
		return ReplayTest.record(context, core, "towers", world -> {
			net.minecraft.core.BlockPos at = context.computeOnClient(game -> game.player.blockPosition());
			world.getServer().runCommand("gamerule spawn_mobs false");
			world.getServer().runCommand("kill @e[type=!player]");
			String[] colors = {"red", "yellow", "blue", "white", "orange"};
			for (int i = -4; i <= 4; i++) {
				for (int j = -4; j <= 4; j++) {
					if (i == 0 && j == 0) continue;
					int x = at.getX() + i * 16, z = at.getZ() + j * 16, kind = Math.floorMod(i * 7 + j * 3, 5);
					world.getServer().runCommand("fill %d %d %d %d %d %d %s_wool".formatted(x, at.getY(), z, x + 3, at.getY() + 8 + kind * 6, z + 3, colors[kind]));
					world.getServer().runCommand("fill %d %d %d %d %d %d %s_wool".formatted(x, 285 + kind * 3, z, x + 9, 285 + kind * 3, z + 9, colors[kind]));
				}
			}
			context.waitTicks(30);
			changed[0] = context.computeOnClient(_ -> Recording.ticks());
			world.getServer().runCommand("fill %d %d %d %d %d %d magenta_concrete".formatted(at.getX() + 54, at.getY(), at.getZ() - 20, at.getX() + 54, at.getY() + 20, at.getZ() + 20));
			context.waitTicks(60);
		});
	}

	/**
	 * A step over the edge of the recorded land, and over that of the land that is drawn, one chunk before, changes nothing on the picture, on each side, at each height, over towers and in a usual land with hills. Farther out, nothing is missing that is there when the game leaves
	 * nothing out. And what changes in the land is seen from there.
	 */
	private static void seesTheLandFromOutside(ClientGameTestContext context) {
		boolean sodium = net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("sodium");
		try (RealCore core = new RealCore(context, "")) {
			List<String> wrong = new ArrayList<>();
			long[] changed = {0};
			Story towers = towers(context, core, changed);
			edge(context, towers, "towers", changed[0] + 30, new double[][] {{-50, 0}, {-20, 15}, {325, 45}, {-70, -25}}, sodium, wrong);
			UUID id;
			try (var world = context.worldBuilder().setUseConsistentSettings(false).adjustSettings(settings -> settings.setSeed("teseract")).create()) {
				GameCore.untilAllLand(context, world);
				context.waitTicks(40);
				context.getInput().pressKey(teseract.record.RecordKeys.START);
				id = context.computeOnClient(_ -> Recording.id());
				context.waitTicks(60);
				context.getInput().pressKey(teseract.record.RecordKeys.START);
			}
			GameCore.until(context, "the recording is saved", () -> core.ok("recording_info", "--recording_id", id.toString()).get("state").getAsString().equals("finished"));
			edge(context, new Story("hills", id, new TreeMap<>()), "hills", 40, new double[][] {{Double.NaN, 5}, {130, 25}}, sodium, wrong);

			// The camera stands still outside while something changes.
			Replay replay = ReplayTest.open(context, towers.id());
			double[] border = new double[4], middle = new double[2];
			borders(context, replay, changed[0] - 10, border, middle);
			Viewer.Camera still = besideLand(middle, SIDES.getFirst(), border[0] + 12, -40, 5);
			Picture before = picture(context, replay, changed[0] - 10, viewer -> viewer.look(still), "outside-before"), after = picture(context, replay, changed[0] + 20, viewer -> viewer.look(still), "outside-after");
			picture(context, replay, changed[0] + 20, viewer -> viewer.look(besideLand(middle, SIDES.get(2), border[2] - 30, -40, 5)), "outside-elsewhere");
			Picture again = picture(context, replay, changed[0] + 20, viewer -> viewer.look(still), "outside-again");
			ReplayTest.close(context);
			say("outside: a new wall takes %.1f%% of the picture of a camera that stands still beside the land, before it %.1f%%; %.3f%% differ from coming anew", 100 * magenta(after), 100 * magenta(before), 100 * after.difference(again));
			if (magenta(before) != 0 || magenta(after) < 0.02 || after.difference(again) > 0.005) wrong.add("a change is not seen from outside");
			check(wrong.isEmpty(), wrong.size() + " wrong: " + wrong);
		}
	}

	/** Where the land ends, to the east, west, south and north of the middle. */
	private static void borders(ClientGameTestContext context, Replay replay, double time, double[] border, double[] middle) {
		moment(context, replay, time);
		context.runOnClient(game -> {
			var self = ReplayCheck.self(replay);
			middle[0] = self.x();
			middle[1] = self.z();
			for (int i = 0; i < 4; i++) {
				Side side = SIDES.get(i);
				int x = net.minecraft.core.SectionPos.blockToSectionCoord(middle[0]), z = net.minecraft.core.SectionPos.blockToSectionCoord(middle[1]);
				while (game.level.getChunkSource().getChunk(x, z, false) != null) {
					x += side.x;
					z += side.z;
				}
				int out = side.x == 0 ? z : x;
				border[i] = side.x + side.z > 0 ? out * 16 : out * 16 + 16;
			}
		});
	}

	/** The game leaves nothing out that it takes for hidden. That is slow, but surely complete. */
	private static Picture whole(ClientGameTestContext context, Replay replay, double time, Viewer.Camera camera, String name) {
		context.runOnClient(game -> game.smartCull = false);
		Picture all = picture(context, replay, time, viewer -> viewer.look(camera), name);
		context.runOnClient(game -> game.smartCull = true);
		return all;
	}

	private static void edge(ClientGameTestContext context, Story story, String name, double time, double[][] heights, boolean sodium, List<String> wrong) {
		Replay replay = ReplayTest.open(context, story.id());
		double[] border = new double[4], middle = new double[2];
		borders(context, replay, time, border, middle);
		for (int i = 0; i < 4; i++) {
			Side side = SIDES.get(i);
			int way = side.x + side.z;
			double end = border[i];
			for (int step = 0; step < heights.length * 2; step++) {
				double[] height = heights[step / 2];
				double at = border[i] - step % 2 * way * 16;
				double y = !Double.isNaN(height[0]) ? height[0] : context.computeOnClient(game -> {
					double near = at - way * 3;
					return game.level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, (int) Math.floor(side.x == 0 ? middle[0] + 7 : near), (int) Math.floor(side.z == 0 ? middle[1] + 7 : near)) + 6.0;
				});
				Picture[] both = new Picture[2];
				double missing = 0;
				int[] sections = new int[2];
				double[] seconds = new double[2];
				for (int out = 0; out < 2; out++) {
					Viewer.Camera camera = besideLand(middle, side, at + way * (out == 0 ? -0.001 : 0.001), y, (float) height[1]);
					String file = "outside-%s-%s-%.0f%s-%s".formatted(name, side.name, y, at == end ? "" : "-drawn", out == 0 ? "in" : "out");
					long since = System.nanoTime();
					both[out] = picture(context, replay, time, viewer -> viewer.look(camera), file);
					seconds[out] = (System.nanoTime() - since) / 1e9;
					sections[out] = context.computeOnClient(game -> game.levelRenderer.visibleSections().size());
					missing = Math.max(missing, both[out].difference(whole(context, replay, time, camera, file + "-all")));
				}
				double apart = both[0].difference(both[1]);
				String told = "%s, %s, height %.0f: a step over the edge of the %s land changes %.3f%% of the picture, %.3f%% are missing, %d and %d pieces of land, %.1f and %.1f s, %d and %d colors".formatted(name, side.name, y, at == end ? "recorded" : "drawn", 100 * apart, 100 * missing, sections[0], sections[1], seconds[0], seconds[1], both[0].colors(), both[1].colors());
				say("outside: %s", told);
				// Among trees every pixel of a leaf is an edge, and the step may lead into a leaf. There only what is missing counts. Sodium rounds the edges of its pixels otherwise.
				if (!Double.isNaN(height[0]) && apart > (sodium ? 0.01 : 0.005) || missing > 0.0005) wrong.add(told);
			}
			for (double far : new double[] {8, 40}) {
				Viewer.Camera camera = besideLand(middle, side, end + way * far, name.equals("hills") ? 110 : -35, 10);
				Picture usual = picture(context, replay, time, viewer -> viewer.look(camera), "outside-%s-%s-far-%.0f".formatted(name, side.name, far));
				Picture all = whole(context, replay, time, camera, "outside-%s-%s-far-%.0f-all".formatted(name, side.name, far));
				String told = "%s, %.0f blocks beyond the %s: %.3f%% are missing, %d colors".formatted(name, far, side.name, 100 * usual.difference(all), usual.colors());
				say("outside: %s", told);
				if (usual.difference(all) > 0.0005 || usual.colors() < 100) wrong.add(told);
			}
		}
		ReplayTest.close(context);
	}

	/** The search for land begins anew. */
	private static void searchAnew(ClientGameTestContext context) {
		context.runOnClient(game -> {
			game.levelRenderer.sectionOcclusionGraph().invalidate();
			if (!net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("sodium")) return;
			try {
				Class<?> sodium = Class.forName("net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer");
				sodium.getMethod("scheduleTerrainUpdate").invoke(sodium.getMethod("instance").invoke(null));
			} catch (ReflectiveOperationException e) {
				throw new AssertionError(e);
			}
		});
	}

	/** A picture right after somebody has moved: the search for that is still in a line behind the building of land, and the water is still being sorted for it. */
	private static void neverWaitsForBuilders(ClientGameTestContext context) {
		try (RealCore core = new RealCore(context, "")) {
			int[] at = new int[3];
			Story story = ReplayTest.record(context, core, "held", world -> {
				net.minecraft.core.BlockPos player = context.computeOnClient(game -> game.player.blockPosition());
				at[0] = (player.getX() >> 4) * 16 + 32;
				at[1] = -64;
				at[2] = (player.getZ() >> 4) * 16;
				String[] colors = {"red", "lime", "blue", "yellow", "magenta", "cyan"};
				// Panes of all colors, one behind the other from north to south. Which one is the nearest is not the same from both ends.
				for (int i = 0; i < 6; i++) world.getServer().runCommand("fill %d %d %d %d %d %d %s_stained_glass".formatted(at[0] + 2, at[1] + 5, at[2] + 2 + i * 2, at[0] + 13, at[1] + 13, at[2] + 2 + i * 2, colors[i]));
				context.waitTicks(40);
			});
			// In the same row of land as the glass, at its north end and at its south end.
			Viewer.Camera north = new Viewer.Camera(at[0] - 6, at[1] + 9, at[2] + 0.5, -80, 0, 0, 70), south = new Viewer.Camera(at[0] - 6, at[1] + 9, at[2] + 15.5, -100, 0, 0, 70), far = new Viewer.Camera(at[0] - 60, at[1] + 40, at[2] + 60, -140, 20, 0, 70);
			firstPicture(context, story.id(), north);
			Replay replay = ReplayTest.open(context, story.id());
			picture(context, replay, 10, viewer -> viewer.look(north), "held-north");
			Slow.sort = 400;
			Picture late = after(context, replay, 10, viewer -> viewer.look(new Viewer.Camera(north.x(), north.y(), north.z() + 1.2, north.yaw(), 0, 0, 70)), viewer -> viewer.look(south), "held-south");
			Slow.sort = 0;
			Picture right = picture(context, replay, 10, viewer -> viewer.look(south), "held-south-again");
			double apart = late.difference(right);
			Picture there = picture(context, replay, 10, viewer -> viewer.look(north), "held-north-again");

			context.runOnClient(_ -> FrameWatch.after = Slow::frameEnded);
			Slow.stuck.set(0);
			long since = System.nanoTime();
			after(context, replay, 10, viewer -> {
				Slow.hold();
				viewer.look(far);
			}, viewer -> viewer.look(north), "held-behind");
			double held = (System.nanoTime() - since) / 1e9;
			context.runOnClient(_ -> FrameWatch.after = null);

			// Beside a mod that has taken that place, pictures are as before, and do not wait for what never comes. One block is too little for the game to search again by itself.
			picture(context, replay, 10, viewer -> viewer.look(far), "held-far");
			Slow.unhooked = true;
			since = System.nanoTime();
			picture(context, replay, 10, viewer -> viewer.look(new Viewer.Camera(far.x() + 1, far.y(), far.z(), far.yaw(), far.pitch(), 0, 70)), "held-unhooked");
			double unhooked = (System.nanoTime() - since) / 1e9;
			Slow.unhooked = false;
			// Sodium searches in its own way.
			if (!net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("sodium")) searchFails(context, replay, north, there);
			ReplayTest.close(context);
			say("held: glass that was still being sorted for the camera before: %.3f%% of the picture is wrong; with all builders held until there are more frames, a picture came after %.1f s and %d of them had to be let go; without the place in the game after %.1f s",
					100 * apart, held, Slow.stuck.get(), unhooked);
			check(apart == 0, "the glass is in the order of the camera before");
			check(Slow.stuck.get() == 0, "the render thread waits for builders that wait for it");
			check(unhooked < 10, "a picture waits for a search that nobody begins");
		} finally {
			Slow.sort = 0;
			Slow.unhooked = Slow.fails = false;
			Slow.first.set(0);
		}
	}

	/**
	 * The first pieces of land take long, as in a game that has just started, and until then there is nothing but sky. Nothing changes there meanwhile: a piece that changes while it is built is waited for anyway. The same with
	 * a Sodium that has other names inside.
	 */
	private static void firstPicture(ClientGameTestContext context, UUID id, Viewer.Camera camera) {
		boolean sodium = net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("sodium");
		for (String other : sodium ? List.of("", "the threads that build", "everything") : List.of("")) {
			Slow.first.set(8);
			Corner.Hidden hidden = context.computeOnClient(_ -> Corner.hide());
			// Like a preview, which wants its picture as soon as the recording is open: every frame in between may be the one that helps.
			CompletableFuture<Picture> asked = context.computeOnClient(_ -> Replays.open(id, null).thenCompose(one -> {
				if (!other.isEmpty()) ReplayCheck.unknownSodium(other.equals("everything"));
				return ReplayCheck.picture(one, 0, viewer -> viewer.look(camera));
			}));
			GameCore.until(context, "the first picture", asked::isDone);
			context.runOnClient(_ -> hidden.close());
			Replay replay = context.computeOnClient(_ -> Replays.current());
			Picture first = asked.join();
			first.save(PICTURES.resolve("held-first.png"));
			Slow.first.set(0);
			GameCore.until(context, "the first pieces of land", () -> Slow.waiting.get() == 0);
			context.waitTicks(20);
			picture(context, replay, 0, viewer -> viewer.look(new Viewer.Camera(camera.x() + 40, camera.y() + 20, camera.z(), 180, 30, 0, 70)), "held-elsewhere");
			Picture later = picture(context, replay, 0, viewer -> viewer.look(camera), "held-first-again");
			double wrong = first.difference(later);
			say("held: %.3f%% of the first picture is wrong when the first pieces of land take long%s", 100 * wrong, other.isEmpty() ? "" : ", with a Sodium that has other names for " + other);
			int below = later.pixels()[later.pixels().length - later.width() / 2];
			check((below >> 8 & 255) > (below & 255), "there is no grass on the picture to compare with");
			check(wrong == 0, "the first picture came before its land");
			ReplayTest.close(context);
		}
	}

	/** While the search for land ends with an error, there is no picture, but the game goes on. */
	private static void searchFails(ClientGameTestContext context, Replay replay, Viewer.Camera camera, Picture right) {
		Slow.fails = true;
		Corner.Hidden hidden = context.computeOnClient(_ -> Corner.hide());
		CompletableFuture<Picture> asked = context.computeOnClient(_ -> ReplayCheck.picture(replay, 10, viewer -> viewer.look(camera)));
		context.waitTicks(40);
		boolean early = asked.isDone();
		Slow.fails = false;
		GameCore.until(context, "the picture after the error", asked::isDone);
		context.runOnClient(_ -> hidden.close());
		double apart = asked.join().difference(right);
		long told;
		try (var lines = Files.lines(Path.of("logs", "latest.log"))) {
			told = lines.filter(line -> line.contains("The search for the land that can be seen has failed")).count();
		} catch (IOException e) {
			throw new AssertionError(e);
		}
		say("held: while the search for land fails there is %s picture, after that %.3f%% of it is wrong; the log tells it %d times", early ? "a" : "no", 100 * apart, told);
		check(!early && apart == 0, "a picture counts although the search for its land has failed");
		check(told == 1, "the log tells " + told + " times that the search has failed");
	}

	private static Picture after(ClientGameTestContext context, Replay replay, double time, java.util.function.Consumer<Viewer> before, java.util.function.Consumer<Viewer> view, String name) {
		Corner.Hidden hidden = context.computeOnClient(_ -> Corner.hide());
		CompletableFuture<Picture> asked = context.computeOnClient(_ -> ReplayCheck.picture(replay, time, before, view));
		GameCore.until(context, "the picture " + name, asked::isDone);
		context.runOnClient(_ -> hidden.close());
		asked.join().save(PICTURES.resolve(name + ".png"));
		return asked.join();
	}

	/** On a busy computer, where the search for land and its building take long and end in any order, each picture has what a search from exactly there finds. */
	private static void waitsForTheSearch(ClientGameTestContext context) {
		try (RealCore core = new RealCore(context, "")) {
			UUID id;
			int distance = context.computeOnClient(game -> game.options.renderDistance().get());
			context.runOnClient(game -> game.options.renderDistance().set(8));
			try (var world = context.worldBuilder().setUseConsistentSettings(false).adjustSettings(settings -> settings.setSeed("teseract")).create()) {
				GameCore.untilAllLand(context, world);
				world.getServer().runCommand("kill @e[type=!player]");
				context.waitTicks(40);
				context.getInput().pressKey(teseract.record.RecordKeys.START);
				id = context.computeOnClient(_ -> Recording.id());
				context.waitTicks(60);
				context.getInput().pressKey(teseract.record.RecordKeys.START);
			}
			GameCore.until(context, "the recording is saved", () -> core.ok("recording_info", "--recording_id", id.toString()).get("state").getAsString().equals("finished"));
			Replay replay = ReplayTest.open(context, id);
			double[] border = new double[4], middle = new double[2];
			borders(context, replay, 40, border, middle);
			java.util.Random dice = new java.util.Random(4);
			int count = 0, late = 0, holes = 0, lateOut = 0, holesOut = 0;
			double most = 0;
			for (int place = 0; place < 8; place++) {
				boolean out = place % 2 == 1;
				double x = middle[0] + (dice.nextDouble() - 0.5) * 120, z = middle[1] + (dice.nextDouble() - 0.5) * 120;
				if (out) x = place % 4 == 1 ? border[0] + 4 + dice.nextInt(40) : border[1] - 4 - dice.nextInt(40);
				double fx = x, fz = z;
				double y = out ? 70 + dice.nextInt(60) : context.computeOnClient(game -> (double) game.level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, (int) Math.floor(fx), (int) Math.floor(fz))) + 2 + dice.nextInt(12);
				float yaw = out ? (place % 4 == 1 ? 90 : -90) + dice.nextInt(60) - 30 : dice.nextInt(360), pitch = out ? dice.nextInt(30) : dice.nextInt(40) - 10;
				for (int step = 0; step < 6; step++) {
					// A flight, a few blocks for each picture.
					Viewer.Camera camera = new Viewer.Camera(x + step * 2.7 * (place % 3 - 1), y + step * 1.3, z + step * 2.1 * (place % 5 - 2), yaw + step * 3, pitch, 0, 70);
					Slow.search = place % 3 * 60;
					Slow.build = place % 4 * 12;
					String name = "search-%d-%d".formatted(place, step);
					Picture usual = picture(context, replay, 40, viewer -> viewer.look(camera), name);
					int first = context.computeOnClient(game -> game.levelRenderer.visibleSections().size());
					Slow.search = Slow.build = 0;
					searchAnew(context);
					Picture again = picture(context, replay, 40, viewer -> viewer.look(camera), name + "-again");
					int second = context.computeOnClient(game -> game.levelRenderer.visibleSections().size());
					Picture all = whole(context, replay, 40, camera, name + "-all");
					int third = context.computeOnClient(game -> game.levelRenderer.visibleSections().size());
					count++;
					double apart = usual.difference(again), missing = again.difference(all);
					if (apart > 0 || missing > 0) say("search: %s, %s: %.3f%% change with a new search, %.3f%% are missing then; %d, %d and %d pieces of land", name, out ? "outside" : "inside", 100 * apart, 100 * missing, first, second, third);
					most = Math.max(most, apart);
					if (apart > 0) if (out) lateOut++; else late++;
					if (missing > 0) if (out) holesOut++; else holes++;
				}
			}
			ReplayTest.close(context);
			context.runOnClient(game -> game.options.renderDistance().set(distance));
			say("search: of %d pictures, %d inside and %d outside were not what a new search gives, at most %.3f%%; in %d inside and %d outside the search itself leaves something out", count, late, lateOut, 100 * most, holes, holesOut);
			check(late + lateOut == 0, "pictures with an old search");
			check(holesOut == 0, "from outside land is missing");
		} finally {
			Slow.search = Slow.build = 0;
		}
	}

	/**
	 * What of the land the last frame lacks, worked out from the blocks and not from the game's own search: each piece within sight that has something in it and all neighbors around it. From beside the land the game leaves nothing out, so
	 * all of these have to be there. Also how much there is.
	 */
	private static int[] lacking(Minecraft game) {
		var camera = game.gameRenderer.mainCamera();
		var from = net.minecraft.core.SectionPos.of(camera.position());
		int far = game.options.getEffectiveRenderDistance(), missing = 0, all = 0;
		java.util.Set<Long> built = new java.util.HashSet<>();
		for (var one : game.levelRenderer.visibleSections()) if (one.sectionMesh.get() != net.minecraft.client.renderer.chunk.CompiledSectionMesh.UNCOMPILED) built.add(one.getSectionNode());
		for (int x = from.x() - far; x <= from.x() + far; x++) {
			for (int z = from.z() - far; z <= from.z() + far; z++) {
				if (!net.minecraft.server.level.ChunkTrackingView.isInViewDistance(from.x(), from.z(), far, x, z) || !isInTheMiddle(game, x, z)) continue;
				var chunk = game.level.getChunkSource().getChunk(x, z, false);
				for (int i = 0; i < chunk.getSections().length; i++) {
					int y = chunk.getSectionYFromSectionIndex(i);
					var box = new net.minecraft.world.phys.AABB(x * 16, y * 16, z * 16, x * 16 + 16, y * 16 + 16, z * 16 + 16);
					if (chunk.getSections()[i].hasOnlyAir() || Math.abs(y - from.y()) > far || !camera.getCullFrustum().isVisible(box)) continue;
					all++;
					if (!built.contains(net.minecraft.core.SectionPos.asLong(x, y, z))) missing++;
				}
			}
		}
		return new int[] {missing, all};
	}

	private static boolean isInTheMiddle(Minecraft game, int x, int z) {
		for (int i = -1; i <= 1; i++) for (int j = -1; j <= 1; j++) if (!game.level.getChunkSource().hasChunk(x + i, z + j)) return false;
		return true;
	}

	/** The picture at the very moment when it counts as complete, and what it lacks then. */
	private static Picture taken(ClientGameTestContext context, Replay replay, double time, Viewer.Camera camera, String name, int[] lacking) {
		context.runOnClient(game -> ReplayCheck.taken = () -> {
			int[] now = lacking(game);
			lacking[0] = now[0];
			lacking[1] = now[1];
		});
		Picture picture = picture(context, replay, time, viewer -> viewer.look(camera), name);
		context.runOnClient(_ -> ReplayCheck.taken = null);
		return picture;
	}

	/**
	 * Back in time and far out of the land at once, so that a new world is built and seen from there first, while the search for land and its building take long, in any order, or stand in a line behind other work. The first picture that
	 * counts has all of the land.
	 */
	private static void leapsOutOfTheLand(ClientGameTestContext context) {
		boolean sodium = net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("sodium");
		try (RealCore core = new RealCore(context, "")) {
			UUID id;
			try (var world = context.worldBuilder().setUseConsistentSettings(false).adjustSettings(settings -> settings.setSeed("teseract")).create()) {
				GameCore.untilAllLand(context, world);
				world.getServer().runCommand("kill @e[type=!player]");
				context.waitTicks(20);
				context.getInput().pressKey(teseract.record.RecordKeys.START);
				id = context.computeOnClient(_ -> Recording.id());
				context.waitTicks(40);
				context.getInput().pressKey(teseract.record.RecordKeys.START);
			}
			GameCore.until(context, "the recording is saved", () -> core.ok("recording_info", "--recording_id", id.toString()).get("state").getAsString().equals("finished"));
			Replay replay = ReplayTest.open(context, id);
			double[] border = new double[4], middle = new double[2];
			borders(context, replay, 20, border, middle);
			Viewer.Camera near = new Viewer.Camera(middle[0], 110, middle[1], -45, 20, 0, 70);
			context.runOnClient(_ -> FrameWatch.after = Slow::frameEnded);
			java.util.Random dice = new java.util.Random(7);
			int wrong = 0, lacks = 0, least = Integer.MAX_VALUE, tries = 4 * 5 * Integer.getInteger("teseract.test.rounds", 1);
			double longest = 0;
			for (int i = 0; i < tries; i++) {
				Side side = SIDES.get(i / 5 % 4);
				Viewer.Camera far = besideLand(middle, side, border[SIDES.indexOf(side)] + (side.x + side.z) * (30 + dice.nextInt(20)), 100, 30);
				int kind = i % 5;
				picture(context, replay, 20, viewer -> viewer.look(near), "leap-near");
				context.waitTicks(dice.nextInt(4));
				Slow.search = kind == 1 || kind == 3 ? 20 + dice.nextInt(80) : 0;
				Slow.build = kind == 2 || kind == 3 ? 20 + dice.nextInt(40) : 0;
				if (kind == 4) context.runOnClient(_ -> Slow.hold());
				int[] lacking = new int[2];
				long since = System.nanoTime();
				Picture first = taken(context, replay, 0, far, "leap-%s-%d".formatted(side.name, kind), lacking);
				longest = Math.max(longest, (System.nanoTime() - since) / 1e9);
				Slow.search = Slow.build = 0;
				searchAnew(context);
				Picture again = picture(context, replay, 0, viewer -> viewer.look(far), "leap-%s-%d-again".formatted(side.name, kind));
				double apart = first.difference(again);
				least = Math.min(least, lacking[1]);
				if (apart > 0) wrong++;
				if (!sodium && lacking[0] > 0) lacks++;
				if (apart > 0 || !sodium && lacking[0] > 0) say("leap: %s, kind %d: %.3f%% change afterwards, %d of %d pieces are missing", side.name, kind, 100 * apart, lacking[0], lacking[1]);
			}
			context.runOnClient(_ -> FrameWatch.after = null);
			ReplayTest.close(context);
			say("leap: of %d pictures right after a leap back and out of the land, %d changed afterwards and %d lacked land%s; at least %d pieces of land belonged on each; the longest took %.1f s", tries, wrong, lacks, sodium ? " (not looked at with Sodium)" : "", least, longest);
			check(wrong == 0 && lacks == 0, "pictures without all of their land");
			check(least > 0, "there was no land to miss");
		} finally {
			Slow.search = Slow.build = 0;
		}
	}

	/**
	 * A recording that begins while the land is still coming, as when somebody presses the key right after joining, or on a busy computer. The first moment shows the land that was there then, without waiting for more, and a later one shows
	 * more. It looks like a picture that came too early, but it is what was recorded.
	 */
	private static void beginsBeforeItsLand(ClientGameTestContext context) {
		boolean sodium = net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("sodium");
		try (RealCore core = new RealCore(context, "")) {
			UUID id;
			int then, later, waited;
			Slow.land = true;
			try (var world = context.worldBuilder().create()) {
				GameCore.until(context, "some of the land", () -> context.computeOnClient(game -> game.level.getChunkSource().getLoadedChunksCount() >= 60));
				context.getInput().pressKey(teseract.record.RecordKeys.START);
				id = context.computeOnClient(_ -> Recording.id());
				then = context.computeOnClient(game -> game.level.getChunkSource().getLoadedChunksCount());
				GameCore.untilAllLand(context, world);
				later = context.computeOnClient(game -> game.level.getChunkSource().getLoadedChunksCount());
				context.waitTicks(5);
				waited = context.computeOnClient(game -> game.level.getChunkSource().getLoadedChunksCount());
				context.waitTicks(20);
				context.getInput().pressKey(teseract.record.RecordKeys.START);
			} finally {
				Slow.land = false;
			}
			GameCore.until(context, "the recording is saved", () -> core.ok("recording_info", "--recording_id", id.toString()).get("state").getAsString().equals("finished"));
			Replay replay = ReplayTest.open(context, id);
			double last = context.computeOnClient(_ -> replay.last());
			double[] border = new double[4], middle = new double[2];
			borders(context, replay, last, border, middle);
			Viewer.Camera far = besideLand(middle, SIDES.getFirst(), border[0] + 20, -30, 30);
			int[] first = new int[2], end = new int[2];
			picture(context, replay, last, viewer -> viewer.look(far), "late-before");
			long since = System.nanoTime();
			Picture early = taken(context, replay, 0, far, "late-first", first);
			double seconds = (System.nanoTime() - since) / 1e9;
			int there = context.computeOnClient(game -> game.level.getChunkSource().getLoadedChunksCount());
			Picture full = taken(context, replay, last, far, "late-last", end);
			ReplayTest.close(context);
			say("late: %d chunks were there when the recording began and %d when all had come (%d a little later); the replay has %d at its first moment. From outside %d pieces of land belong on the first picture and %d on the last one, %s are missing; the first one came after %.1f s; %.1f%% of the two differ",
					then, later, waited, there, first[1], end[1], sodium ? "nobody can tell with Sodium how many" : first[0] + " and " + end[0], seconds, 100 * early.difference(full));
			check(later == waited && then < later, "not all land was waited for, or it was there from the beginning");
			check(there >= then && there < later, "the replay begins with other land than the recording");
			check(first[1] < end[1] && early.difference(full) > 0.02, "the land that came later cannot be seen");
			check(sodium || first[0] == 0 && end[0] == 0, "land is missing that was recorded");
			check(seconds < 10, "a picture waits for land that is not in the recording");
		} finally {
			Slow.land = false;
		}
	}

	// ---- Sodium and Iris

	private static void withShaders(ClientGameTestContext context) {
		boolean inUse;
		try {
			Class<?> iris = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
			inUse = (boolean) iris.getMethod("isShaderPackInUse").invoke(iris.getMethod("getInstance").invoke(null));
		} catch (ReflectiveOperationException e) {
			throw new AssertionError(e);
		}
		check(inUse, "the shader pack is not in use");
		try (RealCore core = new RealCore(context, "")) {
			Story story = ReplayTest.life(context, core);
			Replay replay = ReplayTest.open(context, story.id());
			TreeMap<Long, Truth> looks = ReplayTest.straight(context, replay, story);
			ReplayTest.leaps(context, replay, "with Sodium and Iris", looks, 30);
			pictures(context, replay);
			UUID me = context.computeOnClient(_ -> replay.viewer().players().getFirst().id());
			picture(context, replay, 330, viewer -> viewer.through(me), "shaders-eyes");
			tables(context);
			ReplayTest.close(context);
			say("Sodium and Iris with a shader pack: open, play, leap, look and close work");
		}
	}

	/** Whatever sizes follow each other, Iris never has a picture in mind that is gone. It had, took new ones for it, and videos had black pictures. */
	private static void tables(ClientGameTestContext context) {
		if (!ReplayTest.GRAPHICS.equals("vulkan")) return;
		context.runOnClient(game -> {
			Tables.changed = Tables.gone = Tables.wrong = 0;
			ExportCheck.sizes(game, 40);
		});
		int changed = context.computeOnClient(_ -> Tables.changed), gone = context.computeOnClient(_ -> Tables.gone), wrong = context.computeOnClient(_ -> Tables.wrong);
		say("%d places in the tables of Iris got a new picture, %d still had one that was gone, and %d times Iris took that for the new one", changed, gone, wrong);
		check(changed > 100, "no new pictures");
		check(gone == 0 && wrong == 0, "Iris has pictures in mind that are gone");
	}

	// ---- resource packs of a server

	static int inUse(Minecraft game) {
		return ((PacksInUse) game.getDownloadedPackSource()).teseract$inUse().size();
	}

	private static void usesPacks(ClientGameTestContext context) {
		try (RealCore core = new RealCore(context, "")) {
			long[] second = {0};
			Set<String> before = packFolders();
			Story story = ReplayTest.record(context, core, "packs", _ -> {
				Path one = RecordTest.pack(core.data, "one"), two = RecordTest.pack(core.data, "two");
				context.waitTicks(20);
				context.runOnClient(game -> {
					game.getDownloadedPackSource().allowServerPacks();
					game.getDownloadedPackSource().pushLocalPack(UUID.randomUUID(), one);
				});
				GameCore.until(context, "the first pack", () -> context.computeOnClient(game -> game.gui.overlay() == null && inUse(game) == 1));
				context.waitTicks(20);
				context.runOnClient(game -> game.getDownloadedPackSource().pushLocalPack(UUID.randomUUID(), two));
				GameCore.until(context, "the second pack", () -> context.computeOnClient(game -> game.gui.overlay() == null && inUse(game) == 2));
				context.waitTicks(20);
				second[0] = context.computeOnClient(_ -> Recording.ticks());
			});
			GameCore.until(context, "the packs are gone with the world", () -> context.computeOnClient(game -> game.gui.overlay() == null && inUse(game) == 0));
			Replay replay = ReplayTest.open(context, story.id());
			for (int round = 0; round < 2; round++) {
				moment(context, replay, 5);
				check(context.computeOnClient(WatchTest::inUse) == 0, "no pack at first");
				moment(context, replay, second[0] - 2);
				check(context.computeOnClient(WatchTest::inUse) == 2, "both packs at the end");
				check(packFolders().size() == before.size() + 2, "a folder and its lock: " + packFolders());
			}
			ReplayTest.close(context);
			GameCore.until(context, "the packs are gone again", () -> context.computeOnClient(game -> game.gui.overlay() == null && inUse(game) == 0));
			GameCore.until(context, "their files too", () -> packFolders().equals(before));
			say("packs: two server packs come from the core, are in use exactly when they were, and are gone afterwards");
		}
	}

	/** Those of open recordings in the Teseract folder, and nothing lies in the folder of the system. */
	static Set<String> packFolders() {
		String[] names = new java.io.File(System.getProperty("java.io.tmpdir")).list((_, name) -> name.startsWith("teseract-packs-"));
		check(names == null || names.length == 0, "packs in the folder of the system");
		names = teseract.core.DataFolder.find().resolve("open-packs").toFile().list();
		return Set.of(names == null ? new String[0] : names);
	}

	static void moment(ClientGameTestContext context, Replay replay, double time) {
		context.runOnClient(_ -> {
			replay.drive((one, _) -> one.show(time));
			replay.show(time);
		});
		GameCore.until(context, "the moment " + time, () -> context.computeOnClient(_ -> replay.isShown()));
	}

	// ---- together with a hidden game

	/** Tells the core how to start another game like this one, without what only the development needs. */
	static void tellHow(ClientGameTestContext context, String... more) {
		context.runOnClient(_ -> tellHow(more));
		context.waitTicks(20);
	}

	/** As if this game had been started just now: the core takes the one that was started last, and other tests have started games since. {@code more} is for the hidden game only; names that begin with {@code teseract.} do not reach it. */
	static void tellHow(String... more) {
		ToCore.Launch told = teseract.core.LaunchCheck.ofThisGame(ReplayTest.GRAPHICS);
		List<String> jvm = new ArrayList<>(told.jvmArgs().stream().filter(arg -> !arg.startsWith("-Dfabric.dli.") && !arg.startsWith("-Dfabric.client.gametest") && !arg.startsWith("-Dteseract.")).toList());
		WorkerTest.development().forEach((name, value) -> jvm.add("-D" + name + "=" + value));
		jvm.addAll(List.of(more));
		Core.client().send(new ToCore.LaunchProfile(new ToCore.Launch(told.java(), jvm, told.classPath(), told.mainClass(), told.gameArgs(), told.gameDir(), System.currentTimeMillis())));
	}

	/** Wants a picture of a recording, which starts a hidden game that opens it. Making the picture itself is not a part of this. */
	private static JsonObject wantsPicture(ClientGameTestContext context, RealCore core, UUID recording) {
		String scene = core.ok("scene_create", "--recording_id", recording.toString()).get("id").getAsString();
		return core.tool("preview_frames", "--scene_id", scene, "--t", "0", "--out", core.data.resolveSibling("previews").toString());
	}

	private static List<Long> starts(ClientGameTestContext context, UUID id) {
		var facts = context.computeOnClient(_ -> Core.client().openReplay(id));
		GameCore.until(context, "the facts", facts::isDone);
		return facts.join().startTicks();
	}

	/** Lets the user's game make many restart points, all in their order. The first ones need the beginning of the recording, the ninth stands alone. Closes the replay. */
	private static List<Long> manyStarts(ClientGameTestContext context, RealCore core, Replay open, UUID id) {
		ReplayTest.close(context);
		try {
			Files.delete(core.data.resolve("recordings").resolve(id.toString()).resolve("jumps.tsr"));
		} catch (IOException e) {
			throw new AssertionError(e);
		}
		ReplayCheck.apart(30);
		Replay replay = ReplayTest.open(context, id);
		for (long tick = 0; tick < open.last(); tick += 20) {
			long to = tick;
			context.runOnClient(_ -> ReplayCheck.go(replay, to));
			context.waitTicks(3);
		}
		ReplayCheck.apart(1_000_000);
		GameCore.until(context, "many restart points", () -> starts(context, id).size() >= 12);
		context.waitTicks(40);
		ReplayTest.close(context);
		return starts(context, id);
	}

	private static void sharesWithAHiddenGame(ClientGameTestContext context) {
		try (RealCore core = new RealCore(context, "")) {
			Story first = ReplayTest.record(context, core, "first", _ -> context.waitTicks(40));
			tellHow(context);
			say("hidden: the wish for a picture was answered with %s", wantsPicture(context, core, first.id()));
			check(!core.ok("status").getAsJsonObject("background_games").getAsJsonArray("games").isEmpty(), "no hidden game is there");
			// Only the hidden game makes any here.
			teseract.record.PointCheck.every(1_000_000);
			ReplayCheck.apart(1_000_000);
			Story story = ReplayTest.record(context, core, "both", world -> {
				RecordTest.live(context, world.getServer(), world.getConnection());
				for (int i = 0; i < 7; i++) {
					world.getServer().runCommand("execute at @p run summon minecraft:cow ~3 ~ ~" + i);
					context.getInput().lookAt(i * 50F, 10);
					context.getInput().holdKeyFor(options -> options.keyUp, 100);
				}
			});
			// Before the user's game opens it: while a person is at a recording, hidden games rest.
			long since = System.nanoTime();
			GameCore.until(context, "restart points", () -> starts(context, story.id()).size() >= 3);
			List<Long> starts = starts(context, story.id());
			say("hidden: a hidden game played the recording and made restart points: %s, seen after %d ms", starts, (System.nanoTime() - since) / 1_000_000);
			Replay replay = ReplayTest.open(context, story.id());
			TreeMap<Long, Truth> looks = ReplayTest.straight(context, replay, story);
			String status = core.ok("status").toString();
			check(status.split(story.id().toString(), -1).length > 2, "both games have it open: " + status);
			// Opened anew, as somebody does who comes back.
			ReplayTest.close(context);
			Replay again = ReplayTest.open(context, story.id());
			ReplayTest.leaps(context, again, "both, with restart points", looks, 60);
			HarmTest.damagedStarts(context, core, story.id(), looks, manyStarts(context, core, again, story.id()));
		} finally {
			teseract.record.PointCheck.every(0);
			ReplayCheck.apart(0);
		}
	}
}
