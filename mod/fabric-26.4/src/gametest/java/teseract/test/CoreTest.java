package teseract.test;

import com.google.gson.JsonObject;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import javax.imageio.ImageIO;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import teseract.core.Core;
import teseract.core.CoreProgram;
import teseract.core.Corner;
import teseract.link.Actor;
import teseract.link.CoreClient;
import teseract.link.Facts;
import teseract.link.RecordingEvent;
import teseract.link.RecordingOutbox;

/** The real game with the stand-in core: starting, joining, dying, refusing, and what the player sees of it. */
public final class CoreTest implements FabricClientGameTest {
	private static final Logger LOG = LoggerFactory.getLogger("teseract-test");
	private static final String GRAPHICS = System.getProperty("teseract.graphics", "vulkan");

	@Override
	public void runTest(ClientGameTestContext context) {
		if (Only.leavesOut(CoreTest.class)) return;
		startsAndJoins(context);
		survivesTheDeathOfTheCore(context);
		showsWhatTheCoreRefuses(context);
		showsThatTheCoreCannotStart(context);
		drawsTheCorner(context);
	}

	private static void check(boolean fine, String what) {
		if (!fine) throw new AssertionError(what);
	}

	private static List<String> corner(ClientGameTestContext context) {
		return context.computeOnClient(_ -> Corner.texts());
	}

	private static void startsAndJoins(ClientGameTestContext context) {
		try (GameCore core = GameCore.start(context, "joins", "")) {
			JsonObject hello = core.await("hello", heard -> heard.what().equals("connected")).head();
			check(hello.get("role").getAsString().equals("main") && hello.get("mc_version").getAsString().equals("26.4.1")
					&& hello.get("adapter").getAsString().equals("fabric-26.4") && hello.get("core_version").getAsString().equals("0.1.0"), hello.toString());
			JsonObject profile = core.await("how the game was started", heard -> heard.is("launch_profile")).head().getAsJsonObject("profile");
			String text = profile.toString();
			check(profile.get("login_args_removed").getAsInt() == 0, "the core had to remove something");
			long started = profile.get("started_at").getAsLong(), up = ProcessHandle.current().info().startInstant().orElseThrow().toEpochMilli();
			check(Math.abs(started - up) < 10_000, "started at " + started + ", not " + up);
			// The test game has this name.
			check(!text.contains("TeseractTest") && !text.toLowerCase(Locale.ROOT).contains("accesstoken"), "login data in " + text);
			check(text.contains("\"--graphicsBackend\",\"" + GRAPHICS.toUpperCase(Locale.ROOT) + "\""), "graphics in " + text);
			core.await("the menu", heard -> heard.is("game_state") && heard.head().get("place").getAsString().equals("menu"));
			check(core.core.heard("game_state").size() <= 2, "the state is not repeated while nothing happens");
			check(corner(context).isEmpty(), "nothing to say: " + corner(context));
			check(!core.ask("{\"type\": \"close_recording\", \"by\": \"human\"}").has("error"), "nothing to close is fine");
		}
	}

	private static void survivesTheDeathOfTheCore(ClientGameTestContext context) {
		try (GameCore core = GameCore.start(context, "dies", "{\"ack_every\": 5}"); TestSingleplayerContext world = context.worldBuilder().create()) {
			world.getConnection().waitForChunksRender();
			core.await("the world", heard -> heard.is("game_state") && heard.head().get("place").getAsString().equals("world"));
			UUID id = UUID.randomUUID();
			List<String> trouble = new ArrayList<>();
			RecordingOutbox out = Core.client().record(id, new RecordingOutbox.Listener() {
				@Override
				public void full() {
					trouble.add("full");
				}

				@Override
				public void ended(Facts.RecordingState state) {
					trouble.add("ended " + state);
				}
			});
			long[] slowest = new long[1];
			int[] tick = new int[1];
			context.runOnClient(_ -> {
				out.add(new RecordingEvent.Started(null, Facts.WorldKind.SINGLEPLAYER, null, Instant.now(), Actor.HUMAN), 0);
				out.add(new RecordingEvent.StartState(0), new byte[14 << 20], 0);
			});
			for (int i = 0; i < 200; i++) {
				context.runOnClient(_ -> {
					long before = System.nanoTime();
					out.add(new RecordingEvent.Packets(tick[0], tick[0]), new byte[20_000], tick[0]);
					slowest[0] = Math.max(slowest[0], System.nanoTime() - before);
					tick[0]++;
				});
				context.waitTick();
				if (i == 60 || i == 130) core.kill();
			}
			context.runOnClient(_ -> out.add(new RecordingEvent.Stopped(200, Actor.HUMAN, true), 200));
			core.until("the recording is safe", out::isDone);
			long whole = core.core.heard("recording").stream().filter(heard -> heard.head().get("event").getAsString().equals("packets")).map(heard -> heard.head().get("from_tick").getAsInt()).distinct().count();
			check(whole == 200, whole + " of 200 ticks");
			check(trouble.isEmpty(), trouble.toString());
			check(!java.nio.file.Files.exists(core.core.out.resolve("recording-" + id + ".recovered")), "it was not broken off");
			long started = core.core.count(heard -> heard.what().equals("started"));
			check(started == 3, "the core was started " + started + " times");
			core.until("the game is connected", () -> Core.client().isConnected());
			check(corner(context).isEmpty(), "a core that comes back at once is not worth a word: " + corner(context));
			LOG.info("RESULT {} core killed twice while recording, 200 of 200 ticks, slowest add {} ms", GRAPHICS, slowest[0] / 1e6);
		}
	}

	private static void showsWhatTheCoreRefuses(ClientGameTestContext context) {
		try (GameCore core = GameCore.prepare(context, "refuses", "{\"version\": \"0.9.0\", \"protocol_min\": 3, \"protocol_max\": 4}")) {
			core.until("the game shows why", () -> corner(context).size() == 2);
			check(corner(context).getFirst().contains("0.9.0") && Core.client().state() == CoreClient.State.REFUSED, corner(context).toString());
			// The game goes on.
			context.waitTicks(20);
			shot(context, "refused");
		}
		// The note goes a moment after the connection is there, when the game's thread hears of it.
		GameCore.until(context, "the problem is solved", () -> corner(context).isEmpty());
	}

	private static void showsThatTheCoreCannotStart(ClientGameTestContext context) {
		try (GameCore core = GameCore.start(context, "cannot-start", "")) {
			System.setProperty(CoreProgram.COMMAND, "/there/is/nothing/here");
			core.kill();
			Core.client().retryNow();
			core.until("the game shows why", () -> corner(context).size() == 2 && corner(context).getFirst().equals("The Teseract program could not be started."));
			for (String language : List.of("ko_kr", "en_us")) {
				context.runOnClient(client -> {
					client.getLanguageManager().setSelected(language);
					client.options.languageCode = language;
					client.reloadResourcePacks();
				});
				GameCore.until(context, "the language", () -> context.computeOnClient(client -> client.gui.overlay() == null));
				check(corner(context).getFirst().contains(language.equals("ko_kr") ? "켜지 못했어요" : "could not be started"), corner(context).toString());
				shot(context, "cannot-start-" + language);
			}
		}
		// The note goes a moment after the connection is there, when the game's thread hears of it.
		GameCore.until(context, "the problem is solved", () -> corner(context).isEmpty());
	}

	/** The corner is on the screen, and it can be left out of a picture. */
	private static void drawsTheCorner(ClientGameTestContext context) {
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			world.getServer().runCommand("tick freeze");
			world.getServer().runCommand("time set 6000");
			world.getConnection().waitForChunksRender();
			context.waitTicks(200);
			int before = red(shot(context, "corner-none"));
			context.runOnClient(_ -> {
				Corner.mark("test", Component.literal("녹화 중"), 0xD03030);
				Corner.note(Component.literal("AI(claude-code)가 녹화를 시작했어요"));
			});
			int shown = red(shot(context, "corner-shown"));
			Corner.Hidden[] hidden = new Corner.Hidden[1];
			context.runOnClient(_ -> hidden[0] = Corner.hide());
			int left = red(shot(context, "corner-left-out"));
			context.runOnClient(_ -> hidden[0].close());
			int again = red(shot(context, "corner-again"));
			check(before == 0 && left == 0 && shown >= 20 && again == shown, "red points: " + before + " " + shown + " " + left + " " + again);
			context.runOnClient(_ -> Corner.unmark("test"));
			GameCore.until(context, "the note goes away", () -> corner(context).isEmpty());
		}
	}

	private static Path shot(ClientGameTestContext context, String name) {
		return context.takeScreenshot(TestScreenshotOptions.of(GRAPHICS + "-" + name).disableCounterPrefix());
	}

	/** How many points in the upper left corner have the color of the mark. */
	private static int red(Path picture) {
		try {
			BufferedImage image = ImageIO.read(picture.toFile());
			int count = 0;
			for (int y = 0; y < 60; y++) for (int x = 0; x < 60; x++) if ((image.getRGB(x, y) & 0xFFFFFF) == 0xD03030) count++;
			return count;
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}
}
