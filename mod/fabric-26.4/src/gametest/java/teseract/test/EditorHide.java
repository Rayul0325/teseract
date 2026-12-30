package teseract.test;

import static com.mojang.blaze3d.platform.InputConstants.*;
import static teseract.test.EditorTest.check;
import static teseract.test.EditorTest.say;
import static teseract.test.EditorTest.shot;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import teseract.editor.EditorHands;
import teseract.editor.Layout;
import teseract.editor.model.Kind;
import teseract.editor.model.Value;
import teseract.replay.ReplayCheck.Picture;

/** Hiding things with the mouse, groups that fold, the inspector of the compact layout, and a camera that moves along its view. A part of {@link EditorTest}. */
final class EditorHide {
	private final ClientGameTestContext context;
	private final EditorHands hands;
	private final RealCore core;
	private final Path pictures;

	EditorHide(ClientGameTestContext context, EditorHands hands, RealCore core, Path pictures) {
		this.context = context;
		this.hands = hands;
		this.core = core;
		this.pictures = pictures;
	}

	private void click(String field) {
		float[] at = hands.field(field);
		hands.breath();
		hands.clickAt(at[0] + at[2] / 2, at[1] + at[3] / 2, 1);
	}

	private void press(String field) {
		click(field);
		hands.settled();
	}

	private Map<String, Boolean> visible() {
		return hands.scene().visible();
	}

	private int steps() {
		return hands.scene().history().size();
	}

	/** A real shader pack draws the same moment a little differently each time, so its picture never comes to rest. */
	private static final boolean RESTLESS = "real".equals(System.getProperty("teseract.test.pack"));

	/** The picture of the editor, once the land is as it should be. */
	private Picture seen(String name) {
		Layout.Box box = hands.picture();
		hands.to(2, 2);
		hands.shown();
		long since = System.nanoTime(), end = since + 20_000_000_000L;
		Picture before = null;
		while (true) {
			context.waitTicks(10);
			EditorHands.pause(300);
			Path file = pictures.resolve(name + ".png");
			shot(context, file);
			var image = CameraTest.read(file);
			int w = box.w() - 4, h = box.h() - 4;
			Picture now = new Picture(w, h, image.getRGB(box.x() + 2, box.y() + 2, w, h, null, 0, w));
			if (before != null && now.difference(before) < 0.0005) return now;
			// The land has had its time by then. What is left is the pack, and how much that is belongs beside the numbers that follow.
			if (RESTLESS && before != null && System.nanoTime() - since > 6_000_000_000L) {
				say("hide: %s: the pack goes on changing %.3f%% of the picture", name, 100 * now.difference(before));
				return now;
			}
			check(System.nanoTime() < end, "the picture does not come to rest: " + name);
			before = now;
		}
	}

	private void open(String group) {
		boolean open = context.computeOnClient(_ -> !EditorHands.isFolded(group));
		if (!open) click("fold" + group);
		context.waitTicks(3);
	}

	void hiding() {
		context.runOnClient(_ -> EditorHands.studio().picks().clear());
		hands.go(2);
		hands.shown();
		if (hands.has("part1")) click("part1");
		hands.to(2, 2);
		Picture all = seen("hide-nothing");
		open("hide");
		hands.field("pickhide");
		shot(context, pictures.resolve("hide-panel.png"));

		// Switches. Each is one step, and what is as usual leaves nothing behind.
		int steps = steps();
		press("entities");
		check(visible().equals(Map.of("entities", false)) && steps() == steps + 1, "creatures are hidden: " + visible());
		Picture without = seen("hide-creatures");
		say("hide: without creatures %.3f%% of the picture is another one", 100 * all.difference(without));
		if (RESTLESS) say("hide: creatures: NOT CHECKED by numbers with a real pack, look at hide-nothing.png and hide-creatures.png");
		else check(all.difference(without) > 0.001, "nothing went from the picture");
		press("entities");
		check(visible().isEmpty(), "as usual again: " + visible());

		// The one who recorded, and the name tag.
		UUID who = hands.look(studio -> studio.replay().viewer().players().getFirst().id());
		press(who + "/name");
		check(visible().equals(Map.of("nametag:" + who, !hands.scene().export().showNametags())), "one name tag: " + visible());
		press(who + "/eye");
		check(Boolean.FALSE.equals(visible().get(who.toString())), "one player: " + visible());
		press("players");
		press(who + "/eye");
		check(Boolean.TRUE.equals(visible().get(who.toString())) && !visible().get("players"), "all but one: " + visible());
		press("players");
		press(who + "/eye");
		// The entry says the same as all others by now.
		core.ok("scene_get", "--scene_id", hands.scene().id().toString());
		context.runOnClient(_ -> EditorHands.show(who.toString(), "nametag:" + who));
		hands.settled();
		check(visible().isEmpty(), "nothing is left: " + visible());

		// Kinds of blocks, by name.
		click("kindsblock");
		hands.until("the blocks", () -> hands.has("kinds/minecraft:grass_block") || hands.names().stream().anyMatch(one -> one.startsWith("kinds/block:")));
		context.waitTicks(5);
		shot(context, pictures.resolve("hide-blocks.png"));
		hands.type("water");
		context.waitTicks(4);
		shot(context, pictures.resolve("hide-water.png"));
		for (int i = 0; i < 5; i++) hands.press(KEY_BACKSPACE);
		hands.type("grass bl");
		hands.until("only what was asked for", () -> hands.names().stream().filter(one -> one.startsWith("kinds/block:")).count() == 1);
		shot(context, pictures.resolve("hide-search.png"));
		steps = steps();
		hands.click("kinds/block:minecraft:grass_block");
		hands.settled();
		check(visible().equals(Map.of("block:minecraft:grass_block", false)) && steps() == steps + 1 && hands.has("kinds/block:minecraft:grass_block"), "a kind of block, and the list stays: " + visible());
		// The click on a line has ended the search already.
		hands.press(KEY_ESCAPE);
		hands.until("the list is gone", () -> hands.names().stream().noneMatch(one -> one.startsWith("kinds/block:")));
		Picture bare = seen("hide-grass");
		say("hide: without grass blocks %.1f%% of the picture is another one", 100 * all.difference(bare));
		check(all.difference(bare) > 0.05, "the grass is still there");
		// It can be found again, and comes back.
		press("single/block:minecraft:grass_block");
		check(visible().isEmpty(), "it is back: " + visible());

		// By a click in the picture: first a block, then a creature.
		click("pickhide");
		check(hands.look(studio -> studio.isHiding()), "picking in the picture");
		Layout.Box box = hands.picture();
		hands.to(box.x() + box.w() * 0.5, box.y() + box.h() * 0.8);
		context.waitTicks(3);
		shot(context, pictures.resolve("hide-pick.png"));
		hands.clickAt(box.x() + box.w() * 0.5, box.y() + box.h() * 0.8, 1);
		hands.until("the question", () -> hands.has("hideask/one"));
		context.waitTicks(4);
		shot(context, pictures.resolve("hide-ask.png"));
		hands.click("hideask/one");
		hands.settled();
		check(visible().size() >= 1 && visible().values().stream().noneMatch(one -> one), "something of the picture is hidden: " + visible());
		say("hide: the click hid %s", visible().keySet());
		check(hands.look(studio -> studio.isHiding() && studio.view() == teseract.editor.Studio.View.SCENE), "the next one can be picked, and the camera stayed");
		context.runOnClient(_ -> EditorHands.show(visibleNow()));
		hands.settled();
		double[] animal = Objects.requireNonNull(hands.creature(), "no creature on the picture");
		hands.clickAt(animal[0], animal[1], 1);
		hands.until("the question", () -> hands.has("hideask/all"));
		context.waitTicks(4);
		shot(context, pictures.resolve("hide-ask-creature.png"));
		hands.click("hideask/all");
		hands.settled();
		check(visible().size() == 1 && visible().keySet().iterator().next().startsWith("entity:"), "all of its kind: " + visible());
		hands.press(KEY_ESCAPE);
		check(!hands.look(studio -> studio.isHiding()), "Escape ends it");
		hands.breath();
		hands.command(KEY_Z);
		hands.settled();
		check(visible().isEmpty(), "undone: " + visible());

		// From the menu for tracks, and parts of the screen.
		context.runOnClient(_ -> EditorHands.fold("hud", true));
		hands.click("addtrack");
		hands.click("hud");
		hands.until("the group is open", () -> hands.has("hud/chat"));
		press("hud/chat");
		check(hands.scene().export().showChat(), "the chat is on");
		hands.field("hud/hand");
		shot(context, pictures.resolve("hide-hud.png"));
		press("hud/chat");
		for (String language : List.of("ko_kr", "en_us")) {
			EditorTest.language(context, language);
			hands.shown();
			hands.field("players");
			shot(context, pictures.resolve("hide-panel-" + language + ".png"));
		}
		context.runOnClient(_ -> {
			EditorHands.fold("hud", true);
			EditorHands.fold("hide", true);
		});
	}

	private static String[] visibleNow() {
		return Objects.requireNonNull(EditorHands.studio().scene()).visible().keySet().toArray(String[]::new);
	}

	/** Folded stays folded, also in the next game. */
	void folds() throws java.io.IOException {
		context.runOnClient(_ -> EditorHands.studio().picks().clear());
		context.waitTicks(3);
		click("foldhistory");
		Path file = core.data.resolve("editor-view.json");
		check(Files.readString(file).contains("\"history\":true"), "it is written down: " + Files.readString(file));
		check(new teseract.editor.model.Folds(file).isFolded("history"), "the next game knows it");
		click("foldhistory");
		check(!Files.readString(file).contains("history"), "as at first, nothing is written: " + Files.readString(file));
	}

	/** Along the view, and with the values beside the picture of the compact layout. */
	void values() {
		hands.go(2);
		context.runOnClient(_ -> EditorHands.studio().putCamera());
		hands.until("a camera", () -> hands.scene().first(Kind.CAMERA) != null && !hands.scene().first(Kind.CAMERA).keys().isEmpty());
		hands.settled();
		hands.until("it is picked", () -> !hands.look(studio -> studio.picks().keys()).isEmpty());
		Value before = camera();
		int steps = steps();
		click("m0");
		hands.type("2");
		hands.press(KEY_RETURN);
		hands.settled();
		Value near = camera();
		double yaw = Math.toRadians(before.get(3)), pitch = Math.toRadians(before.get(4));
		double ahead = (near.get(0) - before.get(0)) * -Math.sin(yaw) * Math.cos(pitch) + (near.get(1) - before.get(1)) * -Math.sin(pitch) + (near.get(2) - before.get(2)) * Math.cos(yaw) * Math.cos(pitch);
		check(Math.abs(ahead - 2) < 0.02 && steps() == steps + 1, "two blocks nearer: " + before + " " + near);
		float[] at = hands.field("m2");
		hands.breath();
		hands.dragOnly(at[0] + 20, at[1] + at[3] / 2, at[0] + 20 + 60 * hands.scale(), at[1] + at[3] / 2);
		hands.until("the picture goes along", () -> Math.hypot(hands.look(studio -> studio.camera().x()) - near.get(0), hands.look(studio -> studio.camera().z()) - near.get(2)) > 2.5);
		shot(context, pictures.resolve("move-along.png"));
		hands.drop();
		hands.settled();
		Value right = camera();
		double side = (right.get(0) - near.get(0)) * -Math.cos(yaw) + (right.get(2) - near.get(2)) * -Math.sin(yaw);
		check(Math.abs(side - 3) < 0.05 && right.get(1) == near.get(1) && steps() == steps + 2, "three blocks to the right: " + near + " " + right);

		// The compact layout shows them beside the picture as soon as something is picked.
		UUID key = hands.scene().first(Kind.CAMERA).keys().getFirst().id();
		context.runOnClient(_ -> EditorHands.studio().picks().clear());
		hands.compact(true);
		Layout.Box whole = hands.picture();
		float[] where = hands.key(key);
		hands.clickAt(where[0], where[1], 1);
		hands.until("the values", () -> hands.has("closeside") && hands.has("v0"));
		hands.shown();
		check(hands.picture().x() > whole.x(), "the picture makes room");
		check(java.util.Arrays.equals(where, hands.key(key)), "the keyframe stays below the mouse");
		shot(context, pictures.resolve("compact-values.png"));
		press("m1");
		hands.press(KEY_ESCAPE);
		// Sent away, it stays away, until the menu brings it back.
		hands.click("closeside");
		context.runOnClient(_ -> EditorHands.studio().picks().clear());
		context.waitTicks(3);
		where = hands.key(key);
		hands.clickAt(where[0], where[1], 1);
		context.waitTicks(5);
		check(!hands.has("closeside") && hands.picture().equals(whole), "it comes back by itself");
		hands.click("menu");
		hands.item(2);
		hands.until("it is back", () -> hands.has("closeside") && hands.has("v0"));
		hands.click("closeside");
		context.runOnClient(_ -> EditorHands.fold("side", false));
		hands.compact(false);
	}

	private Value camera() {
		return hands.scene().first(Kind.CAMERA).keys().getFirst().value();
	}
}
