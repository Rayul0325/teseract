package teseract.test;

import static com.mojang.blaze3d.platform.InputConstants.*;

import com.google.gson.JsonObject;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import teseract.editor.EditorHands;
import teseract.editor.model.Kind;

/** Pictures of every state of the editor that matters, in both languages and two sizes, to be looked at by people. */
final class EditorPictures {
	private final ClientGameTestContext context;
	private final EditorHands hands;
	private final RealCore core;
	private final UUID recording;
	private final Path folder;
	private String prefix = "";

	EditorPictures(ClientGameTestContext context, EditorHands hands, RealCore core, UUID recording, Path folder) {
		this.context = context;
		this.hands = hands;
		this.core = core;
		this.recording = recording;
		this.folder = folder;
	}

	/** The list of recordings with a few more of them, in all sizes. */
	void gallery() {
		context.runOnClient(_ -> EditorHands.toRecordings());
		hands.until("the list", hands::isAtRecordings);
		System.setProperty("teseract.editor.scale", "1");
		for (String language : List.of("ko_kr", "en_us")) {
			EditorTest.language(context, language);
			for (int[] size : new int[][] {{854, 480}, {1280, 720}, {1920, 1080}}) {
				if (size[1] == 480) System.clearProperty("teseract.editor.scale");
				else System.setProperty("teseract.editor.scale", "1");
				context.getInput().resizeWindow(size[0], size[1]);
				context.waitTicks(20);
				prefix = language.substring(0, 2) + "-" + size[1] + "-";
				shot("gallery");
			}
		}
		System.clearProperty("teseract.editor.scale");
		EditorTest.language(context, "en_us");
		context.getInput().resizeWindow(1920, 1080);
		hands.click(recording.toString());
		hands.click("open");
		hands.until("the editor", hands::isOpen);
		hands.shown();
	}

	void take() {
		// The same everywhere, also on a screen with double as many pixels.
		System.setProperty("teseract.editor.scale", "1");
		String[] scenes = make();
		for (String language : List.of("ko_kr", "en_us")) {
			boolean korean = language.equals("ko_kr");
			EditorTest.language(context, language);
			String[] names = korean ? new String[] {"노을 언덕 오프닝", "마을 한 바퀴", "절벽 추격", "엔딩 롱테이크"} : new String[] {"Sunset opening", "Around the village", "Cliff chase", "Long ending"};
			for (int i = 0; i < scenes.length; i++) {
				core.ok("turn_take", "--scene_id", scenes[i]);
				core.ok("scene_rename", "--scene_id", scenes[i], "--name", names[i]);
				if (i != 1) core.ok("turn_release", "--scene_id", scenes[i]);
			}
			core.ok("recording_rename", "--recording_id", recording.toString(), "--name", korean ? "저녁 산책" : "Evening walk");
			for (int[] size : new int[][] {{1920, 1080}, {1280, 720}}) {
				context.getInput().resizeWindow(size[0], size[1]);
				prefix = language.substring(0, 2) + "-" + size[1] + "-";
				states(scenes);
			}
		}
		// Letters twice as large, as on a double-size screen.
		EditorTest.language(context, "ko_kr");
		context.getInput().resizeWindow(3840, 2160);
		System.setProperty("teseract.editor.scale", "2");
		context.waitTicks(4);
		prefix = "ko-double-";
		shot("wide");
		System.clearProperty("teseract.editor.scale");
		context.getInput().resizeWindow(1920, 1080);
		EditorTest.language(context, "en_us");
	}

	/** The graphs of every kind of way, and a handle while it is held. */
	void curves() {
		System.setProperty("teseract.editor.scale", "1");
		String[] scenes = make();
		open(scenes[1]);
		all(scenes[1]);
		for (String language : List.of("ko_kr", "en_us")) {
			EditorTest.language(context, language);
			boolean korean = language.equals("ko_kr");
			context.getInput().resizeWindow(korean ? 1920 : 1280, korean ? 1080 : 720);
			prefix = language.substring(0, 2) + "-curve-";
			var camera = hands.scene().first(Kind.CAMERA).keys();
			picked("speed-auto", List.of(camera.get(1).id()));
			hands.click("shapeGENTLE_STOP");
			hands.settled();
			picked("speed-stop", List.of(camera.get(1).id()));
			var stopped = hands.scene().first(Kind.CAMERA).keys();
			EditorTest.check(stopped.get(1).ease().paceIn() != null && stopped.get(1).ease().paceIn() == 0 && stopped.get(1).ease().paceOut() == null && stopped.get(2).ease().paceIn() == null, "it stops at the picked one: " + stopped);
			hands.click("shapeGENTLE");
			hands.settled();
			picked("speed-gentle", List.of(camera.get(1).id()));
			float[] handle = hands.field("handle1");
			hands.dragOnly(handle[0] + handle[2] / 2, handle[1] + handle[3] / 2, handle[0] + handle[2] / 2 + 60, handle[1] + handle[3] / 2 - 30);
			context.waitTicks(10);
			shot("speed-held");
			hands.drop();
			hands.settled();
			picked("speed-pulled", List.of(camera.get(1).id()));
			hands.click("curve1");
			picked("x", List.of(camera.get(1).id()));
			// Pulled sideways, everything that the camera does moves along.
			handle = hands.field("handle1");
			hands.dragOnly(handle[0] + handle[2] / 2, handle[1] + handle[3] / 2, handle[0] + handle[2] / 2 - 25, handle[1] + handle[3] / 2);
			context.waitTicks(10);
			shot("x-held");
			hands.press(KEY_ESCAPE);
			hands.drop();
			hands.settled();
			hands.click("curve0");
			hands.look(studio -> {
				studio.picks().only(camera.stream().map(one -> one.id()).toList());
				return 0;
			});
			hands.settled();
			hands.click("shapeGENTLE");
			hands.settled();
			picked("speed-all", camera.stream().map(one -> one.id()).toList());
			var fov = hands.scene().first(Kind.FOV).keys();
			picked("fov", List.of(fov.getFirst().id()));
			handle = hands.field("handle1");
			hands.drag(handle[0] + handle[2] / 2, handle[1] + handle[3] / 2, handle[0] + handle[2] / 2 + 50, handle[1] + handle[3] / 2 + 5);
			hands.settled();
			var pulled = hands.scene().first(Kind.FOV).key(fov.getFirst().id());
			EditorTest.check(pulled.way() == teseract.editor.model.Way.HERMITE && pulled.out() != null && pulled.ease().reachOut() != null && pulled.ease().reachOut() > 0.4, "a handle goes sideways and down: " + pulled);
			picked("fov-pulled", List.of(fov.getFirst().id()));
			var speed = hands.scene().first(Kind.SPEED).keys();
			picked("world", List.of(speed.getFirst().id()));
			picked("world-all", speed.stream().map(one -> one.id()).toList());
		}
		System.clearProperty("teseract.editor.scale");
		context.getInput().resizeWindow(1920, 1080);
	}

	/** The large graph: opening it, pulling handles and keyframes there, one speed for a whole move, and the way back. */
	void graph() {
		System.setProperty("teseract.editor.scale", "1");
		String[] scenes = make();
		boolean pictures = Only.names(EditorTest.class, "graph");
		if (pictures) EditorTest.language(context, "ko_kr");
		for (int[] size : new int[][] {{1920, 1080}, {1280, 720}}) {
			context.getInput().resizeWindow(size[0], size[1]);
			prefix = "ko-graph-" + size[1] + "-";
			String scene = scenes[size[1] == 1080 ? 2 : 3];
			open(scene);
			// Between two keyframes, where the picture shows what is pulled.
			hands.go(6);
			hands.shown();
			UUID track = hands.scene().first(Kind.CAMERA).id();
			var before = keys(track);
			pickOnly(List.of(before.get(1).id()));
			context.waitTicks(3);
			// The way to it is seen at once, without turning the wheel.
			float[] opens = hands.spot("opengraph"), list = hands.spot("scroll values");
			EditorTest.check(opens[1] >= list[1] && opens[1] + opens[3] <= list[1] + list[3], "the button for the large graph is seen at " + size[1]);
			List<Double> stood = stands();
			hands.click("opengraph");
			hands.until("the large graph", () -> hands.has("graphout1"));
			// The same button leads back, and so does Escape. Nothing else is another one than before.
			EditorTest.check(java.util.Arrays.equals(opens, hands.spot("opengraph")), "the way back is where the way in was");
			hands.click("opengraph");
			context.waitTicks(3);
			EditorTest.check(!hands.has("graphback") && hands.has(track + "/header"), "the same button leads back");
			hands.click("opengraph");
			hands.until("the large graph once more", () -> hands.has("graphout1"));
			hands.press(com.mojang.blaze3d.platform.InputConstants.KEY_ESCAPE);
			context.waitTicks(3);
			EditorTest.check(!hands.has("graphback") && hands.has(track + "/header"), "Escape leads back");
			EditorTest.check(stood.equals(stands()) && hands.<Boolean>look(studio -> studio.picks().keys().equals(java.util.Set.of(before.get(1).id()))), "the moment, the zoom and what is picked stay: " + stood + " " + stands());
			hands.click("opengraph");
			hands.until("the large graph again", () -> hands.has("graphout1"));
			EditorTest.check(!hands.has(track + "/header"), "the rows make room");
			context.waitTicks(4);
			if (pictures) shot("speed");

			// A handle: up is faster, sideways it reaches farther. The path stays.
			int steps = steps(scene);
			float[] at = middle("graphout1");
			double stands = east();
			hands.dragOnly(at[0], at[1], at[0] + 45, at[1] - 30);
			hands.until("the picture follows the handle", () -> Math.abs(east() - stands) > 0.01);
			EditorTest.check(keys(track).equals(before) && steps(scene) == steps, "nothing is sent before the mouse lets go");
			hands.press(KEY_ESCAPE);
			hands.drop();
			hands.settled();
			hands.until("the picture is back", () -> Math.abs(east() - stands) < 1e-6);
			EditorTest.check(keys(track).equals(before) && steps(scene) == steps && hands.has("graphback"), "Escape gives the handle up, and the graph stays");
			hands.breath();
			hands.dragOnly(at[0], at[1], at[0] + 45, at[1] - 30);
			hands.until("the picture follows the handle again", () -> Math.abs(east() - stands) > 0.01);
			context.waitTicks(8);
			if (pictures) shot("held");
			double pulled = east();
			hands.drop();
			hands.settled();
			hands.shown();
			EditorTest.check(Math.abs(east() - pulled) < 1e-6, "the scene has what the picture showed: " + pulled + " " + east());
			var fast = keys(track).get(1);
			EditorTest.check(fast.ease().paceOut() != null && fast.ease().reachOut() != null && fast.ease().paceIn() == null && fast.value().equals(before.get(1).value()), "a handle of the speed was pulled: " + fast);
			EditorTest.check(steps(scene) == steps + 1, "one step for one handle");

			// Values: several at once, each in its color. A keyframe goes up, or through time, but never both by accident.
			hands.click("graphkind1");
			hands.until("the graph of x", () -> hands.has("graphkey2"));
			context.waitTicks(6);
			if (pictures) shot("value");
			hands.breath();
			at = middle("graphkey2");
			hands.drag(at[0], at[1], at[0] + 4, at[1] - 25);
			hands.settled();
			var higher = keys(track).get(2);
			EditorTest.check(higher.t() == before.get(2).t() && higher.value().get(0) > before.get(2).value().get(0) && higher.value().get(1) == before.get(2).value().get(1), "only x has changed: " + before.get(2) + " " + higher);
			hands.breath();
			at = middle("graphkey2");
			double earlier = east();
			hands.dragOnly(at[0], at[1], at[0] + 40, at[1] - 4);
			hands.until("the picture follows a move in time", () -> Math.abs(east() - earlier) > 0.01);
			hands.drop();
			hands.settled();
			var later = keys(track).get(2);
			EditorTest.check(later.t() > higher.t() && later.value().equals(higher.value()), "only the time has changed: " + higher + " " + later);
			// The other side of a keyframe goes along, or not with Alt.
			hands.breath();
			at = middle("graphout2");
			hands.drag(at[0], at[1], at[0], at[1] + 30);
			hands.settled();
			var line = keys(track).get(2);
			EditorTest.check(line.out() != null && line.in() != null && Math.abs(line.out().get(0) - line.in().get(0)) < 1e-9 && line.out().get(0) < 0, "both sides in line: " + line);
			hands.click("graphvalue3");
			hands.click("graphseen1");
			context.waitTicks(6);
			if (pictures) shot("yaw");
			hands.click("graphseen1");
			hands.click("graphvalue0");

			// The height has a zoom of its own, and a double click takes it back.
			hands.click("graphkind0");
			context.waitTicks(4);
			EditorTest.check(!hands.has("opengraph") || !hands.has("curve0") && !hands.has("slope1"), "the inspector leaves out what stands beside the graph");
			if (pictures) shot("flat");
			at = middle("graphkey1");
			float[] numbers = hands.spot("graphnumbers");
			hands.wheel(numbers[0] + numbers[2] / 2, numbers[1] + numbers[3] - 22, 6, true);
			context.waitTicks(4);
			float high = middle("graphkey1")[1];
			if (pictures) shot("tall");
			EditorTest.check(high < at[1] - 10, "closer: " + at[1] + " " + high);
			hands.twice("graphnumbers");
			context.waitTicks(4);
			EditorTest.check(Math.abs(middle("graphkey1")[1] - at[1]) < 2, "all of it again: " + at[1] + " " + middle("graphkey1")[1]);

			// One speed for all of it: the ends stay, and what is between them moves.
			hands.click("graphkind0");
			var now = keys(track);
			hands.look(studio -> {
				studio.picks().only(now.stream().map(one -> one.id()).toList());
				return 0;
			});
			hands.settled();
			steps = steps(scene);
			hands.breath();
			hands.click("onespeed");
			hands.settled();
			context.waitTicks(6);
			var even = keys(track);
			EditorTest.check(even.getFirst().t() == now.getFirst().t() && even.getLast().t() == now.getLast().t() && even.get(1).t() != now.get(1).t(), "the keyframes between the ends have moved: " + now + " " + even);
			EditorTest.check(steps(scene) == steps + 1, "one step for one speed");
			if (pictures) shot("one-speed");
			if (pictures && size[1] == 720) {
				EditorTest.language(context, "en_us");
				hands.click("graphkind1");
				context.waitTicks(8);
				shot("english");
				hands.click("graphkind0");
				EditorTest.language(context, "ko_kr");
			}

			// Locked, nothing can be pulled, and it is said. Switched off, too.
			hands.click("graphlock");
			context.waitTicks(4);
			EditorTest.check(!hands.has("graphout1") && !hands.has("graphkey1"), "a locked track has no handles");
			if (pictures) shot("locked");
			hands.click("graphlock");
			hands.click("graphon");
			hands.settled();
			EditorTest.check(!hands.scene().track(track).enabled(), "the eye switches the track off");
			context.waitTicks(4);
			if (pictures) shot("off");
			hands.click("graphon");
			hands.settled();

			// Another track from the list, and back again.
			hands.look(studio -> {
				studio.openGraph(studio.scene().first(Kind.SPEED));
				return 0;
			});
			context.waitTicks(10);
			if (pictures) shot("world");
			hands.click("graphback");
			context.waitTicks(3);
			EditorTest.check(!hands.has("graphback") && hands.has(track + "/header"), "the rows are back");
			if (pictures) shot("rows");
			// The same from the row. A narrow one of a camera has no room for the button, and there its menu has it.
			if (hands.has(track + "/graph")) {
				float in = middle(track + "/graph")[0];
				hands.click(track + "/graph");
				hands.until("the large graph from the row", () -> hands.has("graphback"));
				float[] out = hands.spot("graphback");
				EditorTest.check(out[0] <= in && in <= out[0] + out[2], "the way back is in the column of the button in the row");
			} else {
				EditorTest.check(size[1] == 720, "there is room for the button at " + size[1]);
				hands.click(track + "/more");
				context.waitTicks(3);
				if (pictures) shot("menu");
				hands.item(7);
				hands.until("the large graph from the menu", () -> hands.has("graphback"));
			}
			hands.click("graphback");
			context.waitTicks(2);
		}
		// Of a very long track only what is seen is asked about, and all of it can be reached.
		String endless = core.ok("scene_create", "--recording_id", recording.toString()).get("id").getAsString();
		core.ok("turn_take", "--scene_id", endless);
		String roll = track(endless, "roll");
		// In parts: Windows takes no command longer than 32,000 letters.
		for (int first = 0; first < 400; first += 80) core.ok("keyframes_set_bulk", "--scene_id", endless, "--keyframes", java.util.stream.IntStream.range(first, first + 80).mapToObj(n -> key(roll, n * 0.05, String.valueOf(n % 7 * 10), "smooth")).collect(java.util.stream.Collectors.joining(", ", "[", "]")));
		core.ok("turn_release", "--scene_id", endless);
		open(endless);
		hands.look(studio -> {
			studio.openGraph(studio.scene().first(Kind.ROLL));
			return 0;
		});
		for (double from : new double[] {0, 9, 17}) {
			hands.look(studio -> {
				studio.axis().show(from, from + 2);
				return 0;
			});
			hands.until("handles at " + from, () -> hands.has("graphkey" + (int) (from * 20 + 20)));
			context.waitTicks(6);
			if (pictures) shot("long-" + (int) from);
		}
		hands.click("graphback");
		System.clearProperty("teseract.editor.scale");
		context.getInput().resizeWindow(1920, 1080);
		if (pictures) EditorTest.language(context, "en_us");
	}

	/** The moment, and what of the time is seen. */
	private List<Double> stands() {
		return hands.look(studio -> List.of(studio.clock().time(), studio.axis().from(), studio.axis().to()));
	}

	/** How far to the east the camera on the screen is. */
	private double east() {
		return hands.<Double>look(studio -> studio.camera() == null ? Double.NaN : studio.camera().x());
	}

	private List<teseract.editor.model.Scene.Key> keys(UUID track) {
		return hands.scene().track(track).keys();
	}

	private int steps(String scene) {
		return core.ok("scene_get", "--scene_id", scene).get("history_count").getAsInt();
	}

	private float[] middle(String spot) {
		float[] at = hands.spot(spot);
		return new float[] {at[0] + at[2] / 2, at[1] + at[3] / 2};
	}

	private void pickOnly(List<UUID> keys) {
		hands.look(studio -> {
			studio.picks().only(keys);
			return 0;
		});
		hands.settled();
	}

	private void picked(String name, List<UUID> keys) {
		hands.look(studio -> {
			studio.picks().only(keys);
			return 0;
		});
		hands.settled();
		context.waitTicks(10);
		shot(name);
	}

	private void shot(String name) {
		EditorTest.shot(context, folder.resolve(prefix + name + ".png"));
	}

	private static String key(String track, double t, String value, String way) {
		return String.format(Locale.ROOT, "{\"track_id\": \"%s\", \"t\": %s, \"value\": %s, \"interpolation\": \"%s\"}", track, t, value, way);
	}

	/** Four scenes as somebody may have them. */
	private String[] make() {
		JsonObject eyes = core.ok("summary_at", "--recording_id", recording.toString(), "--tick", "60").getAsJsonObject("recorder");
		var eye = eyes.getAsJsonArray("eye_pos");
		double x = eye.get(0).getAsDouble(), y = eye.get(1).getAsDouble(), z = eye.get(2).getAsDouble();
		String[] ids = new String[4];
		for (int i = 0; i < ids.length; i++) {
			String scene = ids[i] = core.ok("scene_create", "--recording_id", recording.toString()).get("id").getAsString();
			core.ok("turn_take", "--scene_id", scene);
			String speed = track(scene, "speed"), fov = track(scene, "fov"), camera = track(scene, "camera");
			double turn = i * 25;
			core.ok("keyframes_set_bulk", "--scene_id", scene, "--keyframes", "[" + String.join(", ", key(camera, 0, place(x + 6, y + 9, z + 2, 88 + turn, 14), "smooth"), key(camera, 4.2, place(x - 1, y + 8, z + 1, 84 + turn, 12), "smooth"),
					key(camera, 9.5, place(x - 9, y + 7, z - 2, 80 + turn, 10), "smooth"), key(camera, 15.1, place(x - 16, y + 8, z - 5, 76 + turn, 9), "linear"), key(camera, 21.5 - i * 3, place(x - 26, y + 11, z - 6, 70 + turn, 12), "smooth"), key(fov, 1, "70", "smooth"), key(fov, 9.5, "52", "smooth"),
					key(fov, 16.4, "35", "hold"), key(speed, 6, "1", "linear"), key(speed, 8, "0.35", "hold"), key(speed, 13, "0.35", "linear"), key(speed, 14.5, "1", "hold")) + "]");
			core.ok("turn_release", "--scene_id", scene);
		}
		return ids;
	}

	private String track(String scene, String kind) {
		return core.ok("track_add", "--scene_id", scene, "--kind", kind, "--color", kind.equals("camera") ? "#188edc" : kind.equals("fov") ? "#0a9a80" : "#ad69e9").get("track_id").getAsString();
	}

	private static String place(double x, double y, double z, double yaw, double pitch) {
		return String.format(Locale.ROOT, "{\"pos\": [%s, %s, %s], \"yaw\": %s, \"pitch\": %s}", x, y, z, yaw, pitch);
	}

	private void open(String scene) {
		if (!hands.look(studio -> scene.equals(String.valueOf(studio.open())))) {
			context.runOnClient(_ -> {});
			hands.look(studio -> {
				studio.open(UUID.fromString(scene));
				return 0;
			});
		}
		hands.shown();
	}

	private void states(String[] scenes) {
		hands.compact(false);
		open(scenes[0]);
		hands.go(9.5);
		var fov = hands.scene().first(Kind.FOV);
		hands.look(studio -> {
			studio.picks().only(List.of(fov.keys().get(1).id()));
			return 0;
		});
		// Mine, by a small change that is taken back.
		hands.look(studio -> {
			studio.desk().take();
			return 0;
		});
		hands.settled();
		EditorHands.pause(900);
		context.waitTicks(4);
		hands.look(studio -> {
			studio.forgetNote();
			return 0;
		});
		hands.to(hands.picture().x() + 300, hands.picture().y() + 200);
		shot("wide");
		hands.compact(true);
		shot("compact");
		hands.click("menu");
		shot("compact-menu");
		hands.press(KEY_ESCAPE);
		hands.compact(false);

		// The AI at work.
		hands.look(studio -> {
			studio.desk().release();
			return 0;
		});
		hands.settled();
		core.ok("turn_take", "--scene_id", scenes[0]);
		String speed = hands.scene().first(Kind.SPEED).id().toString(), lens = fov.id().toString();
		core.ok("keyframe_set", "--scene_id", scenes[0], "--track_id", lens, "--t", "16.4", "--value", "37", "--interpolation", "hold");
		core.ok("keyframe_set", "--scene_id", scenes[0], "--track_id", speed, "--t", "8", "--value", "0.4", "--interpolation", "hold");
		core.ok("keyframe_set", "--scene_id", scenes[0], "--track_id", speed, "--t", "13", "--value", "0.4", "--interpolation", "linear");
		hands.until("the AI is seen", () -> hands.scene().byAi().size() >= 3 && String.valueOf(hands.turn()).contains("claude-code"));
		EditorHands.pause(400);
		context.waitTicks(4);
		shot("wide-ai");
		hands.compact(true);
		shot("compact-ai");
		hands.compact(false);
		core.ok("undo", "--scene_id", scenes[0]);
		core.ok("undo", "--scene_id", scenes[0]);
		core.ok("undo", "--scene_id", scenes[0]);
		core.ok("turn_release", "--scene_id", scenes[0]);

		// From outside, with the way of the camera.
		hands.look(studio -> {
			studio.picks().clear();
			studio.seeFree();
			return 0;
		});
		hands.fly(-60, 40, KEY_S, 10);
		hands.shown();
		shot("free");
		hands.click("menu");
		shot("menu");
		hands.press(KEY_ESCAPE);
		hands.look(studio -> {
			studio.seeScene();
			return 0;
		});

		// Every kind of track, a curve by hand, and the windows that open.
		open(scenes[2]);
		all(scenes[2]);
		shot("tracks");
		var camera = hands.scene().first(Kind.CAMERA);
		hands.look(studio -> {
			studio.picks().only(List.of(camera.keys().get(1).id()));
			studio.way(teseract.editor.model.Way.HERMITE);
			return 0;
		});
		hands.settled();
		shot("curve");
		hands.look(studio -> {
			studio.picks().track(studio.scene().first(Kind.TRACK_ENTITY).id());
			return 0;
		});
		context.waitTicks(3);
		shot("track");
		hands.click("target");
		context.waitTicks(20);
		shot("target");
		hands.press(KEY_ESCAPE);
		hands.look(studio -> {
			studio.picks().clear();
			return 0;
		});
		hands.click("addtrack");
		shot("kinds");
		hands.press(KEY_ESCAPE);
		context.runOnClient(_ -> teseract.editor.Editor.current().show("keys"));
		shot("keys");
		hands.press(KEY_ESCAPE);
		context.runOnClient(_ -> EditorHands.toRecordings());
		hands.until("the list", hands::isAtRecordings);
		context.waitTicks(20);
		shot("recordings");
		hands.click(recording.toString());
		hands.click("open");
		hands.until("the editor", hands::isOpen);
		hands.shown();
	}

	/** Adds what is missing of all kinds, once. */
	private void all(String scene) {
		if (hands.scene().first(Kind.CAMERA_SHAKE) != null) return;
		core.ok("turn_take", "--scene_id", scene);
		String who = null;
		for (var one : core.ok("summary_at", "--recording_id", recording.toString(), "--tick", "100").getAsJsonArray("entities")) if (one.getAsJsonObject().get("kind").getAsString().equals("mob")) who = one.getAsJsonObject().get("uuid").getAsString();
		String[][] more = {{"roll", null, "0", "12"}, {"time_of_day", null, "11800", "24500"}, {"timelapse", null, "320", "420"}, {"track_entity", "{\"target_uuid\": \"" + who + "\", \"anchor\": \"head\"}", "{\"offset\": [1, 1, -4]}", "{\"offset\": [-1, 2, -6]}"},
				{"orbit", "{\"target_uuid\": \"" + UUID.randomUUID() + "\"}", "{\"radius\": 6, \"height\": 2, \"degrees_per_second\": 30}", "{\"radius\": 9, \"height\": 4, \"degrees_per_second\": 45}"}, {"camera_shake", "{\"seed\": 3}", "{\"intensity\": 0.5, \"frequency\": 2}", "{\"intensity\": 1, \"frequency\": 3}"}};
		for (int i = 0; i < more.length; i++) {
			String track = more[i][1] == null ? core.ok("track_add", "--scene_id", scene, "--kind", more[i][0]).get("track_id").getAsString() : core.ok("track_add", "--scene_id", scene, "--kind", more[i][0], "--settings", more[i][1]).get("track_id").getAsString();
			core.ok("keyframes_set_bulk", "--scene_id", scene, "--keyframes", "[" + key(track, 2 + i * 1.5, more[i][2], "smooth") + ", " + key(track, 5 + i * 1.8, more[i][3], "smooth") + "]");
		}
		core.ok("turn_release", "--scene_id", scene);
		hands.until("all of it is here", () -> hands.scene().tracks().size() == 9);
		hands.shown();
	}
}
