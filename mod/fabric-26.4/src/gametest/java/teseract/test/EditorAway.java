package teseract.test;

import static com.mojang.blaze3d.platform.InputConstants.*;
import static teseract.test.EditorTest.check;
import static teseract.test.EditorTest.say;
import static teseract.test.EditorTest.shot;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import teseract.core.Corner;
import teseract.editor.EditorHands;
import teseract.editor.EditorScreen;
import teseract.editor.Studio;
import teseract.editor.model.Keys;
import teseract.editor.model.Keys.Action;
import teseract.replay.ReplayCheck.Picture;

/** Out of the editor and back to the same place: into the settings of the game, and into the recording without the editor. A part of {@link EditorTest}. */
final class EditorAway {
	private final ClientGameTestContext context;
	private final EditorHands hands;
	private final RealCore core;
	private final Path pictures;

	EditorAway(ClientGameTestContext context, EditorHands hands, RealCore core, Path pictures) {
		this.context = context;
		this.hands = hands;
		this.core = core;
		this.pictures = pictures;
	}

	/** All that has to be as before. */
	private record Place(UUID scene, double time, Set<UUID> picks, Studio.View view, String window, boolean compact) {}

	private Place place() {
		return new Place(hands.scene().id(), hands.look(studio -> studio.clock().time()), hands.look(studio -> Set.copyOf(studio.picks().keys())), hands.look(Studio::view), context.computeOnClient(game -> game.gui.screen() instanceof EditorScreen screen ? String.valueOf(screen.window()) : "no editor"), EditorScreen.isCompact());
	}

	private double angle() {
		return context.computeOnClient(game -> (double) game.gameRenderer.mainCamera().getFov());
	}

	private void returned(Place before, String after) {
		hands.until("the editor after " + after, hands::isOpen);
		hands.shown();
		check(place().equals(before), "after " + after + ": " + place() + ", not " + before);
	}

	/** What the editor shows, without what is around it. */
	private Picture seen(String name) {
		hands.shown();
		var box = hands.picture();
		// Away from the buttons, whose tips lie over the picture.
		hands.to(box.x() + box.w() / 2.0, box.y() + box.h() / 2.0);
		context.waitTicks(10);
		Path file = pictures.resolve(name + ".png");
		shot(context, file);
		var image = CameraTest.read(file);
		int w = box.w() - 4, h = box.h() - 4;
		return new Picture(w, h, image.getRGB(box.x() + 2, box.y() + 2, w, h, null, 0, w));
	}

	/** A scene with a camera of its own angle, in the middle of it, with a keyframe picked. */
	private void begin() {
		if (hands.look(studio -> studio.view() != Studio.View.SCENE)) context.runOnClient(_ -> EditorHands.studio().seeScene());
		for (int t : new int[] {1, 5}) {
			hands.go(t);
			hands.fly(t * 12, 20, KEY_W, 8);
			hands.click("put");
			hands.settled();
		}
		context.runOnClient(_ -> {
			EditorHands.studio().seeScene();
			EditorHands.studio().go(3);
		});
		hands.shown();
	}

	// ---- the settings of the game

	void settings() {
		begin();
		context.runOnClient(_ -> EditorHands.studio().pickAll());
		context.waitTicks(2);
		Set<UUID> picked = hands.look(studio -> Set.copyOf(studio.picks().keys()));
		check(!picked.isEmpty(), "nothing is picked");
		// Escape gives up what is picked first, so the way with the mouse.
		Place before = place();
		Picture usual = seen("settings-before");
		hands.click("menu");
		context.waitTicks(3);
		shot(context, pictures.resolve("settings-menu.png"));
		hands.press(KEY_ESCAPE);
		open(before);
		shot(context, pictures.resolve("settings-open.png"));
		back(before, "Escape");
		open(before);
		context.clickScreenButton("gui.done");
		returned(before, "Done");
		pages(before);

		// How far one sees. The scene's camera has the angle of the scene, whatever the game's is.
		int fov = context.computeOnClient(game -> game.options.fov().get());
		double scene = angle();
		open(before);
		context.runOnClient(game -> game.options.fov().set(110));
		context.waitTicks(5);
		check(Math.abs(angle() - scene) < 0.01, "the angle of the settings gets into the scene: " + angle() + ", not " + scene);
		back(before, "another angle of view");
		check(usual.difference(seen("settings-fov")) < 0.01, "the angle of the settings gets into the picture of the scene");
		context.runOnClient(_ -> EditorHands.studio().seeFree());
		context.waitTicks(3);
		double free = angle();
		Place flying = place();
		open(flying);
		context.waitTicks(5);
		double shown = angle();
		back(flying, "the free camera");
		check(Math.abs(free - scene) < 0.01 && Math.abs(shown - 110) < 0.01 && Math.abs(angle() - scene) < 0.01, "the free camera: " + free + " in the editor, " + shown + " behind the settings, " + angle() + " afterwards");
		context.runOnClient(game -> {
			game.options.fov().set(fov);
			EditorHands.studio().seeScene();
		});

		// How far the land goes, and what fades. Both stay as the user wants them.
		int distance = context.computeOnClient(game -> game.options.renderDistance().get());
		double fade = context.computeOnClient(game -> game.options.chunkSectionFadeInTime().get());
		open(before);
		context.runOnClient(game -> {
			game.options.renderDistance().set(4);
			game.options.chunkSectionFadeInTime().set(1.5);
		});
		context.waitTicks(20);
		back(before, "less land");
		double less = usual.difference(seen("settings-near"));
		check(context.computeOnClient(game -> game.options.renderDistance().get()) == 4 && context.computeOnClient(game -> game.options.chunkSectionFadeInTime().get()) == 1.5, "a setting went back by itself");
		check(context.computeOnClient(game -> game.gameRenderer.gameRenderState().optionsRenderState.chunkSectionFadeInTime) == 0, "land fades in while a recording is drawn");
		open(before);
		context.runOnClient(game -> game.options.renderDistance().set(distance));
		back(before, "more land");
		double again = usual.difference(seen("settings-far"));
		context.runOnClient(game -> game.options.chunkSectionFadeInTime().set(fade));
		say("settings: with a distance of 4 instead of %d %.1f%% of the picture change, back again %.3f%%", distance, 100 * less, 100 * again);
		check(less > 0.01 && again < 0.01, "the distance");

		// Another pack, and another language, which load everything anew.
		open(before);
		packs(true);
		back(before, "another pack");
		seen("settings-pack");
		open(before);
		packs(false);
		back(before, "the usual packs");
		double packs = usual.difference(seen("settings-unpacked"));
		String language = context.computeOnClient(game -> game.getLanguageManager().getSelected());
		open(before);
		EditorTest.language(context, language.equals("ko_kr") ? "en_us" : "ko_kr");
		back(before, "another language");
		seen("settings-language");
		open(before);
		EditorTest.language(context, language);
		back(before, "the usual language");
		double words = usual.difference(seen("settings-language-back"));
		say("settings: %.3f%% of the picture differ after another pack and back, %.3f%% after another language", 100 * packs, 100 * words);
		check(packs < 0.01 && words < 0.01, "a reload leaves something behind");
		shaders(before, usual);
		check(context.computeOnClient(game -> game.gui.screen().isInputCaptured()), "the game listens to keys of the editor, and an O opens the list of friends");
		say("settings: each page of the game's settings leads back to the scene, the moment, what was picked and the layout");
	}

	private void open(Place before) {
		hands.click("menu");
		hands.item(context.computeOnClient(_ -> EditorHands.settingsItem()));
		hands.until("the settings of the game", () -> context.computeOnClient(game -> game.gui.screen() instanceof OptionsScreen));
		context.waitTicks(2);
	}

	private void back(Place before, String after) {
		hands.press(KEY_ESCAPE);
		returned(before, after);
	}

	/** Every page can be opened and left. */
	private void pages(Place before) {
		open(before);
		List<String> all = new ArrayList<>();
		for (String page : List.of("options.skinCustomisation", "options.sounds", "options.video", "options.controls", "options.language", "options.chat", "options.resourcepack", "options.accessibility", "options.online")) {
			context.clickScreenButton(page);
			context.waitTicks(4);
			String name = context.computeOnClient(game -> String.valueOf(game.gui.screen().getClass().getSimpleName()));
			check(!name.equals("OptionsScreen"), page + " does not open");
			all.add(name);
			if (page.equals("options.video")) shot(context, pictures.resolve("settings-video.png"));
			hands.press(KEY_ESCAPE);
			hands.until("back from " + page, () -> context.computeOnClient(game -> game.gui.screen() instanceof OptionsScreen && game.gui.overlay() == null));
		}
		back(before, "all pages");
		say("settings: opened and left %s", all);
	}

	/** As the page for packs does it. */
	private void packs(boolean other) {
		context.runOnClient(game -> {
			var all = game.getResourcePackRepository();
			List<String> now = new ArrayList<>(all.getSelectedIds());
			if (other) now.add("high_contrast");
			else now.remove("high_contrast");
			all.setSelected(now);
			game.options.updateResourcePacks(all);
		});
		context.waitTicks(3);
		GameCore.until(context, "the packs", () -> context.computeOnClient(game -> game.gui.overlay() == null));
		check(context.computeOnClient(game -> game.getResourcePackRepository().getSelectedIds().contains("high_contrast")) == other, "the pack was not chosen");
	}

	/** With -Pshaders: the pack is turned off and on again, as the page of Iris does it. */
	private void shaders(Place before, Picture usual) {
		if (!FabricLoader.getInstance().isModLoaded("iris")) {
			say("settings: a shader pack turned off and on: NOT CHECKED without -Pshaders");
			return;
		}
		open(before);
		pack(false);
		back(before, "no shader pack");
		double off = usual.difference(seen("settings-shaders-off"));
		open(before);
		pack(true);
		back(before, "the shader pack");
		double on = usual.difference(seen("settings-shaders-on"));
		say("settings: without the shader pack %.0f%% of the picture change, with it again %.3f%%", 100 * off, 100 * on);
		check(off > 0.5 && on < 0.02, "the shader pack");
	}

	private void pack(boolean on) {
		context.runOnClient(_ -> {
			try {
				Class<?> api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
				Object config = api.getMethod("getConfig").invoke(api.getMethod("getInstance").invoke(null));
				Class.forName("net.irisshaders.iris.api.v0.IrisApiConfig").getMethod("setShadersEnabledAndApply", boolean.class).invoke(config, on);
			} catch (ReflectiveOperationException e) {
				throw new AssertionError(e);
			}
		});
		context.waitTicks(10);
	}

	// ---- the recording without the editor

	private double[] flight() {
		return context.computeOnClient(_ -> {
			var flight = EditorHands.studio().replay().viewer().flight();
			return new double[] {flight.x(), flight.y(), flight.z(), flight.yaw(), flight.pitch(), flight.speed()};
		});
	}

	private boolean plays() {
		return hands.look(studio -> studio.clock().isPlaying());
	}

	private Picture whole() {
		Path file = pictures.resolve("inside-now.png");
		shot(context, file);
		return read(file);
	}

	private static Picture read(Path file) {
		var image = CameraTest.read(file);
		return new Picture(image.getWidth(), image.getHeight(), image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth()));
	}

	void inside() {
		begin();
		Place before = place();
		double time = before.time;

		// In and out: whoever does not move finds all as it was.
		hands.press(KEY_F1);
		check(hands.isInside(), "F1 does not lead into the recording");
		check(context.computeOnClient(_ -> Corner.hasWord()), "nobody says how to come back");
		shot(context, pictures.resolve("inside-word.png"));
		hands.press(KEY_F1);
		returned(before, "F1 twice");
		hands.press(KEY_F1);
		hands.press(KEY_ESCAPE);
		returned(before, "F1 and Escape");
		check(!context.computeOnClient(_ -> Corner.hasWord()), "the word stays in the editor");

		// Looking around, flying, faster.
		hands.press(KEY_F1);
		double[] from = flight();
		hands.look(200, 100);
		double[] turned = flight();
		check(Math.abs(turned[3] - from[3]) > 1 && Math.abs(turned[4] - from[4]) > 0.5, "the mouse does not turn the camera: " + Arrays.toString(from) + " " + Arrays.toString(turned));
		context.getInput().holdKey(options -> options.keyUp);
		for (int i = 0; i < 10; i++) {
			context.waitTick();
			EditorHands.pause(10);
		}
		context.getInput().releaseKey(options -> options.keyUp);
		double[] flown = flight();
		check(Math.hypot(flown[0] - turned[0], flown[2] - turned[2]) > 0.3, "the keys do not fly: " + Arrays.toString(turned) + " " + Arrays.toString(flown));
		context.getInput().scroll(2);
		context.waitTicks(2);
		check(flight()[5] > flown[5] * 1.3, "the wheel does not change the speed: " + flight()[5]);
		check(hands.look(studio -> studio.clock().time()) == time && !plays(), "the time went on by itself");
		check(Math.abs(angle() - context.computeOnClient(game -> game.options.fov().get())) < 0.01, "the angle of view is not that of the game: " + angle());

		// A picture has nothing on it, though a word was just there.
		check(context.computeOnClient(_ -> Corner.hasWord()), "nobody says how fast it is");
		File folder = context.computeOnClient(game -> game.gameDirectory.toPath().resolve("screenshots").toFile());
		Set<String> old = Set.of(Objects.requireNonNullElse(folder.list(), new String[0]));
		hands.press(KEY_F2);
		String[] file = {null};
		hands.until("the picture", () -> (file[0] = Arrays.stream(Objects.requireNonNullElse(folder.list(), new String[0])).filter(one -> !old.contains(one)).findFirst().orElse(null)) != null);
		hands.until("a word about it", () -> context.computeOnClient(_ -> Corner.hasWord()));
		// First the one with the word, which is there for only a few seconds.
		long said = System.nanoTime();
		Picture with = whole();
		double late = (System.nanoTime() - said) / 1e9;
		boolean still = context.computeOnClient(_ -> Corner.hasWord());
		// Written on another thread.
		EditorHands.pause(500);
		Picture taken = read(folder.toPath().resolve(file[0]));
		context.runOnClient(_ -> Corner.word(null));
		context.waitTicks(3);
		Picture without = whole();
		taken.save(pictures.resolve("inside-taken.png"));
		say("inside: a picture with F2 differs in %.3f%% from the world alone, which differs in %.3f%% from one with a word on it", 100 * taken.difference(without), 100 * with.difference(without));
		say("inside: the picture with the word took %.1f s, and the word was %s", late, still ? "still there" : "gone by then");
		check(with.difference(without) > 0.001 && taken.difference(without) < 0.0005, "something of ours is on the picture");

		// Time, with the keys of the editor. Space flies up.
		hands.press(KEY_L);
		check(plays(), "L does not play");
		hands.press(KEY_SPACE);
		check(plays() && hands.isInside(), "Space is for flying");
		hands.press(KEY_F1);
		hands.until("the editor", hands::isOpen);
		check(plays() && hands.look(Studio::view) == Studio.View.FREE, "it still plays, seen from where somebody flew: " + hands.look(Studio::view));
		hands.press(KEY_F1);
		context.waitTicks(10);
		check(plays(), "it stops when the editor goes");
		hands.press(KEY_K);
		check(!plays(), "K does not pause");
		double stopped = hands.look(studio -> studio.clock().time());
		hands.press(KEY_RIGHT);
		check(hands.look(studio -> studio.clock().time()) > stopped, "the arrow does not go on by a picture");
		// Whoever flies puts a camera down, hears of it, and flies on.
		int steps = hands.scene().history().size() + 1;
		double[] there = flight();
		context.runOnClient(_ -> Corner.word(null));
		hands.press(KEY_C);
		hands.until("the camera is put down", () -> hands.scene().history().size() == steps);
		hands.until("a word about it", () -> context.computeOnClient(_ -> Corner.hasWord()));
		shot(context, pictures.resolve("inside-camera.png"));
		double when = hands.look(studio -> studio.clock().time());
		var kept = Objects.requireNonNull(hands.scene().first(teseract.editor.model.Kind.CAMERA).at(when), "no keyframe at the playhead").value();
		for (int i = 0; i < 3; i++) check(Math.abs(kept.get(i) - there[i]) < 0.01, "it is where somebody flew: " + kept + " " + Arrays.toString(there));
		context.waitTicks(10);
		check(hands.isInside() && Arrays.equals(there, flight()) && hands.look(Studio::view) == Studio.View.FREE, "the flight goes on");
		hands.press(KEY_DELETE);
		hands.press(KEY_ESCAPE);
		hands.until("the editor", hands::isOpen);
		hands.shown();
		check(hands.scene().history().size() == steps, "something was edited in there");
		check(Arrays.equals(there, flight()) && hands.look(Studio::view) == Studio.View.FREE, "the camera is not where somebody flew");

		// With a window open, and with another key.
		hands.window("keys");
		shot(context, pictures.resolve("inside-keys.png"));
		hands.press(KEY_F1);
		check(hands.isInside(), "a window is in the way");
		hands.press(KEY_F1);
		hands.until("the editor", hands::isOpen);
		check("keys".equals(place().window), "the window is gone");
		hands.press(KEY_ESCAPE);
		context.runOnClient(_ -> EditorHands.keys().set(Action.HIDE, new Keys.Combo(KEY_H, false, false)));
		hands.press(KEY_F1);
		check(hands.isOpen(), "the old key still works");
		hands.press(KEY_H);
		check(hands.isInside(), "the new key does not work");
		hands.press(KEY_F1);
		check(hands.isInside() && context.computeOnClient(game -> !game.gui.hud.isHidden()), "F1 does something of its own in there");
		hands.press(KEY_H);
		hands.until("the editor", hands::isOpen);
		context.runOnClient(_ -> EditorHands.keys().reset(Action.HIDE));

		// A video that wants the game asks first, also here.
		hands.press(KEY_F1);
		String scene = hands.scene().id().toString();
		var order = TestScene.json("{\"scene_ids\": [\"" + scene + "\"], \"settings\": " + ExportTest.settings(320, 180, 20, "png_sequence", "") + "}");
		var asked = context.computeOnClient(_ -> teseract.core.Core.client().tool("export_start", order));
		GameCore.until(context, "the order", asked::isDone);
		String job = asked.join().getAsJsonObject().getAsJsonArray("items").get(0).getAsJsonObject().get("job_id").getAsString();
		hands.until("the question", () -> hands.isOpen() && hands.has("ask/no"));
		shot(context, pictures.resolve("inside-asked.png"));
		check(!hands.look(studio -> studio.replay().viewer().showsNames()) && context.computeOnClient(_ -> !Corner.hasWord()), "it is not quite out of the recording");
		hands.click("ask/no");
		hands.until("the question is gone", () -> !hands.has("ask/no"));
		// The same while somebody is in the settings: the question waits.
		core.tool("export_cancel", "--job_id", job);
		Place now = place();
		open(now);
		asked = context.computeOnClient(_ -> teseract.core.Core.client().tool("export_start", order));
		GameCore.until(context, "the order", asked::isDone);
		job = asked.join().getAsJsonObject().getAsJsonArray("items").get(0).getAsJsonObject().get("job_id").getAsString();
		for (int i = 0; i < 60; i++) {
			context.waitTick();
			EditorHands.pause(20);
			check(context.computeOnClient(game -> game.gui.screen() instanceof OptionsScreen), "a video throws somebody out of the settings");
		}
		hands.press(KEY_ESCAPE);
		hands.until("the question", () -> hands.isOpen() && hands.has("ask/no"));
		hands.click("ask/no");
		hands.until("the question is gone", () -> !hands.has("ask/no"));
		say("inside: a video that needs this game asks first; from the recording it leads back to the editor, in the settings it waits");
		core.tool("export_cancel", "--job_id", job);
		context.waitTicks(10);

		// The scene goes away meanwhile, as when another game has deleted it.
		hands.press(KEY_F1);
		context.runOnClient(_ -> EditorHands.studio().gone());
		hands.until("the editor, because the scene is gone", hands::isOpen);
		hands.until("a scene", () -> hands.look(studio -> studio.scene() != null));
		hands.look(studio -> {
			studio.forgetNote();
			return 0;
		});
		hands.shown();
		say("inside: F1 leads in and out, the mouse looks, the keys fly, time goes on as it did, and nothing is edited");
	}
}
