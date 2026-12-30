package teseract.editor.model;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import teseract.editor.model.Scene.Key;
import teseract.editor.model.Scene.Track;

/** Rows that are shown alone or locked, and what is done with many keyframes at once. */
class RowsTest {
	private static final UUID A = new UUID(1, 1), B = new UUID(1, 2), C = new UUID(1, 3), D = new UUID(1, 4);

	private static Track track(int id, Kind kind, boolean on, Key... keys) {
		return new Track(new UUID(0, id), kind, "one", 0, on, new com.google.gson.JsonObject(), List.of(keys));
	}

	private static Key key(UUID id, double t) {
		return new Key(id, t, new Value(70), Way.HERMITE, null, new Value(6));
	}

	private static Scene scene(Track... tracks) {
		return Scene.read(new FakeCore().scene).withTracks(List.of(tracks));
	}

	private static final Track FOV = track(1, Kind.FOV, true, key(A, 1), key(B, 2), key(C, 5)), ROLL = track(2, Kind.ROLL, true, key(D, 2)), SPEED = track(3, Kind.SPEED, true), OFF = track(4, Kind.CAMERA, false);
	private static final Scene ALL = scene(FOV, ROLL, SPEED, OFF);

	@Test
	void oneRowAloneKeepsTheMomentAndTheCamera() {
		Rows rows = new Rows();
		assertNull(rows.only(ALL), "the whole scene");
		rows.alone(FOV, false);
		assertEquals(List.of(FOV.id(), SPEED.id(), OFF.id()), rows.only(ALL));
		assertTrue(rows.isSeen(FOV) && rows.isSeen(SPEED) && !rows.isSeen(ROLL) && !rows.isSeen(OFF), "what is off stays off");
		rows.alone(ROLL, false);
		assertEquals(4, rows.only(ALL).size());
		rows.alone(ROLL, true);
		assertTrue(rows.isAlone(ROLL.id()) && !rows.isAlone(FOV.id()), "the only one");
		rows.alone(ROLL, true);
		assertFalse(rows.isAlone(), "once more shows all of them");
		rows.alone(FOV, false);
		rows.keep(scene(ROLL));
		assertNull(rows.only(scene(ROLL)), "a row that is gone leaves nobody before an empty picture");
	}

	@Test
	void whoChoosesACameraSeesNoOtherOne() {
		Track camera = track(5, Kind.CAMERA, true), follow = track(6, Kind.TRACK_ENTITY, true), fog = track(7, Kind.FOG, true);
		Scene scene = scene(camera, follow, FOV, fog, SPEED);
		Rows rows = new Rows();
		rows.alone(fog, false);
		assertEquals(List.of(camera.id(), follow.id(), fog.id(), SPEED.id()), rows.only(scene));
		rows.alone(camera, true);
		assertEquals(List.of(camera.id(), SPEED.id()), rows.only(scene));
		assertTrue(rows.leavesOut(follow) && !rows.leavesOut(camera));
		rows.alone(follow, false);
		assertEquals(List.of(camera.id(), follow.id(), SPEED.id()), rows.only(scene));
	}

	@Test
	void whatIsLockedIsNotPicked() {
		Rows rows = new Rows();
		rows.lock(FOV.id(), true);
		assertTrue(rows.holds(ALL, A) && !rows.holds(ALL, D));
		assertEquals(List.of(D), rows.free(ALL, List.of(A, B, D)));
		rows.lock(FOV.id(), false);
		assertEquals(3, rows.free(ALL, List.of(A, B, D)).size());
	}

	private static List<Double> times(List<Desk.Put> all) {
		return all.stream().map(Desk.Put::t).toList();
	}

	@Test
	void copiesStandBesideWhatIsThere() {
		Picks picks = new Picks();
		picks.only(List.of(A, D));
		List<Desk.Put> all = picks.copied(ALL, 3);
		assertEquals(List.of(4.0, 5.0), times(all));
		assertTrue(all.stream().allMatch(one -> one.id() == null && one.way() == Way.HERMITE && one.out() != null));
		assertEquals(List.of(FOV.id(), ROLL.id()), all.stream().map(Desk.Put::track).toList());
		assertNull(picks.copied(ALL, 0), "not on the ones they are taken from");
		assertNull(picks.copied(ALL, 1), "nor on another one");
		assertNull(picks.copied(ALL, -1.5));
	}

	@Test
	void stretchingKeepsOneEndAndTheShareOfEach() {
		Picks picks = new Picks();
		picks.only(List.of(A));
		assertNull(picks.span(ALL), "one has no length");
		picks.only(List.of(A, B, D));
		assertArrayEquals(new double[] {1, 2}, picks.span(ALL));
		List<Desk.Put> all = picks.stretched(ALL, 1, 3);
		assertEquals(List.of(1.0, 4.0, 4.0), times(all));
		assertEquals(new Value(2), all.get(1).out(), "three times as long, a third as steep");
		assertNull(picks.stretched(ALL, 1, 4), "on the one at 5 seconds, which is not picked");
		assertNull(picks.stretched(ALL, 2, 3), "before the beginning");
		assertNull(picks.stretched(ALL, 1, 0));
		assertNull(picks.stretched(ALL, 1, -1));
		assertNull(picks.stretched(ALL, 1, Double.NaN));
		assertEquals(List.of(1.0, 6.0, 6.0), times(picks.stretched(ALL, 1, 5)), "past another one it may go, as in the core");
	}

	@Test
	void theCoreHearsWhatWasStretched() {
		FakeCore core = new FakeCore();
		Desk desk = new Desk(core, FakeCore.SCENE, new Desk.Listener() {
			@Override
			public void changed() {}

			@Override
			public void failed(Throwable why) {}

			@Override
			public void gone() {}
		});
		core.all();
		desk.stretch(List.of(A, B), 1, 3, List.of());
		FakeCore.Call call = core.next();
		assertEquals("keyframes_stretch", call.tool());
		assertEquals("{\"keyframe_ids\":[\"" + A + "\",\"" + B + "\"],\"pivot\":1.0,\"factor\":3.0,\"scene_id\":\"" + FakeCore.SCENE + "\"}", call.args().toString());
	}

	@Test
	void theTimelineShowsWhatIsPicked() {
		Axis axis = new Axis();
		axis.length(100);
		axis.show(40, 50);
		assertTrue(axis.from() < 40 && axis.from() > 37 && axis.to() > 50 && axis.to() < 53, axis.from() + " " + axis.to());
		axis.show(30, 30);
		assertTrue(axis.from() < 30 && axis.to() > 30);
	}
}
