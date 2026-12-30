package teseract.editor.model;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import teseract.editor.model.Scene.Key;
import teseract.editor.model.Scene.Track;
import teseract.link.Cameras;

/** A view that somebody puts down. */
class KeptTest {
	private static final Value VIEW = new Value(1, 70, 3, -170, 10);
	private static final Kept KEPT = new Kept(4, VIEW);

	private static Track track(int id, Kind kind, boolean on, double... times) {
		Track like = Scene.read(new FakeCore().scene).tracks().getFirst();
		List<Key> keys = new ArrayList<>();
		for (double t : times) keys.add(new Key(new UUID(id, Math.round(t * 10)), t, new Value(new double[kind.fields.size()]), Way.LINEAR, null, null));
		return new Track(new UUID(0, id), kind, "one", 0, on, like.settings(), keys);
	}

	private static Scene scene(Track... tracks) {
		return Scene.read(new FakeCore().scene).withTracks(List.of(tracks));
	}

	private static Cameras.Camera camera(double x, double yaw, double pitch) {
		return new Cameras.Camera(x, 70, 3, yaw, pitch, 0, 70, 0, 0, null, false, null);
	}

	@Test
	void oneThatIsThereTakesTheViewAndKeepsItsWay() {
		Track track = track(1, Kind.CAMERA, true, 2, 4);
		Desk.Put over = KEPT.put(track), fresh = new Kept(3, VIEW).put(track);
		assertEquals(track.keys().get(1).id(), over.id());
		assertEquals(VIEW, over.value());
		assertEquals(Way.LINEAR, over.way());
		assertNull(fresh.id());
		assertEquals(3, fresh.t());
	}

	@Test
	void theSceneShowsItWhenTheCoreSaysSo() {
		Scene scene = scene(track(1, Kind.CAMERA, true, 4));
		assertTrue(KEPT.isShown(scene, camera(1, 190, 10)), "the core lets angles grow beyond a turn");
		assertFalse(KEPT.isShown(scene, camera(1.2, -170, 10)));
		assertFalse(KEPT.isShown(scene, camera(1, -168, 10)));
		assertFalse(KEPT.isShown(scene, null));
		Track shake = track(2, Kind.CAMERA_SHAKE, true, 0, 9);
		shake = shake.with(shake.keys().stream().map(one -> one.with(new Value(3, 1))).toList());
		assertTrue(KEPT.isShown(scene(track(1, Kind.CAMERA, true, 4), shake), camera(1, -168, 10)), "a shake lies over it");
	}

	@Test
	void itIsKnownWhatElseHasTheCamera() {
		Track own = track(1, Kind.CAMERA, true, 4), off = track(1, Kind.CAMERA, false, 4), other = track(2, Kind.CAMERA, true, 0), empty = track(3, Kind.CAMERA, true), orbit = track(4, Kind.ORBIT, true, 3, 5), later = track(5, Kind.TRACK_ENTITY, true, 6, 9);
		assertNull(KEPT.hidden(scene(empty, own, other, later), own));
		assertEquals(Kept.Hidden.OFF, KEPT.hidden(scene(off), off));
		assertEquals(Kept.Hidden.ABOVE, KEPT.hidden(scene(other, own), own));
		assertEquals(Kept.Hidden.MOVES, KEPT.hidden(scene(own, orbit), own));
	}

	private static final Kept LEANT = new Kept(4, VIEW, 12);

	private static List<List<Double>> puts(Desk.OnTrack all) {
		return all.keys().stream().map(one -> List.of(one.t(), one.value().get(0))).toList();
	}

	@Test
	void aLeanLeavesTheOtherViewsUpright() {
		Track camera = track(1, Kind.CAMERA, true, 0, 2, 4, 7, 9);
		Desk.OnTrack fresh = LEANT.lean(scene(camera), camera, "Roll");
		assertNull(fresh.track(), "there is no row for it yet");
		assertEquals(List.of(List.of(2.0, 0.0), List.of(4.0, 12.0), List.of(7.0, 0.0)), puts(fresh));
		assertEquals(List.of(List.of(4.0, 12.0)), puts(LEANT.lean(scene(), null, "Roll")), "the first view of a scene");
		Track empty = track(2, Kind.ROLL, true), off = track(3, Kind.ROLL, false, 1), row = track(4, Kind.ROLL, true, 1, 4);
		assertEquals(empty.id(), LEANT.lean(scene(off, empty, camera), camera, "Roll").track());
		assertEquals(3, LEANT.lean(scene(off, empty, camera), camera, "Roll").keys().size());
		Desk.OnTrack over = LEANT.lean(scene(empty, row, camera), camera, "Roll");
		assertEquals(row.id(), over.track(), "the one that the video shows");
		assertEquals(List.of(List.of(4.0, 12.0)), puts(over));
		assertEquals(row.keys().get(1).id(), over.keys().getFirst().id());
		assertEquals(new Desk.Stays(2.0, false, 7.0), over.stays(), "the views beside it keep the lean that they have");
		assertNull(new Kept(3, VIEW, 5).lean(scene(row), camera, "Roll").keys().getFirst().id());
	}

	@Test
	void aLeanWaitsWhereTheCameraDoes() {
		Track still = track(1, Kind.CAMERA, true, 0, 4, 9), row = track(2, Kind.ROLL, true, 0, 9);
		still = still.with(still.keys().stream().map(one -> one.with(Way.HOLD)).toList());
		List<Desk.Put> fresh = LEANT.lean(scene(still), still, "Roll").keys();
		assertEquals(java.util.Arrays.asList(Way.HOLD, Way.HOLD, null), fresh.stream().map(Desk.Put::way).toList(), "it cuts to the view and away from it");
		Desk.OnTrack more = LEANT.lean(scene(row, still), still, "Roll");
		assertEquals(new Desk.Stays(0.0, true, 9.0), more.stays());
		assertEquals(Way.HOLD, more.keys().getFirst().way());
	}

	@Test
	void aLeanDoesNotStopWhatTheRowDoes() {
		Track still = track(1, Kind.CAMERA, true, 0, 4, 9), row = track(2, Kind.ROLL, true, 0, 6);
		still = still.with(still.keys().stream().map(one -> one.with(Way.HOLD)).toList());
		assertNull(LEANT.lean(scene(row, still), still, "Roll").keys().getFirst().way(), "it goes on to the keyframe at 6");
		Track orbit = track(3, Kind.ORBIT, true, 1, 3);
		assertEquals(new Desk.Stays(3.0, true, 9.0), LEANT.lean(scene(orbit, row, still), still, "Roll").stays(), "after the ride the camera stands still");
	}

	@Test
	void aLeanStandsWhereTheCameraHasNoFurtherKeyframe() {
		Track own = track(1, Kind.CAMERA, true, 4), ride = track(2, Kind.ORBIT, true, 8, 9), early = track(3, Kind.ORBIT, true, 1, 2), below = track(4, Kind.CAMERA, true, 3, 6);
		Desk.OnTrack all = LEANT.lean(scene(own, below, ride, early), own, "Roll");
		assertEquals(List.of(List.of(2.0, 0.0), List.of(4.0, 12.0), List.of(8.0, 0.0)), puts(all), "nobody sees the row below");
		assertEquals(java.util.Arrays.asList(Way.HOLD, Way.HOLD, null), all.keys().stream().map(Desk.Put::way).toList());
	}

	@Test
	void itIsKnownBeforeWhetherAnotherCameraIsThere() {
		Track own = track(1, Kind.CAMERA, true), other = track(2, Kind.CAMERA, true, 0), orbit = track(3, Kind.ORBIT, true, 3, 5);
		assertNull(KEPT.willHide(scene(own, other), own), "it will be the first one");
		assertEquals(Kept.Hidden.ABOVE, KEPT.willHide(scene(other, own), own));
		assertEquals(Kept.Hidden.MOVES, KEPT.willHide(scene(orbit), null));
		assertNull(KEPT.willHide(scene(other), null), "a new one lies on top");
	}

	@Test
	void aLeanLeavesWhatFollowsSomebodyUpright() {
		Track orbit = track(1, Kind.ORBIT, true, 0, 3), off = track(2, Kind.ORBIT, false, 3.5, 6), empty = track(3, Kind.CAMERA, true);
		assertEquals(List.of(List.of(3.0, 0.0), List.of(4.0, 12.0)), puts(LEANT.lean(scene(orbit, off, empty), empty, "Roll")));
	}

	@Test
	void aLeanIsThereWhenTheSceneLeans() {
		Scene scene = scene(track(1, Kind.CAMERA, true, 4));
		assertFalse(LEANT.isShown(scene, camera(1, -170, 10)));
		assertTrue(LEANT.isShown(scene, new Cameras.Camera(1, 70, 3, -170, 10, 372, 70, 0, 0, null, false, null)));
	}

	@Test
	void itGoesToTheTrackThatIsMeant() {
		Track off = track(1, Kind.CAMERA, false, 1), empty = track(2, Kind.CAMERA, true), shown = track(3, Kind.CAMERA, true, 1), last = track(4, Kind.CAMERA, true, 1), fov = track(5, Kind.FOV, true, 1);
		Scene scene = scene(fov, off, empty, shown, last);
		Picks picks = new Picks();
		assertEquals(shown, Kept.track(scene, picks), "what the video shows");
		picks.track(empty.id());
		assertEquals(empty, Kept.track(scene, picks));
		picks.only(List.of(last.keys().getFirst().id()));
		assertEquals(last, Kept.track(scene, picks), "the one with a picked keyframe");
		picks.track(fov.id());
		assertEquals(shown, Kept.track(scene, picks));
		assertEquals(empty, Kept.track(scene(off, empty), new Picks()));
		assertEquals(off, Kept.track(scene(off), new Picks()));
		assertNull(Kept.track(scene(fov), new Picks()));
	}
}
