package teseract.test;

import static com.mojang.blaze3d.platform.InputConstants.*;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.gui.screens.ConfirmScreen;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import teseract.editor.EditorHands;
import teseract.editor.Studio;
import teseract.editor.model.Kind;
import teseract.record.RecordKeys;
import teseract.record.Recording;

/**
 * Walks through a first video as somebody does who knows other programs and has skipped the guide, with everything that such a person tries first. It decides nothing: it takes a picture at each step, in the
 * order of their numbers, for people to look at. Only by name: {@code -Ponly=FirstUse.walk}.
 */
public final class FirstUse implements FabricClientGameTest {
	private static final Logger LOG = LoggerFactory.getLogger("teseract-test");
	private static final Path PICTURES = CameraTest.PICTURES.resolve("first-use");

	private EditorHands hands;
	private int number;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!Only.names(FirstUse.class, "walk")) return;
		hands = new EditorHands(context);
		hands.expectsTrouble = true;
		try (RealCore core = new RealCore(context, "show_onboarding = true\n" + Film.setting())) {
			EditorTest.language(context, "ko_kr");
			context.getInput().resizeWindow(1920, 1080);
			walk(context);
			if (hands.isOpen()) context.runOnClient(_ -> EditorHands.close());
			context.waitTicks(5);
		} finally {
			EditorTest.language(context, "en_us");
		}
	}

	private void shot(ClientGameTestContext context, String name) {
		EditorTest.shot(context, PICTURES.resolve(String.format(Locale.ROOT, "%02d-%s.png", ++number, name)));
		LOG.info("RESULT {} first use {} {}: {}", ReplayTest.GRAPHICS, number, name, hands.isOpen() ? hands.look(studio -> "view " + studio.view() + ", at " + studio.clock().time() + ", playing " + studio.clock().isPlaying() + ", note " + studio.note() + ", picked " + studio.picks().keys().size() + " " + studio.picks().track() + ", keyframes " + (studio.scene() == null ? null : studio.scene().tracks().stream().map(one -> one.kind() + " " + one.keys().size()).toList())) : "no editor");
	}

	private void walk(ClientGameTestContext context) {
		TestSingleplayerContext world = context.worldBuilder().create();
		world.getConnection().waitForChunksRender(false, 2400);
		context.waitTicks(60);
		shot(context, "world");
		context.getInput().pressKey(RecordKeys.START);
		context.getInput().holdKey(options -> options.keyUp);
		for (int i = 0; i < 240; i++) {
			context.getInput().lookAt((float) (30 * Math.sin(i / 40.0)), 8);
			context.waitTick();
		}
		context.getInput().releaseKey(options -> options.keyUp);
		UUID recording = context.computeOnClient(_ -> Recording.id());
		context.getInput().pressKey(RecordKeys.START);
		context.waitTicks(30);
		shot(context, "recorded");
		hands.press(KEY_F6);
		hands.until("the list", hands::isAtRecordings);
		hands.ready();
		hands.until("it is saved", () -> hands.recordings().stream().anyMatch(one -> one.id().equals(recording) && one.state() == teseract.link.Facts.RecordingState.FINISHED));
		shot(context, "list");
		float[] card = hands.spot(recording.toString());
		hands.clickAt(card[0] + card[2] / 2, card[1] + card[3] / 2, 1);
		hands.clickAt(card[0] + card[2] / 2, card[1] + card[3] / 2, 1);
		context.waitTicks(10);
		shot(context, "opened-with-two-clicks");
		if (context.computeOnClient(game -> !(game.gui.screen() instanceof ConfirmScreen)) && !hands.isOpen()) hands.click("open");
		GameCore.until(context, "the question about the world", () -> context.computeOnClient(game -> game.gui.screen() instanceof ConfirmScreen));
		shot(context, "question");
		context.clickScreenButton("teseract.replay.leave.yes");
		hands.until("the editor", hands::isOpen);
		hands.shown();
		context.waitTicks(20);
		shot(context, "editor");
		// After other tests in the same game it is over already.
		if (hands.has("guide/skip")) hands.click("guide/skip");
		context.waitTicks(10);
		shot(context, "without-guide");

		// Looking around, as in the game: the keys without holding anything, the wheel, a click.
		int[] box = hands.pictureBox();
		hands.to(box[0] + box[2] / 2.0, box[1] + box[3] / 2.0);
		context.waitTicks(20);
		context.getInput().holdKey(KEY_W);
		context.waitTicks(20);
		context.getInput().releaseKey(KEY_W);
		shot(context, "keys-without-holding");
		context.getInput().scroll(3);
		context.waitTicks(10);
		shot(context, "wheel-over-picture");
		hands.clickAt(box[0] + box[2] / 2.0, box[1] + box[3] / 2.0, 1);
		context.waitTicks(10);
		shot(context, "click-on-picture");
		hands.fly(150, 40, KEY_S, 20);
		context.waitTicks(10);
		shot(context, "flown");

		// The first keyframe on the row, the second and the third at other moments.
		String camera = hands.scene().first(Kind.CAMERA).id().toString();
		hands.click(camera + "/add");
		context.waitTicks(30);
		shot(context, "first-keyframe");
		float[] lanes = hands.lanes();
		hands.clickAt(hands.ruler(5)[0], lanes[3] + lanes[5] / 2, 1);
		context.waitTicks(10);
		shot(context, "click-into-the-row");
		hands.go(5);
		hands.fly(-200, 0, KEY_W, 25);
		hands.click(camera + "/add");
		context.waitTicks(30);
		shot(context, "second-keyframe");
		hands.go(9);
		hands.fly(-200, 0, KEY_W, 25);
		hands.click(camera + "/add");
		context.waitTicks(30);
		shot(context, "third-keyframe");
		hands.press(KEY_HOME);
		hands.press(KEY_SPACE);
		context.waitTicks(40);
		shot(context, "plays");
		hands.press(KEY_SPACE);
		hands.look(studio -> {
			studio.seeFree();
			return 0;
		});
		hands.fly(60, 60, KEY_S, 25);
		shot(context, "from-outside");

		// Slow at the end. First the camera, with the last keyframe picked, then the world.
		hands.look(studio -> {
			studio.seeScene();
			return 0;
		});
		UUID last = Objects.requireNonNull(hands.scene().first(Kind.CAMERA)).keys().getLast().id();
		float[] at = hands.key(last);
		hands.clickAt(at[0], at[1], 1);
		context.waitTicks(10);
		shot(context, "last-picked");
		hands.go(7);
		hands.click("addtrack");
		context.waitTicks(10);
		shot(context, "add-track");
		hands.click("kindSPEED");
		hands.until("a row for the speed", () -> hands.scene().first(Kind.SPEED) != null && !hands.scene().first(Kind.SPEED).keys().isEmpty());
		context.waitTicks(20);
		shot(context, "speed-added");
		float[] field = hands.field("v0");
		hands.clickAt(field[0] + field[2] / 2, field[1] + field[3] / 2, 1);
		hands.command(KEY_A);
		hands.type("0.3");
		hands.press(KEY_RETURN);
		context.waitTicks(20);
		shot(context, "speed-is-slow-everywhere");

		// The video.
		hands.click("video");
		context.waitTicks(20);
		shot(context, "video-window");
		hands.click("start");
		context.waitTicks(60);
		shot(context, "video-runs");
		hands.until("the editor is back", hands::isOpen);
		GameCore.until(context, "the video is done", 180, () -> hands.isOpen() && hands.names().stream().anyMatch(one -> one.startsWith("show") || one.endsWith("/show")));
		context.waitTicks(20);
		shot(context, "video-done");
	}
}
