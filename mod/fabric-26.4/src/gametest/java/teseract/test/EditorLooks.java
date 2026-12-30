package teseract.test;

import static com.mojang.blaze3d.platform.InputConstants.*;
import static teseract.test.EditorTest.check;
import static teseract.test.EditorTest.say;
import static teseract.test.EditorTest.shot;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import org.jspecify.annotations.Nullable;
import teseract.editor.EditorHands;
import teseract.editor.Layout;
import teseract.editor.model.Kind;
import teseract.editor.model.Scene.Key;
import teseract.editor.model.Scene.Track;
import teseract.editor.model.Slide;
import teseract.editor.model.Times;
import teseract.editor.model.Value;
import teseract.link.Cameras;

/** Numbers with a slider beside them, and the panel for sky, fog, weather and light. A part of {@link EditorTest}. */
final class EditorLooks {
	private final ClientGameTestContext context;
	private final EditorHands hands;
	private final Path pictures;

	EditorLooks(ClientGameTestContext context, EditorHands hands, Path pictures) {
		this.context = context;
		this.hands = hands;
		this.pictures = pictures;
	}

	private void click(String field) {
		float[] at = hands.field(field);
		hands.breath();
		hands.clickAt(at[0] + at[2] / 2, at[1] + at[3] / 2, 1);
	}

	private void type(String field, String text) {
		click(field);
		hands.type(text);
		hands.press(KEY_RETURN);
		hands.settled();
	}

	private double knob(float[] at, double place) {
		float r = Math.round(6 * hands.scale());
		return at[0] + r + place * (at[2] - 2 * r);
	}

	/** Takes the slider at one place and brings it to another. It is held there. */
	private void hold(String slider, double from, double to) {
		float[] at = hands.field(slider);
		double y = at[1] + at[3] / 2;
		hands.breath();
		hands.dragOnly(knob(at, from), y, knob(at, to), y);
	}

	private void slide(String slider, double from, double to) {
		hold(slider, from, to);
		hands.drop();
		hands.settled();
	}

	private Track track(Kind kind) {
		return Objects.requireNonNull(hands.scene().first(kind), "no track for " + kind);
	}

	private Value value(Kind kind) {
		return track(kind).keys().getFirst().value();
	}

	private int steps() {
		return hands.scene().history().size();
	}

	private Cameras.Camera camera() {
		return Objects.requireNonNull(hands.look(studio -> studio.camera()));
	}

	private Cameras.Look look() {
		return Objects.requireNonNull(camera().look(), "the scene says nothing about the look");
	}

	private void add(Kind kind) {
		hands.breath();
		hands.click("addtrack");
		hands.click("kind" + kind);
		hands.until("a track for " + kind, () -> hands.scene().first(kind) != null && !hands.scene().first(kind).keys().isEmpty());
		hands.settled();
		hands.until("it is picked", () -> !hands.look(studio -> studio.picks().keys()).isEmpty());
	}

	/** One move of a slider is one step, the picture goes along before the mouse lets go, and no number is lost. */
	void sliders() {
		hands.go(3);
		add(Kind.FOV);
		Slide slide = Objects.requireNonNull(Kind.FOV.fields.getFirst().slide());
		double from = value(Kind.FOV).get(0);
		int steps = steps();
		hold("s0", slide.place(from), 0.2);
		double held = value(Kind.FOV).get(0);
		check(held == 30 && steps() == steps, "held at " + held + " with " + (steps() - steps) + " steps");
		hands.until("the picture follows the mouse", () -> Math.abs(camera().fov() - 30) < 1e-6);
		shot(context, pictures.resolve("slider-held.png"));
		hands.drop();
		hands.settled();
		check(value(Kind.FOV).get(0) == 30 && steps() == steps + 1, "one move is one step: " + value(Kind.FOV) + ", " + (steps() - steps));
		hands.shown();
		check(Math.abs(camera().fov() - 30) < 1e-6, "the scene has it: " + camera().fov());

		// Given up.
		hold("s0", 0.2, 0.9);
		hands.until("the picture follows", () -> camera().fov() > 90);
		hands.press(KEY_ESCAPE);
		hands.drop();
		hands.settled();
		hands.until("the picture is back", () -> Math.abs(camera().fov() - 30) < 1e-6);
		check(value(Kind.FOV).get(0) == 30 && steps() == steps + 1, "Escape gives it up: " + value(Kind.FOV));

		// Beside the knob it comes there, without a drag.
		float[] at = hands.field("s0");
		hands.breath();
		hands.clickAt(knob(at, 0.75), at[1] + at[3] / 2, 1);
		hands.settled();
		check(value(Kind.FOV).get(0) == 85 && steps() == steps + 2, "a press beside the knob: " + value(Kind.FOV));

		// More than the slider shows is typed, stays, and comes back only by hand.
		type("v0", "150");
		check(value(Kind.FOV).get(0) == 150, "typed more than the slider shows: " + value(Kind.FOV));
		shot(context, pictures.resolve("slider-beyond.png"));
		int typed = steps();
		at = hands.field("s0");
		hands.breath();
		hands.clickAt(knob(at, 1), at[1] + at[3] / 2, 1);
		slide("s0", 1, 1.1);
		check(value(Kind.FOV).get(0) == 150 && steps() == typed, "touching the slider takes nothing away: " + value(Kind.FOV));
		slide("s0", 1, 0.5);
		check(value(Kind.FOV).get(0) == 60 && steps() == typed + 1, "and back in: " + value(Kind.FOV));

		// The angle of the game itself.
		int own = context.computeOnClient(game -> game.options.fov().get());
		click("ownfov");
		hands.settled();
		check(value(Kind.FOV).get(0) == own, "the angle of the game: " + value(Kind.FOV) + ", not " + own);

		// The one value that changes nothing holds the knob for a moment.
		add(Kind.SPEED);
		slide("s0", 0.5, 0.8);
		check(value(Kind.SPEED).get(0) > 2, "faster: " + value(Kind.SPEED));
		slide("s0", Objects.requireNonNull(Kind.SPEED.fields.getFirst().slide()).place(value(Kind.SPEED).get(0)), 0.51);
		check(value(Kind.SPEED).get(0) == 1, "back to the usual speed: " + value(Kind.SPEED));
		hands.breath();
		hands.press(KEY_DELETE);
		hands.settled();

		// A clock never runs backwards.
		add(Kind.TIME_OF_DAY);
		type("v0", "20:00");
		UUID evening = track(Kind.TIME_OF_DAY).keys().getFirst().id();
		hands.go(5);
		context.runOnClient(_ -> EditorHands.studio().putKey(Objects.requireNonNull(EditorHands.studio().scene()).first(Kind.TIME_OF_DAY)));
		hands.until("another hour", () -> track(Kind.TIME_OF_DAY).keys().size() == 2);
		hands.settled();
		slide("s0", 20 / 24.0, 2 / 24.0);
		List<Key> hours = track(Kind.TIME_OF_DAY).keys();
		double first = hours.getFirst().value().get(0), second = hours.getLast().value().get(0);
		check(hours.getFirst().id().equals(evening) && second > first && Times.day(second) == Times.day(first) + 1, "the night comes after the evening: " + hours);
		shot(context, pictures.resolve("slider-clock.png"));

		// With a target the whole camera moves with the mouse, and the core is the one who knows where to.
		hands.go(3);
		hands.breath();
		hands.click("addtrack");
		hands.click("kind" + Kind.ORBIT);
		hands.until("the list of targets", () -> nearest() != null);
		hands.click(Objects.requireNonNull(nearest()));
		double[] span = context.computeOnClient(_ -> new double[] {EditorHands.studio().clock().time(), Objects.requireNonNull(EditorHands.studio().scene()).ends()});
		int before = steps();
		hands.until("an orbit", () -> hands.scene().first(Kind.ORBIT) != null && hands.scene().first(Kind.ORBIT).keys().size() == 2);
		hands.shown();
		List<Key> round = track(Kind.ORBIT).keys();
		check(round.getFirst().t() == span[0] && round.getLast().t() == span[1] && Math.abs(round.getFirst().value().get(2) * (span[1] - span[0]) - 360) < 0.1, "once around until the video ends at " + span[1] + ": " + round);
		check(steps() <= before + 1, "one step: " + (steps() - before));
		context.runOnClient(_ -> EditorHands.studio().seeScene());
		hands.shown();
		Cameras.Camera near = camera();
		Slide radius = Objects.requireNonNull(Kind.ORBIT.fields.getFirst().slide());
		hold("s0", radius.place(6), radius.place(20));
		hands.until("the camera goes away from the middle", () -> Math.hypot(camera().x() - near.x(), camera().z() - near.z()) > 10);
		shot(context, pictures.resolve("slider-orbit.png"));
		hands.press(KEY_ESCAPE);
		hands.drop();
		hands.settled();
		hands.until("and is back", () -> Math.hypot(camera().x() - near.x(), camera().z() - near.z()) < 1e-6);
		for (String language : List.of("ko_kr", "en_us")) {
			EditorTest.language(context, language);
			for (Kind kind : List.of(Kind.CAMERA, Kind.FOV, Kind.TIME_OF_DAY, Kind.ORBIT)) {
				if (hands.scene().first(kind) == null || hands.scene().first(kind).keys().isEmpty()) continue;
				context.runOnClient(_ -> EditorHands.studio().picks().only(List.of(Objects.requireNonNull(EditorHands.studio().scene()).first(kind).keys().getFirst().id())));
				hands.shown();
				shot(context, pictures.resolve("values-" + kind + "-" + language + ".png"));
			}
		}
		context.runOnClient(_ -> EditorHands.studio().picks().clear());
	}

	/** The first one in the list of those whom a track can follow. */
	private @Nullable String nearest() {
		var places = hands.places();
		return places.keySet().stream().filter(one -> one.length() == 36 && !one.contains("/")).min(java.util.Comparator.comparingDouble(one -> places.get(one)[1])).orElse(null);
	}

	private @Nullable Value now(Kind kind) {
		return Value.of(kind, camera().look());
	}

	/** Sky, fog, weather and light, with nothing picked. */
	void looks() {
		context.runOnClient(_ -> EditorHands.studio().picks().clear());
		hands.go(2);
		hands.shown();
		check(camera().look() == null, "nothing yet");
		hands.breath();
		hands.click("part1");
		shot(context, pictures.resolve("look-off.png"));

		// Green, with one click.
		int steps = steps();
		click("sky_color/green");
		hands.until("a green sky", () -> new Value(0, 177, 64).equals(now(Kind.SKY_COLOR)));
		hands.settled();
		check(steps() == steps + 1 && hands.look(studio -> studio.picks().keys()).isEmpty() && hands.has("sky_color/green"), "one step, and the panel stays");

		// Another color, by hand and by its number.
		click("sky_color/color");
		hands.spot("sky_color/square");
		context.waitTicks(4);
		shot(context, pictures.resolve("look-color.png"));
		float[] at = hands.spot("sky_color/square");
		steps = steps();
		hands.dragOnly(at[0] + at[2] * 0.9, at[1] + at[3] * 0.4, at[0] + at[2] * 0.5, at[1] + at[3] * 0.1);
		hands.until("the sky follows the mouse", () -> now(Kind.SKY_COLOR) != null && now(Kind.SKY_COLOR).get(1) > 220);
		check(steps() == steps, "nothing is done before the mouse lets go");
		hands.drop();
		hands.settled();
		check(steps() == steps + 1 && value(Kind.SKY_COLOR).get(1) > 220, "one color, one step: " + value(Kind.SKY_COLOR));
		hands.click("sky_color/number");
		hands.type("#4a90d9");
		hands.press(KEY_RETURN);
		hands.settled();
		check(value(Kind.SKY_COLOR).equals(new Value(0x4A, 0x90, 0xD9)), "typed: " + value(Kind.SKY_COLOR));
		hands.click("sky_color/ready0");
		hands.settled();
		check(value(Kind.SKY_COLOR).equals(new Value(0, 177, 64)), "one that is ready: " + value(Kind.SKY_COLOR));
		hands.press(KEY_ESCAPE);
		hands.until("the colors are gone", () -> !hands.has("sky_color/square"));

		// Fog begins as it was, and its end pushes its start.
		click("fog/on");
		hands.until("fog", () -> now(Kind.FOG) != null);
		hands.settled();
		say("looks: the fog of the game was %s", value(Kind.FOG));
		type("fog/v0", "40");
		type("fog/v1", "100");
		Slide thick = Objects.requireNonNull(Kind.FOG.fields.getFirst().slide());
		steps = steps();
		hold("fog/s1", thick.place(100), thick.place(20));
		hands.until("the fog comes near", () -> now(Kind.FOG) != null && now(Kind.FOG).get(1) < 25);
		check(value(Kind.FOG).get(0) < value(Kind.FOG).get(1), "the end pushes the start: " + value(Kind.FOG));
		shot(context, pictures.resolve("look-fog.png"));
		float[] end = hands.spot("fog/s1");
		hands.to(knob(end, thick.place(60)), end[1] + end[3] / 2);
		hands.drop();
		hands.settled();
		check(value(Kind.FOG).get(0) == 40 && Math.abs(value(Kind.FOG).get(1) - 60) < 6 && steps() == steps + 1, "and lets it go back: " + value(Kind.FOG));

		// The weather, and what falls.
		click("weather/on");
		hands.until("a weather", () -> now(Kind.WEATHER) != null);
		hands.settled();
		click("weather/weather2");
		hands.settled();
		check(value(Kind.WEATHER).equals(new Value(1, 1)), "thunder: " + value(Kind.WEATHER));
		click("weather/falls");
		hands.click("weather/item2");
		hands.settled();
		hands.until("snow", () -> look().weather() != null && look().weather().falls() == teseract.link.Facts.Falls.SNOW);
		type("weather/v0", "35");
		check(value(Kind.WEATHER).get(0) == 0.35, "in hundredths: " + value(Kind.WEATHER));
		Value fog = value(Kind.FOG);
		slide("weather/s1", 1, 0.4);
		check(value(Kind.WEATHER).equals(new Value(0.35, 0.4)) && value(Kind.FOG).equals(fog), "only the row that was touched: " + value(Kind.WEATHER) + ", fog " + value(Kind.FOG));

		// Light: with one keyframe for the whole video, with more of them for this moment.
		click("night_vision/on");
		hands.until("light", () -> Objects.equals(now(Kind.NIGHT_VISION), new Value(1)));
		hands.settled();
		hands.go(6);
		slide("night_vision/s0", 1, 0.5);
		check(track(Kind.NIGHT_VISION).keys().size() == 1 && value(Kind.NIGHT_VISION).get(0) == 0.5, "one keyframe is a setting: " + track(Kind.NIGHT_VISION).keys());
		click("night_vision/key");
		hands.until("another one", () -> track(Kind.NIGHT_VISION).keys().size() == 2);
		hands.settled();
		slide("night_vision/s0", 0.5, 0);
		List<Key> light = track(Kind.NIGHT_VISION).keys();
		check(light.getFirst().value().get(0) == 0.5 && light.getLast().value().get(0) == 0, "only at this moment: " + light);
		hands.go(4);
		double between = Objects.requireNonNull(now(Kind.NIGHT_VISION)).get(0);
		check(between > 0.05 && between < 0.45, "on its way: " + between);
		steps = steps();
		slide("night_vision/s0", between, 1);
		check(track(Kind.NIGHT_VISION).keys().size() == 3 && steps() == steps + 1, "a change on the way is a keyframe there: " + track(Kind.NIGHT_VISION).keys());
		shot(context, pictures.resolve("look-on.png"));
		// In Korean and with little room, for whoever looks at the pictures.
		int[] size = hands.size();
		for (String language : List.of("ko_kr", "en_us")) {
			EditorTest.language(context, language);
			context.getInput().resizeWindow(1280, 720);
			hands.shown();
			shot(context, pictures.resolve("look-narrow-" + language + ".png"));
			for (Kind kind : List.of(Kind.WEATHER, Kind.FOG)) {
				context.runOnClient(_ -> EditorHands.studio().picks().only(List.of(Objects.requireNonNull(EditorHands.studio().scene()).first(kind).keys().getFirst().id())));
				hands.shown();
				shot(context, pictures.resolve("values-" + kind + "-" + language + ".png"));
			}
			context.runOnClient(_ -> EditorHands.studio().picks().clear());
		}
		context.getInput().resizeWindow(size[0], size[1]);
		hands.shown();
		click("night_vision/key");
		hands.until("it is gone", () -> track(Kind.NIGHT_VISION).keys().size() == 2);
		hands.settled();
		click("night_vision/keys");
		hands.until("all are picked", () -> hands.look(studio -> studio.picks().keys().size()) == 2);
		context.waitTicks(3);
		shot(context, pictures.resolve("look-picked.png"));
		context.runOnClient(_ -> EditorHands.studio().picks().clear());

		// Off, and what was there comes back.
		click("night_vision/on");
		hands.until("no light", () -> now(Kind.NIGHT_VISION) == null);
		hands.settled();
		check(track(Kind.NIGHT_VISION).keys().size() == 2 && !track(Kind.NIGHT_VISION).enabled(), "off, and nothing is lost");

		// The compact layout has it beside the picture.
		hands.compact(true);
		Layout.Box wide = hands.picture();
		hands.click("menu");
		hands.item(2);
		hands.until("the panel", () -> hands.has("closeside") && hands.has("fog/on"));
		hands.shown();
		check(hands.picture().x() > wide.x(), "the picture makes room");
		shot(context, pictures.resolve("look-compact.png"));
		hands.click("closeside");
		hands.until("it is gone", () -> !hands.has("closeside"));
		context.runOnClient(_ -> EditorHands.fold("side", false));
		hands.compact(false);
		hands.click("part0");
	}
}
