package teseract.editor.model;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import teseract.editor.model.Scene.Key;
import teseract.editor.model.Scene.Track;
import teseract.link.CoreFailure;

class DeskTest {
	private final FakeCore core = new FakeCore();
	private final List<String> failures = new ArrayList<>();
	private int changes, gone;
	private final Desk desk = new Desk(core, FakeCore.SCENE, new Desk.Listener() {
		@Override
		public void changed() {
			changes++;
		}

		@Override
		public void failed(Throwable why) {
			failures.add(Desk.code(why));
		}

		@Override
		public void gone() {
			gone++;
		}
	});

	private Scene scene() {
		return Objects.requireNonNull(desk.scene());
	}

	private List<Double> times() {
		return Objects.requireNonNull(scene().track(FakeCore.FOV)).keys().stream().map(Key::t).toList();
	}

	private static Desk.Put fresh(double t) {
		return new Desk.Put(FakeCore.FOV, Kind.FOV, null, t, new Value(60), null, null, null);
	}

	@Test
	void anEditIsSeenAtOnceAndStaysUntilTheCoreHasIt() {
		assertNull(desk.scene());
		core.all();
		assertEquals(List.of(), times());
		desk.put(List.of(fresh(2)));
		assertEquals(List.of(2.0), times());
		assertTrue(desk.isBusy());
		// The core has done it, but its scene is still on the way.
		core.next();
		assertEquals(List.of(2.0), times());
		core.all();
		assertEquals(List.of(2.0), times());
		assertFalse(desk.isBusy());
		assertTrue(changes >= 2);
	}

	@Test
	void anAnswerFromBeforeTheEditDoesNotTakeItAway() {
		core.all();
		// Somebody else changed something. The question is on its way when the user makes an edit.
		desk.changed();
		FakeCore.Call old = core.open.remove();
		var before = core.scene.deepCopy();
		desk.put(List.of(fresh(3)));
		core.next();
		old.answer().complete(before);
		assertEquals(List.of(3.0), times(), "the old answer has no such keyframe, the user still sees it");
		core.all();
		assertEquals(List.of(3.0), times());
		assertFalse(desk.isBusy());
	}

	@Test
	void editsGoOutOneAfterTheOther() {
		core.all();
		desk.put(List.of(fresh(1)));
		desk.put(List.of(fresh(2), fresh(3)));
		desk.rename("two");
		assertEquals(1, core.open.size());
		assertEquals(List.of(1.0, 2.0, 3.0), times());
		assertEquals("two", scene().name());
		core.all();
		assertEquals(List.of("keyframe_set", "keyframes_set_bulk", "scene_rename"), core.edits());
		assertEquals(List.of(1.0, 2.0, 3.0), times());
	}

	/** Somebody puts a view down, moves on a little and puts it down again before the core has answered. */
	@Test
	void aKeyframeThatTheCoreDoesNotKnowYetCanBeChanged() {
		core.all();
		desk.put(List.of(fresh(1)));
		Scene.Track track = Objects.requireNonNull(scene().track(FakeCore.FOV));
		assertTrue(Desk.isNotYet(track.keys().getFirst().id()));
		desk.put(List.of(Desk.Put.change(track, track.keys().getFirst().with(new Value(30)))));
		core.next();
		core.all();
		assertEquals(List.of(), failures);
		List<Key> keys = Objects.requireNonNull(scene().track(FakeCore.FOV)).keys();
		assertEquals(1, keys.size());
		assertEquals(30, keys.getFirst().value().get(0));
		assertFalse(Desk.isNotYet(keys.getFirst().id()));
		// Moved to another moment it is not simply the one that is there: without its id there would be two.
		desk.put(List.of(fresh(5)));
		track = Objects.requireNonNull(scene().track(FakeCore.FOV));
		desk.put(List.of(Desk.Put.change(track, track.keys().getLast().at(6))));
		core.next();
		while (!core.open.getFirst().tool().equals("keyframe_set")) core.next();
		assertTrue(core.open.getFirst().args().has("keyframe_id"));
		core.fail("not_found");
		core.all();
		assertEquals(List.of("not_found"), failures);
		assertEquals(List.of(1.0, 5.0), times());
		track = Objects.requireNonNull(scene().track(FakeCore.FOV));
		// One that the core knows is named, or it would come back after somebody else has removed it.
		desk.put(List.of(Desk.Put.change(track, keys.getFirst())));
		assertEquals(keys.getFirst().id().toString(), core.open.getFirst().args().get("keyframe_id").getAsString());
		core.all();
	}

	@Test
	void whatTheCoreRefusesDisappearsWithAWord() {
		core.all();
		desk.put(List.of(fresh(1)));
		core.fail("invalid_argument");
		assertEquals(List.of("invalid_argument"), failures);
		assertEquals(List.of(), times());
		core.all();
		assertFalse(desk.isBusy());
	}

	@Test
	void editsWaitForTheNextCore() {
		core.all();
		desk.put(List.of(fresh(1)));
		core.breaks();
		desk.put(List.of(fresh(2)));
		assertEquals(List.of(1.0, 2.0), times(), "nothing is lost from the screen");
		assertEquals(List.of(), failures);
		core.linked = true;
		desk.linked();
		core.all();
		assertEquals(List.of(1.0, 2.0), times());
		assertFalse(desk.isBusy());
	}

	@Test
	void whatCannotBeSaidTwiceIsReported() {
		core.all();
		desk.addTrack(Kind.ROLL, "roll", 0, null, List.of()).exceptionally(_ -> null);
		core.breaks();
		assertEquals(List.of(CoreFailure.NO_LINK), failures);
		core.linked = true;
		desk.linked();
		core.all();
		assertEquals(1, core.heard.stream().filter("track_add"::equals).count());
	}

	@Test
	void draggingIsShownAndSendsNothing() {
		core.all();
		desk.put(List.of(fresh(1)));
		core.all();
		Track track = Objects.requireNonNull(scene().track(FakeCore.FOV));
		int heard = core.heard.size();
		for (int i = 0; i < 20; i++) desk.drag(Desk.looks(List.of(Desk.Put.change(track, track.keys().getFirst().at(1 + i * 0.1)))));
		assertEquals(2.9, times().getFirst(), 1e-9);
		assertEquals(heard, core.heard.size());
		desk.drag(null);
		assertEquals(List.of(1.0), times());
	}

	@Test
	void aChangedKeyframeKeepsItsId() {
		core.all();
		desk.put(List.of(fresh(1)));
		core.all();
		Track track = Objects.requireNonNull(scene().track(FakeCore.FOV));
		UUID id = track.keys().getFirst().id();
		desk.put(List.of(Desk.Put.change(track, track.keys().getFirst().at(4).with(Way.HOLD))));
		core.all();
		Key now = Objects.requireNonNull(scene().track(FakeCore.FOV)).keys().getFirst();
		assertEquals(id, now.id());
		assertEquals(4, now.t());
		assertEquals(Way.HOLD, now.way());
	}

	@Test
	void aDeletedSceneIsReported() {
		core.all();
		desk.changed();
		core.fail("not_found");
		assertEquals(1, gone);
	}

	@Test
	void removingWhatIsGoneAlreadyIsNoError() {
		core.all();
		desk.removeKeys(List.of(UUID.randomUUID()));
		core.fail("not_found");
		core.all();
		assertEquals(List.of(), failures);
	}

	@Test
	void manyKeyframesAreRemovedAtOnce() {
		core.all();
		desk.put(List.of(fresh(1), fresh(2), fresh(3)));
		core.all();
		List<Key> keys = Objects.requireNonNull(scene().track(FakeCore.FOV)).keys();
		desk.removeKeys(List.of(keys.get(0).id(), keys.get(2).id()));
		assertEquals(List.of(2.0), times());
		assertEquals("keyframes_remove_bulk", core.edits().getLast());
		assertEquals(2, core.edits().size());
	}

	@Test
	void aTrackComesWithItsKeyframes() {
		core.all();
		var ids = desk.addTrack(Kind.FOV, "fov", 0, null, List.of(fresh(1), fresh(2)));
		assertFalse(core.open.element().args().getAsJsonArray("keyframes").get(0).getAsJsonObject().has("track_id"));
		core.all();
		assertEquals(2, ids.join().size());
		assertEquals(List.of("track_add_with_keyframes"), core.edits());
	}

	// ---- undo

	@Test
	void undoAndRedoAreWhatTheCoreHasNext() {
		core.history("human keyframe_set", "ai:x keyframe_set", "human keyframe_set undone", "human keyframe_set undone");
		core.all();
		assertEquals("ai:x", Objects.requireNonNull(desk.undoable()).by().text());
		desk.undo();
		assertEquals("human", Objects.requireNonNull(desk.undoable()).by().text());
		desk.undo();
		assertFalse(desk.canUndo());
		desk.undo();
		desk.redo();
		assertTrue(desk.canUndo() && desk.canRedo());
		core.all();
		assertEquals(List.of("undo", "undo", "redo"), core.edits());
	}

	/** The edit goes to the core as well, so that it can be done again. */
	@Test
	void anEditThatIsStillOnItsWayCanBeUndone() {
		core.all();
		assertFalse(desk.canUndo());
		desk.put(List.of(fresh(1)));
		desk.put(List.of(fresh(2)));
		assertTrue(desk.canUndo());
		assertNull(desk.undoable(), "nobody has said what it is yet");
		desk.undo();
		assertEquals(List.of(1.0), times());
		desk.undo();
		assertEquals(List.of(), times());
		desk.redo();
		assertEquals(List.of(1.0), times());
		desk.redo();
		assertFalse(desk.canRedo());
		desk.undo();
		assertEquals(List.of(1.0), times());
		core.all();
		assertEquals(List.of("keyframe_set", "keyframe_set", "undo", "undo", "redo", "redo", "undo"), core.edits());
	}

	@Test
	void undoingWhatTheCoreRefusesTakesBackNothingElse() {
		core.history("human keyframe_set");
		core.all();
		desk.put(List.of(fresh(1)));
		desk.undo();
		core.fail("invalid_argument");
		core.all();
		assertEquals(List.of("keyframe_set"), core.edits());
		assertNotNull(desk.undoable());
	}

	private List<String> kept() {
		return desk.undelivered().stream().map(Desk.Edit::tool).toList();
	}

	/** By then the last step may be somebody else's. An undo is only kept with the edit that it is about, and then neither of them is needed. */
	@Test
	void anUndoIsNeverKeptForLater() {
		core.history("ai:x keyframe_set", "human keyframe_set");
		core.all();
		desk.put(List.of(fresh(1)));
		desk.put(List.of(fresh(2)));
		desk.undo();
		desk.undo();
		desk.undo();
		assertEquals(List.of(), times());
		core.breaks();
		assertEquals(List.of(), kept());
		assertEquals(List.of("NotUndone"), failures, "the step from before is there again, and that is said once");
		assertEquals("human", Objects.requireNonNull(Objects.requireNonNull(desk.scene()).undoable()).by().text());
	}

	/** Without a core only what it has not heard yet can be undone. The rest is not ours alone. */
	@Test
	void withoutACoreOnlyWhatWaitsCanBeUndone() {
		core.history("human keyframe_set", "human keyframe_set undone");
		core.all();
		core.breaks();
		assertFalse(desk.canUndo() || desk.canRedo());
		desk.put(List.of(fresh(1)));
		desk.put(List.of(fresh(2)));
		desk.undo();
		desk.undo();
		assertEquals(List.of(), times());
		assertFalse(desk.canUndo());
		desk.redo();
		assertEquals(List.of(1.0), times());
		assertEquals(List.of("keyframe_set"), kept());
		core.linked = true;
		desk.linked();
		core.all();
		assertEquals(List.of("keyframe_set"), core.edits());
		assertEquals(List.of(1.0), times());
		assertEquals(List.of(), failures);
	}

	@Test
	void anUndoWaitsForItsEditAlsoWhenTheSceneIsLeft() {
		core.history("ai:x keyframe_set");
		core.all();
		desk.put(List.of(fresh(1)));
		desk.undo();
		desk.close(quiet());
		assertEquals(List.of("keyframe_set"), core.edits());
		core.fail("invalid_argument");
		core.all();
		assertFalse(core.edits().contains("undo"), "it would take back the step of the AI");
		assertTrue(desk.isDelivered());
	}

	/** The scene was left before this undo went out, so nobody lets go of it for us. */
	@Test
	void whatComesLateLetsGoOfTheScene() {
		core.all();
		desk.put(List.of(fresh(1)));
		desk.undo();
		desk.close(quiet());
		core.all();
		assertEquals(List.of("keyframe_set", "undo", "turn_release"), core.edits());
	}

	private Desk.Listener quiet() {
		return new Desk.Listener() {
			@Override
			public void changed() {}

			@Override
			public void failed(Throwable why) {
				failures.add(Desk.code(why));
			}

			@Override
			public void gone() {}
		};
	}

	@Test
	void theTurnOfAnAiIsTakenBackOnceAndByItsName() {
		core.scene.addProperty("ai_turn", FakeCore.TURN.toString());
		core.all();
		assertTrue(desk.canUndoAiTurn());
		var done = Objects.requireNonNull(desk.undoAiTurn());
		assertEquals(FakeCore.TURN.toString(), core.open.element().args().get("turn_id").getAsString());
		assertFalse(desk.canUndoAiTurn());
		assertNull(desk.undoAiTurn(), "pressed twice");
		core.next();
		assertFalse(desk.canUndoAiTurn(), "until the scene is there again");
		core.all();
		assertTrue(done.join().changed());
		assertFalse(desk.canUndoAiTurn());
		assertEquals(1, core.edits().size());
	}

	// ---- turns

	/** The core sends an answer after what it said in between, although it had made it before. */
	@Test
	void anOldAnswerDoesNotBringBackAnOldTurn() {
		core.all();
		desk.changed();
		FakeCore.Call old = core.open.remove();
		var before = core.scene.deepCopy();
		desk.turn(new teseract.link.Facts.Turn(FakeCore.TURN, "human", java.time.Instant.now(), true));
		assertEquals("human", scene().turn().holder());
		old.answer().complete(before);
		assertEquals("human", scene().turn().holder());
	}

	// ---- leaving

	/** So that the core has them before it hears that nobody is here any more. Otherwise they would take the turn again. */
	@Test
	void everythingGoesOutBeforeTheSceneIsLeft() {
		core.all();
		for (int i = 1; i <= 3; i++) desk.put(List.of(fresh(i)));
		Outbox outbox = new Outbox(core, java.nio.file.Path.of("nowhere"), teller);
		outbox.close(desk);
		assertEquals(3, core.edits().size());
		assertFalse(outbox.isEmpty());
		core.all();
		assertTrue(outbox.isEmpty());
		assertEquals(3, core.edits().size(), "the core lets go of the scene by itself");
	}

	@Test
	void whatWasDoneWithoutACoreGoesOutAfterTheSceneWasLeft() throws java.io.IOException {
		core.all();
		core.breaks();
		desk.put(List.of(fresh(1)));
		desk.put(List.of(fresh(2)));
		Outbox outbox = new Outbox(core, java.nio.file.Path.of("nowhere"), teller);
		outbox.close(desk);
		assertEquals(List.of(), core.edits());
		core.linked = true;
		outbox.linked();
		core.all();
		assertEquals(List.of("keyframe_set", "keyframe_set", "turn_release"), core.edits());
		assertTrue(outbox.isEmpty());
		assertEquals(List.of(), failures);
	}

	@Test
	void theLinkBreaksWhileTheSceneIsLeft() throws java.io.IOException {
		core.all();
		for (int i = 1; i <= 3; i++) desk.put(List.of(fresh(i)));
		Outbox outbox = new Outbox(core, java.nio.file.Path.of("nowhere"), teller);
		outbox.close(desk);
		core.next();
		core.breaks();
		core.linked = true;
		outbox.linked();
		List<Double> again = core.open.stream().filter(one -> one.tool().equals("keyframe_set")).map(one -> one.args().get("t").getAsDouble()).toList();
		assertEquals(List.of(2.0, 3.0), again, "in the same order");
		core.all();
		assertTrue(outbox.isEmpty());
	}

	@Test
	void aSceneThatIsOpenedAgainStillShowsThem() throws java.io.IOException {
		core.all();
		core.breaks();
		desk.put(List.of(fresh(1)));
		Outbox outbox = new Outbox(core, java.nio.file.Path.of("nowhere"), teller);
		outbox.close(desk);
		Desk again = outbox.open(FakeCore.SCENE, new Desk.Listener() {
			@Override
			public void changed() {}

			@Override
			public void failed(Throwable why) {}

			@Override
			public void gone() {}
		});
		assertEquals(1, Objects.requireNonNull(Objects.requireNonNull(again.scene()).track(FakeCore.FOV)).keys().size());
		assertTrue(outbox.isEmpty());
		core.linked = true;
		again.linked();
		core.all();
		assertEquals(List.of("keyframe_set"), core.edits(), "it is open, so nobody lets go of it");
	}

	private final List<String> told = new ArrayList<>();
	private final Outbox.Teller teller = new Outbox.Teller() {
		@Override
		public void lost(@org.jspecify.annotations.Nullable String scene, List<Desk.Edit> edits, Throwable why) {
			told.add("lost in " + scene + ": " + edits.stream().map(Desk.Edit::tool).toList() + " " + Desk.code(why));
		}

		@Override
		public void saved(int edits) {
			told.add("saved " + edits);
		}

		@Override
		public void savedAfterAll(@org.jspecify.annotations.Nullable String scene) {
			told.add("after all " + scene);
		}

		@Override
		public void unreadable(Path file, Exception why) {
			told.add("unreadable " + file.getFileName().toString().replaceAll("-[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}|-[0-9a-f]{8}$", "*"));
		}
	};

	private static List<Path> in(Path folder) throws IOException {
		try (var all = Files.list(folder)) {
			return all.toList();
		}
	}

	/** A game without a core that closes with these keyframes. */
	private void leaves(Path folder, double... times) throws IOException {
		FakeCore game = new FakeCore();
		Desk desk = new Desk(game, FakeCore.SCENE, quiet());
		game.all();
		game.breaks();
		for (double t : times) desk.put(List.of(fresh(t)));
		new Outbox(game, folder, teller).quit(desk, _ -> fail("there is nobody to wait for"));
	}

	@Test
	void theGameClosesWithoutACoreAndTheNextOneSendsThem(@TempDir Path folder) throws IOException {
		Path data = folder.resolve("data");
		core.history("ai:x keyframe_set");
		core.all();
		core.breaks();
		desk.put(List.of(fresh(1)));
		desk.put(List.of(fresh(2)));
		desk.undo();
		desk.addTrack(Kind.ROLL, "roll", 0, null, List.of());
		new Outbox(core, data, teller).quit(desk, _ -> fail("there is nobody to wait for"));

		FakeCore next = new FakeCore();
		Outbox outbox = new Outbox(next, data, teller);
		outbox.linked();
		assertEquals(List.of(), told, "nothing is saved before the core says so");
		next.all();
		assertEquals(List.of("keyframe_set", "track_add", "turn_release"), next.edits());
		assertEquals(List.of("saved 2"), told);
		// Never twice.
		outbox.linked();
		new Outbox(next, data, teller).linked();
		assertEquals(3, next.edits().size());
		assertEquals(List.of(), in(data));
	}

	@Test
	void editsForASceneThatIsGoneAreNotLostWithoutAWord(@TempDir Path folder) throws IOException {
		leaves(folder, 1, 2);
		Outbox outbox = new Outbox(core, folder, teller);
		core.all();
		outbox.linked();
		core.fail("not_found");
		core.fail("not_found");
		core.all();
		assertEquals(List.of("lost in one: [keyframe_set, keyframe_set] not_found"), told);
		// The same in one game.
		told.clear();
		desk.put(List.of(fresh(1)));
		outbox.close(desk);
		core.fail("not_found");
		core.all();
		assertEquals(List.of("lost in one: [keyframe_set] not_found"), told);
	}

	@Test
	void twoGamesKeepTheirEditsBesideEachOther(@TempDir Path folder) throws IOException {
		leaves(folder, 1);
		leaves(folder, 2, 3);
		assertEquals(2, in(folder).size());
		// And two games look for them at the same time.
		FakeCore other = new FakeCore();
		Outbox second = new Outbox(other, folder, teller), first = new Outbox(core, folder, teller) {
			private boolean looked;

			@Override
			void move(Path from, Path to) throws IOException {
				if (!looked) {
					looked = true;
					second.linked();
				}
				super.move(from, to);
			}
		};
		core.all();
		first.linked();
		core.all();
		other.all();
		long all = java.util.stream.Stream.concat(core.edits().stream(), other.edits().stream()).filter(one -> one.equals("keyframe_set")).count();
		assertEquals(3, all, "each once");
		assertEquals(List.of(), in(folder));
	}

	/** The game that has taken the file crashes in the middle. The next one goes on where it was. */
	@Test
	void aCrashWhileTheyAreSentLosesNothing(@TempDir Path folder) throws IOException {
		FakeCore before = new FakeCore();
		Desk away = new Desk(before, FakeCore.SCENE, quiet());
		before.all();
		before.breaks();
		for (double t : new double[] {1, 2, 3}) away.put(List.of(fresh(t)));
		away.addTrack(Kind.ROLL, "roll", 0, null, List.of());
		new Outbox(before, folder, teller).quit(away, _ -> fail("there is nobody to wait for"));

		new Outbox(core, folder, teller, "1_1", _ -> false).linked();
		while (!core.open.element().tool().equals("keyframe_set")) core.next();
		core.next();
		assertEquals(1, in(folder).size(), "it stays until all of it is answered");
		// As long as that game lives, nobody else touches it.
		FakeCore other = new FakeCore();
		Outbox second = new Outbox(other, folder, teller, "2_2", _ -> false);
		second.linked();
		assertEquals(List.of(), other.edits());
		assertEquals(List.of(), told);

		Outbox third = new Outbox(other, folder, teller, "3_3", "1_1"::equals);
		third.linked();
		other.all();
		assertEquals(List.of("keyframe_set", "keyframe_set", "turn_release"), other.edits(), "the first one was answered, and a second track would be wrong");
		assertEquals(List.of("lost in one: [track_add] Unknown", "saved 2"), told);
		assertEquals(List.of(), in(folder));
	}

	/** The same if the game closes in an orderly way before the core has answered. */
	@Test
	void whatHasNoAnswerIsKeptWithoutBeingDoneTwice(@TempDir Path folder) throws IOException {
		core.all();
		desk.addTrack(Kind.ROLL, "roll", 0, null, List.of());
		new Outbox(core, folder, teller).quit(desk, _ -> {});
		FakeCore next = new FakeCore();
		new Outbox(next, folder, teller).linked();
		next.all();
		assertEquals(List.of(), next.edits());
		assertEquals(List.of("lost in one: [track_add] Unknown"), told);
		assertEquals(List.of(), in(folder));
	}

	@Test
	void aGameThatRunsIsNotGone(@TempDir Path folder) throws IOException {
		leaves(folder, 1);
		new Outbox(core, folder, teller).linked();
		FakeCore other = new FakeCore();
		new Outbox(other, folder, teller).linked();
		assertEquals(List.of(), other.edits(), "this program runs, so it still has the file");
		Path file = in(folder).getFirst();
		Files.move(file, file.resolveSibling("unsent-edits.json.taken-" + ProcessHandle.current().pid() + "_77-12345678"));
		new Outbox(other, folder, teller).linked();
		other.all();
		assertEquals(List.of("keyframe_set", "turn_release"), other.edits(), "another program had this number before");
	}

	/** Edits of an earlier game for the scene that is open here. */
	@Test
	void nobodyLetsGoOfASceneThatIsOpen(@TempDir Path folder) throws IOException {
		leaves(folder, 1);
		Outbox outbox = new Outbox(core, folder, teller);
		Desk open = outbox.open(FakeCore.SCENE, quiet());
		outbox.linked();
		core.all();
		assertEquals(List.of("keyframe_set"), core.edits());
		assertEquals(List.of("saved 1"), told);
		open.put(List.of(fresh(2)));
		outbox.close(open);
		core.all();
		assertTrue(outbox.isEmpty());
	}

	/** The core has done it, but the link broke before it could say so. */
	@Test
	void anUndoThatCameTooLateIsSaid() {
		core.all();
		int[] late = {0};
		Desk desk = new Desk(core, FakeCore.SCENE, new Desk.Listener() {
			@Override
			public void changed() {}

			@Override
			public void failed(Throwable why) {
				failures.add(Desk.code(why));
			}

			@Override
			public void gone() {}

			@Override
			public void savedAfterAll() {
				late[0]++;
			}
		});
		core.all();
		for (boolean saved : new boolean[] {false, true}) {
			desk.put(List.of(fresh(1)));
			core.breaks();
			desk.undo();
			if (saved) core.history("human keyframe_set");
			core.linked = true;
			desk.linked();
			core.all();
			assertEquals(saved ? 1 : 0, late[0]);
		}
		assertEquals(List.of(), failures);
		desk.linked();
		core.all();
		assertEquals(1, late[0], "once");
	}

	/** Whatever is wrong with the file, this game goes on, and says it once. */
	@Test
	void aDamagedFileStopsNothing(@TempDir Path folder) throws IOException {
		Files.writeString(folder.resolve("unsent-edits.json"), "{\"scenes\": [{\"scene_id\"");
		leaves(folder, 7);
		core.all();
		core.breaks();
		desk.put(List.of(fresh(1)));
		Outbox outbox = new Outbox(core, folder, teller);
		outbox.close(desk);
		core.linked = true;
		outbox.linked();
		core.all();
		assertTrue(outbox.isEmpty());
		assertEquals(List.of(1.0, 7.0), core.scene.getAsJsonArray("tracks").get(0).getAsJsonObject().getAsJsonArray("keyframes").asList().stream().map(one -> one.getAsJsonObject().get("t").getAsDouble()).toList());
		assertEquals(List.of("unreadable unsent-edits.json.damaged*", "saved 1"), told);
		assertEquals(1, in(folder).size(), "it is still there for whoever can read it");
		outbox.linked();
		assertEquals(2, told.size());
	}

	@Test
	void aFileThatCannotBeTakenStopsNothing(@TempDir Path folder) throws IOException {
		leaves(folder, 7);
		core.all();
		core.breaks();
		desk.put(List.of(fresh(1)));
		Outbox outbox = new Outbox(core, folder, teller) {
			@Override
			void move(Path from, Path to) throws IOException {
				throw new java.nio.file.AccessDeniedException(from.toString());
			}
		};
		outbox.close(desk);
		core.linked = true;
		outbox.linked();
		core.all();
		outbox.linked();
		core.all();
		assertTrue(outbox.isEmpty());
		assertEquals(List.of("unreadable unsent-edits*.json"), told, "said once");
		assertEquals(1, core.edits().stream().filter(one -> one.equals("keyframe_set")).count(), "what cannot be taken away would be sent again every time");
	}

	/** Files of the first version could have an undo in them. */
	@Test
	void anUndoInAFileIsNotSent(@TempDir Path folder) throws IOException {
		Files.writeString(folder.resolve("unsent-edits.json"), "{\"scenes\": [{\"scene_id\": \"" + FakeCore.SCENE + "\", \"edits\": [{\"tool\": \"undo\", \"args\": {\"scene_id\": \"" + FakeCore.SCENE + "\"}}]}]}");
		new Outbox(core, folder, teller).linked();
		core.all();
		assertEquals(List.of(), core.edits());
	}

	@Test
	void theGameWaitsAMomentForACoreThatIsThere(@TempDir Path folder) throws IOException {
		core.all();
		desk.put(List.of(fresh(1)));
		desk.put(List.of(fresh(2)));
		new Outbox(core, folder, teller).quit(desk, done -> {
			assertFalse(done.getAsBoolean());
			core.all();
			assertTrue(done.getAsBoolean());
		});
		assertEquals(List.of(), in(folder));
	}

	// ---- two turns of an AI

	/** The second half of a double click is not meant for the turn before. */
	@Test
	void aDoubleClickTakesBackOneTurn() {
		long[] now = {5};
		UUID last = FakeCore.TURN, before = new UUID(0, 21);
		core.scene.addProperty("ai_turn", last.toString());
		core.history("ai:x keyframe_set");
		core.all();
		Desk desk = new Desk(core, FakeCore.SCENE, quiet(), () -> now[0]);
		core.all();
		assertFalse(desk.isEarlierAiTurn());
		assertNotNull(desk.undoAiTurn());
		core.next();
		core.scene.addProperty("ai_turn", before.toString());
		core.history("ai:x keyframe_set", "human undo_ai_turn");
		now[0] += 2_000_000_000L;
		core.all();
		assertEquals(before, Objects.requireNonNull(desk.scene()).aiTurn());
		assertTrue(desk.isEarlierAiTurn());
		now[0] += 300_000_000L;
		assertFalse(desk.canUndoAiTurn());
		assertNull(desk.undoAiTurn());
		now[0] += 1_000_000_000L;
		assertTrue(desk.canUndoAiTurn(), "after a moment it can be meant");
		assertNotNull(desk.undoAiTurn());
	}

	@Test
	void whatAHandlePullsIsOnlyInThePicture() {
		core.all();
		Scene before = scene();
		desk.pull(List.of(fresh(2)));
		assertEquals(1, desk.held().size());
		assertSame(before, scene(), "the handle is measured against it");
		desk.frame();
		assertEquals(List.of(), desk.held(), "whoever pulls says so in every frame");
		desk.pull(List.of(fresh(2)));
		desk.hold(List.of(fresh(4)));
		desk.frame();
		assertEquals(4, desk.held().getFirst().t(), "what is held stays until it is let go");
		desk.drag(null);
		assertEquals(List.of(), desk.held());
		assertEquals(List.of(), core.edits());
	}
}
