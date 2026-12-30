package teseract.editor.model;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import teseract.editor.model.Scene.Key;
import teseract.editor.model.Scene.Track;

/** Values, times, picking and copying. */
class ModelTest {
	private static final UUID A = new UUID(1, 1), B = new UUID(1, 2), C = new UUID(1, 3), D = new UUID(1, 4);

	private static Key key(UUID id, double t, double value) {
		return new Key(id, t, new Value(value), Way.SMOOTH, null, null);
	}

	/** Three keyframes on the field of view, one on the camera. */
	private static Scene scene() {
		Scene scene = Scene.read(new FakeCore().scene);
		return scene.withTracks(List.of(scene.tracks().get(0).with(List.of(key(A, 0, 70), key(B, 2, 50), key(C, 5, 30))), scene.tracks().get(1).with(List.of(new Key(D, 2, new Value(1, 2, 3, 4, 5), Way.LINEAR, null, null)))));
	}

	@Test
	void everyKindOfValueGoesToTheCoreAndBack() {
		String[] all = {"{\"pos\":[1.5,2.0,3.0],\"yaw\":4.0,\"pitch\":5.0}", "70.5", "-10.0", "0.35", "18000.0", "200.0", "{\"offset\":[0.0,1.0,-4.0]}", "{\"radius\":6.0,\"height\":2.0,\"degrees_per_second\":30.0}", "{\"intensity\":1.0,\"frequency\":2.0}",
				"{\"start\":10.0,\"end\":60.0}", "{\"red\":1.0,\"green\":2.0,\"blue\":3.5}", "{\"red\":0.0,\"green\":177.0,\"blue\":64.0}", "{\"rain\":1.0,\"thunder\":0.5}", "0.25"};
		for (Kind kind : Kind.values()) {
			Value value = Value.read(kind, JsonParser.parseString(all[kind.ordinal()]));
			assertEquals(kind.fields.size(), value.size());
			assertEquals(all[kind.ordinal()], value.json(kind).toString());
			assertEquals(value, value.with(0, value.get(0)));
			assertNotEquals(value, value.with(value.size() - 1, 99));
			assertEquals(kind, Kind.of(kind.key()));
		}
	}

	@Test
	void aLittleAheadIsWhereTheCameraLooks() {
		Value south = new Value(1, 2, 3, 0, 0).ahead(0.5), west = new Value(0, 0, 0, 90, 0).ahead(1), down = new Value(0, 5, 0, 30, 90).ahead(1);
		assertEquals(3.5, south.get(2), 1e-9);
		assertEquals(-1, west.get(0), 1e-9);
		assertEquals(4, down.get(1), 1e-9);
		assertEquals(30, down.get(3));
	}

	/** An AI turned the camera away from where the target looks. Whoever then moves the camera a little keeps that. */
	@Test
	void aFollowerKeepsWhereItLooks() {
		String json = "{\"offset\":[0.0,0.0,3.0],\"yaw\":180.0,\"pitch\":0.0,\"roll\":5.0}";
		Value value = Value.read(Kind.TRACK_ENTITY, JsonParser.parseString(json));
		assertEquals(json, value.json(Kind.TRACK_ENTITY).toString());
		assertEquals("{\"offset\":[0.0,0.0,4.0],\"yaw\":180.0,\"pitch\":0.0,\"roll\":5.0}", value.with(2, 4).json(Kind.TRACK_ENTITY).toString());
		assertNotEquals(value, Value.read(Kind.TRACK_ENTITY, JsonParser.parseString("{\"offset\":[0,0,3]}")));
	}

	/** A scene that an AI made foggy opens, and the fog says nothing about how long the video is. */
	@Test
	void whatChangesTheLookDoesNotMakeTheVideoLonger() {
		var json = new FakeCore().scene;
		for (String[] one : new String[][] {{"fog", "{\"start\": 1, \"end\": 9}"}, {"fog_color", "{\"red\": 1, \"green\": 2, \"blue\": 3}"}, {"sky_color", "{\"red\": 1, \"green\": 2, \"blue\": 3}"}, {"weather", "{\"rain\": 1, \"thunder\": 0}"}, {"night_vision", "1"}}) {
			json.getAsJsonArray("tracks").add(JsonParser.parseString("{\"id\": \"" + UUID.randomUUID() + "\", \"kind\": \"" + one[0] + "\", \"name\": \"a\", \"color\": \"#e0b040\", \"enabled\": true, \"settings\": {}, \"keyframes\": [{\"id\": \"" + UUID.randomUUID()
					+ "\", \"t\": 99, \"value\": " + one[1] + ", \"interpolation\": \"smooth\"}]}"));
		}
		json.add("visible", JsonParser.parseString("{\"players\": false}"));
		Scene scene = Scene.read(json);
		assertEquals(5, scene.tracks().stream().filter(one -> one.kind().isLook()).count());
		assertEquals(false, scene.visible().get("players"));
		assertEquals(scene.visible(), scene.withTracks(scene.tracks()).visible());
		double last = scene.lastKey();
		assertTrue(Double.isNaN(last) || last < 99, "" + last);
	}

	/** One keyframe of these does nothing, so the editor puts two. */
	@Test
	void whatFollowsOrCirclesWorksToTheEndOfTheVideo() {
		Scene scene = Scene.read(new FakeCore().scene).withRange(0, 2.0, 12.0);
		assertArrayEquals(new double[] {4, 12}, scene.spans(Kind.ORBIT, 4));
		assertArrayEquals(new double[] {11, 12}, scene.spans(Kind.TRACK_ENTITY, 11));
		assertArrayEquals(new double[] {11.5, 16.5}, scene.spans(Kind.TRACK_ENTITY, 11.5), "less than a second is no move");
		assertArrayEquals(new double[] {20, 25}, scene.spans(Kind.ORBIT, 20), "behind the end");
		assertArrayEquals(new double[] {2, 12}, scene.spans(Kind.CAMERA_SHAKE, 4), "a shake lies over everything");
		assertArrayEquals(new double[] {4, 9}, scene.withRange(0, 0.0, 0.0).spans(Kind.CAMERA_SHAKE, 4), "a video without a length");
	}

	@Test
	void aStepKnowsTheTracksThatGotAKeyframeTogether() {
		UUID camera = new UUID(0, 1), roll = new UUID(0, 2);
		Scene.Part put = new Scene.Part("keyframe", camera, new UUID(1, 1), "added", null), again = new Scene.Part("keyframe", camera, new UUID(1, 1), "changed", null);
		Scene.Part tilt = new Scene.Part("track", roll, null, "added", "roll"), order = new Scene.Part("track_order", null, null, "changed", null);
		assertEquals(List.of(put, tilt), step(put, tilt, order).together());
		assertEquals(List.of(again, tilt), step(again, tilt, order).together(), "one of them was there already");
		assertEquals(List.of(), step(tilt, order).together(), "one track is no company");
		assertEquals(List.of(), step(again, new Scene.Part("keyframe", roll, new UUID(1, 2), "changed", null)).together(), "nothing is new");
		assertEquals(List.of(), step(put, new Scene.Part("keyframe", camera, new UUID(1, 3), "added", null), tilt).together(), "many of one track");
		assertEquals(List.of(), step(put, new Scene.Part("keyframe", roll, new UUID(1, 2), "removed", null)).together());
	}

	private static Scene.Step step(Scene.Part... parts) {
		return new Scene.Step(new teseract.link.Actor("human"), java.time.Instant.EPOCH, new UUID(0, 0), "track_add", false, List.of(parts));
	}

	@Test
	void timesAreWrittenAsInAnEditingProgram() {
		assertEquals("00:00:09:30", Times.code(9.5, 60));
		assertEquals("01:01:01:00", Times.code(3661, 24));
		assertEquals("00:00:02:00", Times.code(1.9999, 60));
		assertEquals("00:00:10:15", Times.code(10.5, 29.97));
		for (double t : new double[] {0, 1 / 60.0, 9.5, 59 + 59 / 60.0, 3600}) assertEquals(t, Times.parseCode(Times.code(t, 60), 60), 1e-9);
		assertEquals(64.5, Times.parseCode("1:04.5", 60));
		assertEquals(9.5, Times.parseCode(" 9.5 ", 60));
		for (String bad : List.of("", "a", "1:2:3:4:5", "-3", "1::2")) assertTrue(Double.isNaN(Times.parseCode(bad, 60)), bad);
		assertEquals("0:24", Times.length(24.2));
		assertEquals("1:00:01", Times.length(3601));
	}

	@Test
	void numbersAreReadAsPeopleTypeThem() {
		Field fov = Kind.FOV.fields.getFirst(), speed = Kind.SPEED.fields.getFirst(), hour = Kind.TIME_OF_DAY.fields.getFirst(), lapse = Kind.TIMELAPSE.fields.getFirst(), x = Kind.CAMERA.fields.getFirst();
		assertEquals(52, fov.read("52°", 70));
		assertEquals(170, fov.read("400", 70), "no wider than the core allows");
		assertEquals(0.35, speed.read("0,35배", 1));
		assertEquals(0, speed.read("-1", 1));
		assertEquals(-12.25, x.read("−12.25", 0));
		assertTrue(Double.isNaN(x.read("here", 0)));
		assertEquals("18:30", hour.show(12_500));
		assertEquals(12_500, hour.read("18:30", 0));
		assertEquals(36_500, hour.read("18:30", 25_000), "of the same day");
		assertEquals(23_000, hour.read("5", 0));
		assertEquals("1:04.50", lapse.show(1290));
		assertEquals(1290, lapse.read("1:04.5", 0));
		assertEquals("70°", fov.show(70));
		assertEquals("0.35×", speed.show(0.35));
	}

	/** Six in the morning after a keyframe in the evening is that of the next day. Otherwise the sky would run backwards. */
	@Test
	void aTimeOfDayIsTheNextOneAfterTheKeyframeBefore() {
		double evening = 12_000, morning = Kind.TIME_OF_DAY.fields.getFirst().read("06:00", evening), night = Kind.TIME_OF_DAY.fields.getFirst().read("20:00", 0);
		assertEquals(24_000, Times.fit(morning, evening, evening, null));
		assertEquals(14_000, Times.fit(night, 0, null, null));
		// With 18:00 after it, eight in the evening is that of the day before.
		assertEquals(-10_000, Times.fit(night, 0, null, evening));
		// The day of the keyframe stays where it can.
		assertEquals(49_000, Times.fit(Kind.TIME_OF_DAY.fields.getFirst().read("07:00", 48_000), 48_000, evening, null));
		assertEquals(25_000, Times.fit(1_000, 48_000, evening, 26_000.0));
		assertEquals(evening, Times.fit(evening, 0, evening, evening));
		assertTrue(Double.isNaN(Times.fit(night, 12_500, evening, 13_000.0)), "nothing fits between six and seven");
		assertEquals(14_000, Times.fit(night, 0, evening, 1_000.0), "the sky runs backwards already");
		assertEquals(1, Times.daysIn("06:00 (+1일)"));
		assertEquals(-2, Times.daysIn("06:00 (−2 days)"));
		assertNull(Times.daysIn("06:00"));
		assertEquals(0, Times.day(evening));
		assertEquals(0, Times.day(17_999));
		assertEquals(1, Times.day(18_000), "a day begins at midnight");
		assertEquals(25_000, Kind.TIME_OF_DAY.fields.getFirst().read("07:00 (+1일)", 24_500));
		Track sky = new Track(UUID.randomUUID(), Kind.TIME_OF_DAY, "sky", 0, true, new com.google.gson.JsonObject(), List.of(key(A, 0, evening), key(B, 5, 24_000)));
		assertEquals(0, sky.days(sky.keys().getFirst()));
		assertEquals(1, sky.days(sky.keys().getLast()));
	}

	/** The keyframe whose curve is held can disappear, and another one can be in its place before the mouse is let go. */
	@Test
	void whatIsHeldBelongsToOneThing() {
		Grip grip = new Grip();
		assertFalse(grip.goesOn(5, A, B));
		assertTrue(grip.goesOn(6, A, B));
		assertFalse(grip.goesOn(7, B, A), "another one");
		assertTrue(grip.goesOn(8, B, A));
		assertFalse(grip.goesOn(10, B, A), "it was away for a frame");
	}

	@Test
	void draggingANumberGivesWholeSteps() {
		Field x = Kind.CAMERA.fields.getFirst(), fov = Kind.FOV.fields.getFirst();
		assertEquals(100.5, x.pulled(100, 10), 1e-12);
		assertEquals(x.pulled(100, 10), x.read(x.show(x.pulled(100, 10)), 0));
		assertEquals(1, fov.pulled(70, -9999));
	}

	@Test
	void nothingIsLostByMovingKeyframes() {
		Scene scene = scene();
		Picks picks = new Picks();
		picks.only(List.of(A, B));
		List<Desk.Put> moved = Objects.requireNonNull(picks.moved(scene, 1));
		assertEquals(List.of(1.0, 3.0), moved.stream().map(Desk.Put::t).toList());
		assertEquals(List.of(1.0, 3.0, 5.0), Objects.requireNonNull(Desk.looks(moved).apply(scene).track(FakeCore.FOV)).keys().stream().map(Key::t).toList());
		assertNull(picks.moved(scene, 3), "the second would land on the third");
		assertNull(picks.moved(scene, -1), "nothing is before the beginning");
		assertNotNull(picks.moved(scene, 2), "the first may take the place that the second leaves");
	}

	@Test
	void pickingFollowsTheScene() {
		Picks picks = new Picks();
		picks.only(List.of(A));
		picks.toggle(B);
		picks.toggle(A);
		assertEquals(java.util.Set.of(B), picks.keys());
		picks.track(FakeCore.CAMERA);
		assertTrue(picks.keys().isEmpty());
		picks.only(List.of(A, D, UUID.randomUUID()));
		picks.keep(scene());
		assertEquals(java.util.Set.of(A, D), picks.keys());
		assertEquals(List.of(A, D), picks.in(scene()).stream().map(one -> one.key().id()).toList());
	}

	@Test
	void copiesGoToTheSameTrackOrToOneOfTheirKind() {
		Scene scene = scene();
		Picks picks = new Picks();
		assertNull(Clip.of(scene, picks));
		picks.only(List.of(B, C, D));
		Clip clip = Objects.requireNonNull(Clip.of(scene, picks));
		assertEquals(2, clip.rows().size());
		Clip.Row fov = clip.rows().getFirst();
		assertEquals(List.of(10.0, 13.0), Clip.puts(fov, FakeCore.FOV, 10).stream().map(Desk.Put::t).toList());
		assertTrue(Clip.puts(fov, FakeCore.FOV, 10).stream().allMatch(one -> one.id() == null));
		// In another scene the tracks have other ids.
		Track other = new Track(UUID.randomUUID(), Kind.FOV, "zoom", 0, true, fov.settings(), List.of());
		assertSame(other, clip.target(scene.withTracks(List.of(other)), fov, null));
		assertNull(clip.target(scene.withTracks(List.of()), fov, null));
		picks.only(List.of(B));
		Scene two = scene.withTracks(List.of(scene.tracks().get(0), other));
		assertSame(other, Objects.requireNonNull(Clip.of(two, picks)).target(two, fov, other.id()), "the picked track");
	}

	@Test
	void aKeyframeKeepsItsHandlesAndSpeeds() {
		Ease ease = Ease.NONE.reach(true, 0.6).pace(false, 0);
		Key moved = key(A, 0, 70).with(ease).at(3).with(new Value(40)).with(Way.LINEAR).slopes(null, new Value(1));
		assertEquals(ease, moved.ease());
		assertEquals(0.6, ease.reachOut());
		assertEquals(0, ease.paceIn());
		assertNull(ease.reachIn());
		// Whatever goes to the core comes back as it was.
		Track track = scene().tracks().getFirst();
		JsonObject json = new JsonObject();
		ease.write(json);
		assertEquals(2, json.size());
		assertEquals(ease, Ease.read(json));
		assertSame(Ease.NONE, Ease.read(new JsonObject()));
		assertEquals(ease, Desk.Put.change(track, moved).ease());
		// So does whatever is made from it: a copy, one that was stretched, and one from the clipboard.
		Scene scene = scene();
		Scene with = scene.withTracks(List.of(track.with(List.of(key(A, 0, 70).with(ease), key(B, 2, 50)))));
		Picks picks = new Picks();
		picks.only(List.of(A));
		assertEquals(ease, Objects.requireNonNull(picks.copied(with, 1)).getFirst().ease());
		assertEquals(ease, Objects.requireNonNull(picks.stretched(with, 0, 2)).getFirst().ease());
		assertEquals(ease, Clip.puts(Objects.requireNonNull(Clip.of(with, picks)).rows().getFirst(), track.id(), 5).getFirst().ease());
	}

	@Test
	void aGraphIsReadAsTheCoreTellsIt() {
		Graph graph = Graph.read(JsonParser.parseString("""
				{"stretches": [
				  {"from": "%s", "to": "%s", "unit": "degrees", "average": 2.0, "points": [{"t": 1.0, "values": [1.0, 2.0], "speed": 0.0}, {"t": 5.0, "values": [3.0, 4.0], "speed": 4.0}],
				   "leaves": {"slopes": [0.5, 0.0], "reach": 0.25, "pace": 0.0}, "arrives": {"slopes": [1.0, 0.0], "reach": 0.5, "pace": 2.0}},
				  {"from": "%s", "to": "%s", "points": [{"t": 5.0, "values": [3.0, 4.0]}, {"t": 6.0, "values": [3.0, 4.0]}]}],
				 "shape": "gentle_start"}""".formatted(A, B, B, C)));
		assertEquals(Ease.Shape.GENTLE_START, graph.shape());
		Graph.Stretch first = graph.stretches().getFirst(), waits = graph.stretches().getLast();
		assertEquals(List.of(A, B), List.of(first.from(), first.to()));
		assertTrue(first.degrees() && first.hasSpeed());
		assertEquals(4, first.seconds());
		assertEquals(0.25, Objects.requireNonNull(first.leaves()).reach());
		assertEquals(2, Objects.requireNonNull(first.arrives()).pace());
		assertEquals(4, first.points().getLast().values()[1]);
		assertNull(waits.leaves());
		assertFalse(waits.hasSpeed());
		assertTrue(Double.isNaN(waits.points().getFirst().speed()));
	}

	@Test
	void aSceneKnowsWhereItsVideoIs() {
		Scene scene = scene();
		assertEquals(0, scene.begins());
		assertEquals(5, scene.ends());
		Scene set = scene.withRange(0, 1.0, null);
		assertEquals(4, set.seconds());
		assertEquals(0, scene.withTracks(List.of()).seconds());
	}
}
