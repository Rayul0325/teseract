package teseract.editor;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import teseract.air.Air;
import teseract.camera.ScenePlayer;
import teseract.camera.VideoClock;
import teseract.core.Core;
import teseract.core.CoreTexts;
import teseract.editor.model.Axis;
import teseract.editor.model.Clip;
import teseract.editor.model.Desk;
import teseract.editor.model.Flow;
import teseract.editor.model.Kept;
import teseract.editor.model.Keys.Action;
import teseract.editor.model.Kind;
import teseract.editor.model.Picks;
import teseract.editor.model.Rows;
import teseract.editor.model.Scene;
import teseract.editor.model.Shuttle;
import teseract.editor.model.Scene.Key;
import teseract.editor.model.Scene.Track;
import teseract.editor.model.Shelf;
import teseract.editor.model.Value;
import teseract.editor.model.Way;
import teseract.editor.ui.Picture;
import teseract.link.CameraWatch;
import teseract.link.Cameras;
import teseract.link.CoreError;
import teseract.link.Facts;
import teseract.preview.Thumbnails;
import teseract.replay.Replay;
import teseract.replay.Shows;
import teseract.replay.Viewer;

/**
 * One recording that is open in the editor, with the scene that is worked on: what is picked, where the video stands, from where it is seen. The screens draw it and tell it what the
 * user wants. Everything that is changed goes to the core.
 */
public final class Studio implements Desk.Listener, AutoCloseable {
	/** From where the recording is seen: the camera of the scene, one that the user flies, or the eyes of a player. */
	public enum View { SCENE, FREE, EYES }

	/** Something to say for a while. */
	public record Note(String text, String hint, boolean problem, long until) {}

	/** Somebody who can be followed. */
	public record Target(UUID id, String name, double distance) {}

	/** The scene is looked at in so many moments for the timeline. */
	private static final int MOMENTS = 4096;
	private static final long NOTE = 9_000_000_000L, SETTLED = 300_000_000L;
	/** A new track that works only between keyframes gets two, so far apart. */
	private static final double APART = 3;
	/** So wide are the pictures of scenes, in units. */
	static final int THUMB = 96;

	private static @Nullable Clip clip;

	private Facts.RecordingInfo info;
	private final @Nullable Replay replay;
	private final @Nullable CoreError noPicture;
	private final Shelf shelf;
	private final Minecraft game = Minecraft.getInstance();
	private final VideoClock own = new VideoClock();
	private @Nullable Desk desk;
	private @Nullable ScenePlayer player;
	private @Nullable CameraWatch watch;
	private final TreeMap<Integer, Cameras> parts = new TreeMap<>();
	private @Nullable Flow flow;
	private double asked, reach = 1;
	private View view = View.SCENE;
	private final Picks picks = new Picks();
	private List<UUID> wanted = List.of();
	private final Axis axis = new Axis();
	private final Map<UUID, Double> stood = new HashMap<>();
	private final ScenePictures pictures = new ScenePictures();
	private final RecordingPictures.Shown recordings = new RecordingPictures.Shown();
	private final Map<UUID, String> names = new HashMap<>();
	private boolean namesAsked;
	private @Nullable Note note;
	private Desk.@Nullable Cancelled cancelled;
	private @Nullable Consumer<Target> picking;
	private long changedAt = System.nanoTime();
	private DoubleConsumer beforeFrames = _ -> {};
	private boolean pictured, firstSceneWanted = true, closed;
	/** The scene that was open when all of this was closed. */
	private @Nullable UUID last;

	/** {@code replay} is null if this game cannot play the recording, for the reason {@code noPicture}. Everything but the picture works then as well. */
	Studio(Facts.RecordingInfo info, @Nullable Replay replay, @Nullable CoreError noPicture) {
		this.info = info;
		this.replay = replay;
		this.noPicture = noPicture;
		shelf = new Shelf(new CoreTools(), this::shelfChanged);
		shelf.refreshRecordings();
		shelf.open(info.id());
		if (replay != null) replay.viewer().controls(false);
		Thumbnails.load(info.id()).exceptionally(_ -> 0);
		Core.play().opened(info.id(), null, replay != null);
	}

	/** Without a picture, somebody else's recording may have been on the screen meanwhile, and the core has heard of that one. */
	void tellAgain() {
		if (!closed && replay == null) Core.play().opened(info.id(), open(), false);
	}

	@Nullable UUID last() {
		return last;
	}

	/** Where the video stood in this scene. */
	double stood(UUID scene) {
		return stood.getOrDefault(scene, 0.0);
	}

	/** Opens a scene at a moment. */
	void open(UUID scene, double time) {
		stood.put(scene, time);
		open(scene);
	}

	/** Hears before every frame of the recording how much real time has passed. Answers who heard it until now. */
	DoubleConsumer beforeFrames(DoubleConsumer then) {
		DoubleConsumer old = beforeFrames;
		beforeFrames = then;
		return old;
	}

	// ---- what the screens ask

	public Facts.RecordingInfo info() {
		return info;
	}

	public @Nullable Replay replay() {
		return replay;
	}

	/** Why there is no picture. */
	public @Nullable CoreError noPicture() {
		return noPicture;
	}

	public Shelf shelf() {
		return shelf;
	}

	/** Whether no scene is open yet. */
	boolean isOpening() {
		return desk == null;
	}

	/** The open scene, or null while there is none. */
	public @Nullable Scene scene() {
		return desk == null ? null : desk.scene();
	}

	public @Nullable Desk desk() {
		return desk;
	}

	public @Nullable UUID open() {
		return desk == null ? null : desk.id();
	}

	public VideoClock clock() {
		return player == null ? own : player.clock();
	}

	public @Nullable Flow flow() {
		return flow;
	}

	public Picks picks() {
		return picks;
	}

	public Axis axis() {
		return axis;
	}

	/** Of each scene as long as the game runs. */
	private static final Map<UUID, Rows> ROWS = new HashMap<>();
	private Rows rows = new Rows();

	private @Nullable UUID graph;

	/** The track whose graph stands in the place of the timeline, or null. */
	public @Nullable Track graph() {
		Scene scene = scene();
		return graph == null || scene == null ? null : scene.track(graph);
	}

	public void openGraph(Track track) {
		graph = track.id();
	}

	public void closeGraph() {
		graph = null;
	}

	/** Which rows are shown alone, and which are locked. */
	public Rows rows() {
		return rows;
	}

	/** Shows this row alone, or together with those that are shown already; once more takes it away again. The video keeps all of them, and the line below the picture says that as long as it is so. */
	public void alone(Track track, boolean others) {
		// It would go on sending the whole scene, and nobody would know why nothing happens.
		if (Core.isOlder()) {
			say(Say.say("row.only.older"), Say.say("row.only.older.hint"), true);
			return;
		}
		rows.alone(track, others);
		onlyRows();
	}

	public void showAllRows() {
		rows.all();
		onlyRows();
	}

	private void onlyRows() {
		Scene scene = scene();
		if (player != null) player.only(scene == null ? null : rows.only(scene));
	}

	/** What is on a locked row is not picked, so nothing that is done with what is picked can touch it. */
	public void lock(Track track, boolean on) {
		rows.lock(track.id(), on);
		if (on) picks.keys().removeIf(one -> track.key(one) != null);
	}

	/** Whether this row is locked, and then says so. */
	boolean refuses(@Nullable Track track) {
		if (track == null || !rows.isLocked(track.id())) return false;
		say(Say.say("row.locked", Say.track(track)), Say.say("row.locked.hint"), true);
		return true;
	}

	public View view() {
		return view;
	}

	/** What the core said about the moment on the screen. */
	public Cameras.@Nullable Camera camera() {
		return player == null ? null : player.camera();
	}

	/** Whether the world and the camera are where the playhead is. */
	public boolean isShown() {
		return player == null || player.isShown();
	}

	public boolean hasClip() {
		return clip != null;
	}

	/** Width divided by height of the video. */
	public double aspect() {
		Scene scene = scene();
		return scene == null ? 16 / 9.0 : (double) scene.export().width() / scene.export().height();
	}

	/** What was just said, or null. */
	public @Nullable Note note() {
		if (note != null && System.nanoTime() > note.until) note = null;
		return note;
	}

	public void say(String text, String hint, boolean problem) {
		note = new Note(text, hint, problem, System.nanoTime() + NOTE);
	}

	public void forgetNote() {
		note = null;
	}

	/** What the last "take back all of the AI" left alone, until the user has seen it. */
	public Desk.@Nullable Cancelled cancelled() {
		return cancelled;
	}

	public void forgetCancelled() {
		cancelled = null;
	}

	/** The seconds at which each marker of the recording is seen, with the marker. */
	public Map<Facts.Marker, List<Double>> markers() {
		Map<Facts.Marker, List<Double>> all = new java.util.LinkedHashMap<>();
		if (flow != null) for (Facts.Marker one : info.markers()) all.put(one, flow.when(one.tick()));
		return all;
	}

	// ---- the core tells something

	private void shelfChanged() {
		Facts.RecordingInfo now = shelf.recording(info.id());
		if (now != null) info = now;
		else if (shelf.recordings() != null && shelf.problem() == null) {
			// Somebody has deleted it, maybe in another game, or the folder for recordings is another one now. Its scenes went with it, so there is nothing to open any more.
			firstSceneWanted = false;
			if (replay == null && !closed) game.schedule(() -> Editor.lost(this));
			return;
		}
		List<Shelf.Card> cards = shelf.scenes();
		if (cards == null || !firstSceneWanted || closed) return;
		firstSceneWanted = false;
		if (cards.isEmpty()) newScene();
		else if (desk == null) {
			// The one that somebody works on, or else the first one.
			Shelf.Card mine = cards.stream().filter(one -> !one.turn().holder().equals("none")).findFirst().orElse(cards.getFirst());
			open(mine.id());
		}
	}

	void libraryChanged(Facts.Library what) {
		if (what == Facts.Library.RECORDINGS) shelf.refreshRecordings();
		if (what == Facts.Library.SCENES) shelf.refreshScenes();
	}

	void sceneChanged(UUID scene) {
		shelf.changed(scene);
		if (desk != null && desk.id().equals(scene)) desk.changed();
	}

	void turnChanged(UUID scene, Facts.Turn turn) {
		shelf.turn(scene, turn);
		if (desk == null || !desk.id().equals(scene)) return;
		Scene before = desk.scene();
		String ai = before == null ? null : Say.ai(before.turn());
		desk.turn(turn);
		if (ai != null && turn.takenBack()) say(Say.say("turn.taken_back", ai), "", false);
	}

	void linked() {
		shelf.linked();
		if (desk != null) desk.linked();
		if (Core.isOlder() && rows.isAlone()) showAllRows();
		Thumbnails.load(info.id()).exceptionally(_ -> 0);
	}

	@Override
	public void changed() {
		Scene scene = scene();
		if (scene == null) return;
		changedAt = System.nanoTime();
		pictured = false;
		tries = new Tries();
		if (!wanted.isEmpty() && wanted.stream().allMatch(one -> scene.trackOf(one) != null)) {
			picks.only(wanted);
			wanted = List.of();
		}
		picks.keep(scene);
		rows.keep(scene);
		onlyRows();
		clock().frames(scene.begins(), scene.fps());
		if (replay != null) replay.viewer().show(Shows.of(scene.export(), scene.visible()));
		// What the mouse holds is in this scene, and may not change how long the timeline is.
		if (replay != null && desk != null && !desk.held().isEmpty()) unmeasured = true;
		else look(scene);
	}

	@Override
	public void failed(Throwable why) {
		if (why instanceof Desk.NotUndone) {
			say(Say.say("undo.given_up"), Say.say("undo.given_up.hint"), true);
			return;
		}
		CoreTexts.Words words = CoreTexts.of(why);
		say(words.message().getString(), words.hint().getString(), true);
	}

	@Override
	public void savedAfterAll() {
		say(Say.say("undo.too_late"), Say.say("undo.too_late.hint"), true);
	}

	@Override
	public void gone() {
		leaveScene();
		say(Say.say("scene.gone"), Say.say("scene.gone.hint"), true);
		firstSceneWanted = true;
		shelf.refreshScenes();
	}

	// ---- the whole scene, for the timeline

	/** Seconds that are worth looking at, before anybody knows how fast the world runs in them. */
	private double plain(Scene scene) {
		double last = Double.isNaN(scene.lastKey()) ? 0 : scene.lastKey();
		return Math.max(Math.max(1, (info.durationTicks() - 1 - scene.startTick()) / 20.0), Math.max(last, scene.out() == null ? 0 : scene.out()));
	}

	/** Asks for the whole scene, if that is not what the core sends already. */
	private void look(Scene scene) {
		double seconds = plain(scene) * reach;
		if (watch == null) return;
		if (seconds != asked) {
			asked = seconds;
			parts.clear();
			watch.range(0, MOMENTS / seconds, MOMENTS + 1);
		}
		measure(scene);
	}

	private void looked(int first, Cameras cameras) {
		if (first == 0) parts.clear();
		parts.put(first, cameras);
		if (first + cameras.count() <= MOMENTS) return;
		flow = new Flow(MOMENTS / asked, MOMENTS + 1, parts);
		parts.clear();
		Scene scene = scene();
		if (scene == null || desk == null) return;
		// What the mouse holds may not change how long the timeline is.
		unmeasured = !desk.held().isEmpty();
		if (!unmeasured) fit(scene);
	}

	/** The core has told of the scene while the mouse held something, and nobody has looked how long it is now. */
	private boolean unmeasured;

	private void fit(Scene scene) {
		// Slow motion makes a scene longer than its recording.
		if (Double.isNaN(flow.end(info.durationTicks() - 1)) && reach < 16 && flow.tick(asked) > flow.tick(asked / 2)) {
			reach *= 2;
			look(scene);
			return;
		}
		measure(scene);
	}

	private void measure(Scene scene) {
		double end = flow == null ? Double.NaN : flow.end(info.durationTicks() - 1), last = Double.isNaN(scene.lastKey()) ? 0 : scene.lastKey();
		if (Double.isNaN(end)) end = flow == null ? plain(scene) : 0;
		double all = Math.max(Math.max(end, last), scene.out() == null ? 0 : scene.out());
		axis.length(Math.max(all, clock().time()));
		clock().end(scene.out() != null ? scene.out() : Math.max(all, 1 / scene.fps()));
	}

	/** Makes all of the recording the video, from where the scene begins in it. One step, by the in and out points alone. */
	public void useWholeRecording() {
		Scene scene = scene();
		if (scene == null || desk == null) return;
		boolean flows = scene.tracks().stream().anyMatch(one -> one.enabled() && !one.keys().isEmpty() && (one.kind() == Kind.SPEED || one.kind() == Kind.TIMELAPSE));
		double end = flows && flow != null ? flow.end(info.durationTicks() - 1) : Double.NaN;
		if (!(end > 0)) end = (info.durationTicks() - 1 - scene.startTick()) / 20.0;
		desk.range(0.0, Math.max(1, Math.floor(end * scene.fps())) / scene.fps());
	}

	/** Scenes that an AI had in its hands since this recording was opened. A turn without an edit leaves no trace in the scene. */
	private final Set<UUID> shared = new HashSet<>();

	/** Whether it matters whose turn it is. As long as no AI was ever here, it is always the turn of the one who sits here, and saying so says nothing. */
	public boolean isShared() {
		Scene scene = scene();
		if (scene == null) return false;
		if (scene.knowsAi()) shared.add(scene.id());
		return shared.contains(scene.id());
	}

	// ---- scenes

	/** Goes to another scene. The one before is let go of by that alone. */
	public void open(UUID scene) {
		if (desk != null && desk.id().equals(scene)) return;
		leaveScene();
		firstSceneWanted = false;
		desk = Editor.outbox().open(scene, this);
		rows = ROWS.computeIfAbsent(scene, _ -> new Rows());
		if (replay != null) {
			ScenePlayer now = new ScenePlayer(replay, Facts.CameraSource.scene(scene));
			player = now;
			replay.drive((replay, seconds) -> {
				beforeFrames.accept(seconds);
				Inside.frame(this);
				// The shape of the video is that of the editor's picture. Without the editor the game has its whole window.
				boolean edits = game.gui.screen() instanceof EditorScreen;
				now.aspect(edits ? aspect() : 0);
				proves();
				now.covered(edits);
				drafts(now);
				creep();
				now.frame(replay, seconds);
				if (view == View.EYES && now.camera() != null) replay.viewer().fov(edits ? now.camera().fov() : Double.NaN);
				if (view != View.FREE) return;
				// The free camera has the angle of view of the scene, so that what is put down looks as it did. Without the editor it has that of the game's settings.
				Viewer.Camera free = free();
				if (!edits) replay.viewer().fly();
				else if (free != null) replay.viewer().look(free);
			});
		}
		watch = Core.client().watchCamera(Facts.CameraSource.scene(scene), new CameraWatch.Listener() {
			@Override
			public void cameras(int first, Cameras cameras) {
				looked(first, cameras);
			}

			@Override
			public void ended(CoreError error) {}
		});
		clock().seek(stood.getOrDefault(scene, 0.0));
		clock().pace(pace);
		Core.play().opened(info.id(), scene, replay != null);
		axis.whole();
	}

	private List<Desk.Put> drafted = List.of();

	/** The picture shows what the mouse holds. When it lets go, that stays until the scene has it, or the old picture would come back for a moment. */
	private void drafts(ScenePlayer to) {
		if (desk == null) return;
		List<Desk.Put> held = desk.held();
		if (held.equals(drafted) || held.isEmpty() && desk.isBusy()) return;
		drafted = held;
		com.google.gson.JsonArray draft = held.isEmpty() ? null : Desk.json(held);
		to.draft(draft);
		// The way in the picture follows as well. Nobody else needs the whole scene so often.
		if (watch != null) watch.draft(view == View.FREE ? draft : null);
		Scene scene = scene();
		if (!held.isEmpty() || !unmeasured || scene == null) return;
		look(scene);
		// The watch of the free view had the draft, and answers once more without it.
		if (view == View.FREE || flow == null) return;
		unmeasured = false;
		fit(scene);
	}

	private void leaveScene() {
		Desk before = desk;
		if (before == null) return;
		if (inside != null) Inside.end(this);
		note = null;
		stood.put(before.id(), clock().time());
		// Before the core hears that nobody has it open any more: see Desk.
		Editor.outbox().close(before);
		if (watch != null) watch.close();
		if (player != null) player.close();
		desk = null;
		player = null;
		drafted = List.of();
		watch = null;
		flow = null;
		parts.clear();
		asked = 0;
		reach = 1;
		view = View.SCENE;
		proof = null;
		makesCamera = makesRoll = false;
		// Locks stay as long as the game runs. That only some rows are shown is over with the look at the scene.
		rows.all();
		picks.clear();
		wanted = List.of();
		cancelled = null;
		picking = null;
		hiding = false;
		pictured = false;
	}

	/** Makes a scene, with a track for the camera to begin with, and opens it. */
	public void newScene() {
		JsonObject args = new JsonObject();
		args.addProperty("recording_id", info.id().toString());
		args.addProperty("name", freshName());
		new CoreTools().call("scene_create", args).whenComplete((answer, failure) -> {
			if (failure != null) {
				failed(failure);
				return;
			}
			if (closed) return;
			open(UUID.fromString(answer.getAsJsonObject().get("id").getAsString()));
			if (desk == null) return;
			makesCamera = true;
			desk.addTrack(Kind.CAMERA, Kind.CAMERA.key(), Kind.CAMERA.color, null, List.of()).exceptionally(_ -> null);
		});
	}

	/** "Scene 3", in the language of the game, and not one that is there already. */
	private String freshName() {
		List<Shelf.Card> all = shelf.scenes() == null ? List.of() : shelf.scenes();
		int n = all.size() + 1;
		while (true) {
			String name = Say.say("scene.number", n++);
			if (all.stream().noneMatch(one -> one.name().equals(name))) return name;
		}
	}

	/** Copies a scene, also one that somebody else works on, and opens the copy. */
	public void copyScene(Shelf.Card scene) {
		JsonObject args = new JsonObject();
		args.addProperty("scene_id", scene.id().toString());
		args.addProperty("name", Say.say("scene.copy_name", scene.name()));
		new CoreTools().call("scene_copy", args).whenComplete((answer, failure) -> {
			if (failure != null) failed(failure);
			else if (!closed) {
				UUID copy = UUID.fromString(answer.getAsJsonObject().get("id").getAsString());
				// It looks the same until somebody changes it.
				ScenePictures.copy(scene.id(), copy);
				open(copy);
			}
		});
	}

	public void renameScene(UUID scene, String name) {
		if (desk != null && desk.id().equals(scene)) {
			desk.rename(name);
			return;
		}
		JsonObject args = new JsonObject();
		args.addProperty("scene_id", scene.toString());
		args.addProperty("name", name);
		new CoreTools().call("scene_rename", args).thenCompose(_ -> {
			// Nobody has it open, so nobody keeps it.
			JsonObject only = new JsonObject();
			only.addProperty("scene_id", scene.toString());
			return new CoreTools().call("turn_release", only);
		}).whenComplete((_, failure) -> {
			if (failure != null) failed(failure);
		});
	}

	/** To the trash. {@code restore} brings it back. */
	public void deleteScene(Shelf.Card scene) {
		if (desk != null && desk.id().equals(scene.id())) {
			List<Shelf.Card> all = shelf.scenes();
			leaveScene();
			Core.play().opened(info.id(), null, replay != null);
			// The next one, so that nobody stands before nothing.
			Shelf.Card other = all == null ? null : all.stream().filter(one -> !one.id().equals(scene.id())).findFirst().orElse(null);
			if (other != null) open(other.id());
		}
		JsonObject args = new JsonObject();
		args.addProperty("scene_id", scene.id().toString());
		new CoreTools().call("scene_delete", args).whenComplete((answer, failure) -> {
			if (failure != null) failed(failure);
			else gone.add(new Gone(scene.name(), Trash.item(answer)));
		});
	}

	/** Something that went to the trash just now. */
	public record Gone(String name, UUID item) {}

	private final Deleted gone = new Deleted();

	/** What was deleted here, for the way back. */
	Deleted deleted() {
		return gone;
	}

	// ---- pictures of scenes

	/** The small picture of a scene: the last one an AI got of it, or how it looked here. Null if there is none. */
	public @Nullable Picture picture(UUID scene, int width) {
		return pictures.of(scene, width);
	}

	/** The small picture of a scene, or what stands there until it has one. */
	public void drawPicture(teseract.editor.ui.Ui ui, UUID scene, float x, float y, float w, float h, double radius) {
		List<Shelf.Card> here = shelf.scenes();
		// One of another recording must not look like this one.
		boolean ours = here != null && here.stream().anyMatch(one -> one.id().equals(scene));
		ScenePictures.draw(ui, picture(scene, Math.round(w)), ours ? recordingPicture() : null, x, y, w, h, radius);
	}

	/** That of the recording, or null. */
	@Nullable Picture recordingPicture() {
		return recordings.of(info.id(), 240);
	}

	/** Once the scene has been still for a moment, its picture goes into the list. {@code whole} is what the game has just drawn. */
	void pictured(Picture whole, int width) {
		if (!isShown() || System.nanoTime() - changedAt < SETTLED) return;
		RecordingPictures.opened(info.id(), whole, clock().time());
		Desk about = desk;
		if (pictured || about == null || view != View.SCENE || rows.isAlone() || clock().isPlaying() || !tries.isWorth(clock().time(), System.nanoTime())) return;
		pictured = true;
		pictures.keep(about.id(), whole.small(width), kept -> {
			if (kept || desk != about) return;
			// There was only one color.
			pictured = false;
		});
	}

	private Tries tries = new Tries();

	// ---- how fast it is watched

	private static final List<Double> PACES = List.of(0.25, 0.5, 1.0, 2.0, 4.0);
	private double pace = 1;

	public static List<Double> paces() {
		return PACES;
	}

	public double pace() {
		return pace;
	}

	/** Only for watching here. The video stays as it is. */
	public void pace(double pace) {
		this.pace = pace;
		clock().pace(pace);
	}

	/** The next faster one, or the next slower one. */
	public void hurry(boolean more) {
		pace(PACES.get(Math.clamp(PACES.indexOf(pace) + (more ? 1 : -1), 0, PACES.size() - 1)));
	}

	// ---- from where it is seen

	/** The camera of the scene. */
	public void seeScene() {
		view = View.SCENE;
		if (player != null) player.throughCamera(true);
	}

	/** A camera that flies, from where the last one was. */
	public void seeFree() {
		if (view == View.FREE || replay == null || player == null) return;
		boolean own = view == View.EYES || eyes() != null;
		replay.viewer().flight().lean(Double.NaN);
		Value here = own ? here() : null;
		player.throughCamera(false);
		if (here != null) replay.viewer().flight().put(here.get(0), here.get(1), here.get(2), (float) here.get(3), (float) here.get(4));
		view = View.FREE;
	}

	/** The eyes of a player. */
	public void seeThrough(UUID who) {
		if (replay == null || player == null) return;
		player.throughCamera(false);
		replay.viewer().through(who);
		view = View.EYES;
	}

	/** Flies to a player. */
	public void visit(UUID who) {
		if (replay == null || player == null) return;
		if (!replay.viewer().visit(who)) {
			say(Say.say("player.away"), Say.say("player.away.hint"), true);
			return;
		}
		replay.viewer().flight().lean(Double.NaN);
		player.throughCamera(false);
		// That moved it to where the scene's camera was.
		replay.viewer().visit(who);
		view = View.FREE;
	}

	/** What it was before somebody went into the recording without the editor, and where the free camera was then. */
	private record Before(View view, @Nullable UUID eyes, List<Double> flown) {}

	private @Nullable Before inside;

	/** Whether somebody looks around in the recording without the editor, see {@link Inside}. */
	boolean isInside() {
		return inside != null;
	}

	/** Lets keys and mouse fly a free camera, from where it is seen now. False if there is nothing to look at. */
	boolean goInside() {
		if (replay == null || player == null) return false;
		View from = view;
		UUID eyes = replay.viewer().through();
		seeFree();
		inside = new Before(from, eyes, flown());
		// Nothing takes the camera away from whoever flies now.
		proof = null;
		replay.viewer().controls(true);
		return true;
	}

	/** Whoever has not moved finds the camera that was there before. */
	void comeBack() {
		Before before = inside;
		inside = null;
		if (before == null || replay == null) return;
		replay.viewer().controls(false);
		if (!before.flown.equals(flown())) return;
		if (before.view == View.SCENE) seeScene();
		else if (before.view == View.EYES && before.eyes != null) seeThrough(before.eyes);
	}

	/** How far the free camera leans, in degrees: as somebody has leaned it, or as the row for that says. */
	double lean() {
		Viewer.Camera free = free();
		return free == null ? 0 : free.roll();
	}

	private Viewer.@Nullable Camera free() {
		if (replay == null) return null;
		var flight = replay.viewer().flight();
		Cameras.Camera now = camera();
		Scene scene = scene();
		// The same goes for a tilt that has a track of its own. A shake alone does not lean it: nobody can fly with that.
		double roll = flight.roll();
		boolean leans = now != null && scene != null && scene.tracks().stream().anyMatch(one -> one.kind() == Kind.ROLL && one.enabled() && !one.keys().isEmpty());
		return new Viewer.Camera(flight.x(), flight.y(), flight.z(), flight.yaw(), flight.pitch(), !Double.isNaN(roll) ? (float) roll : leans ? (float) Math.IEEEremainder(now.roll(), 360) : 0, now == null ? Double.NaN : now.fov());
	}

	/**
	 * A head reaches a quarter of a block, and a hat a little further. A camera of its own shows everybody, also the one from whose eyes it was taken over. So it does not stay in the head:
	 * nobody wants to see a face from the inside.
	 */
	private static final double OUT_OF_A_HEAD = 0.4;

	/** Whose eyes the picture is, or null. */
	private @Nullable UUID eyes() {
		if (view == View.EYES) return replay == null ? null : replay.viewer().through();
		Cameras.Camera scene = camera();
		return view == View.FREE || scene == null ? null : scene.eyes();
	}

	/** The place and direction of the camera on the screen, as a value for a camera keyframe. Null if there is no picture. */
	private @Nullable Value here() {
		if (replay == null) return null;
		if (view == View.FREE) {
			var flight = replay.viewer().flight();
			return tidy(new Value(flight.x(), flight.y(), flight.z(), flight.yaw(), flight.pitch()));
		}
		Camera now = game.gameRenderer.mainCamera();
		Vec3 at = now.position();
		Value here = new Value(at.x, at.y, at.z, net.minecraft.util.Mth.wrapDegrees(now.yRot()), now.xRot());
		UUID eyes = eyes();
		if (eyes == null) return tidy(here);
		var who = game.level == null ? null : game.level.getPlayerByUUID(eyes);
		return tidy(here.ahead(OUT_OF_A_HEAD * (who == null ? 1 : who.getScale())));
	}

	private static Value tidy(Value value) {
		Value tidy = value;
		for (int i = 0; i < value.size(); i++) tidy = tidy.with(i, Kind.CAMERA.fields.get(i).tidy(value.get(i)));
		return tidy;
	}

	// ---- time

	public void play() {
		Scene scene = scene();
		if (scene == null || replay == null) return;
		if (clock().isPlaying()) {
			clock().pause();
			return;
		}
		seePlay(scene);
		clock().play();
	}

	/** Whoever has put keyframes down and presses play wants to see them. */
	private void seePlay(Scene scene) {
		if (inside == null && view == View.FREE && scene.tracks().stream().anyMatch(one -> one.enabled() && !one.keys().isEmpty() && (one.kind() == Kind.CAMERA || one.kind().hasTarget()))) seeScene();
	}

	/** J and L. While K is held as well, one frame, and slowly on as long as both are held. */
	private void shuttle(Action action) {
		Scene scene = scene();
		if (scene == null || replay == null) return;
		boolean on = action == Action.SHUTTLE_ON || action == Action.SLOW_ON;
		if ((action == Action.SHUTTLE_ON || action == Action.SHUTTLE_BACK) && isDown(Action.STOP)) {
			frames(on ? 1 : -1);
			creeps = action;
			creepsSince = System.nanoTime();
			return;
		}
		double now = clock().isPlaying() ? clock().rate() : 0;
		boolean slow = action == Action.SLOW_ON || action == Action.SLOW_BACK;
		seePlay(scene);
		clock().run(slow ? Shuttle.slow(now, on) : Shuttle.press(now, on));
	}

	/** J or L, pressed while K was held. */
	private @Nullable Action creeps;
	private long creepsSince;
	/** Held shorter than this it was only pressed. */
	private static final long HELD = 250_000_000;

	private void creep() {
		if (creeps == null) return;
		// Whoever goes to another window lets go of the keys there, and this game may not hear of it.
		boolean away = Boolean.getBoolean("teseract.test.away") || !game.isWindowActive() && !Boolean.getBoolean("teseract.test.windowless");
		if (away || !isDown(Action.STOP) || !isDown(creeps)) {
			creeps = null;
			clock().pause();
		} else if (!clock().isPlaying() && System.nanoTime() - creepsSince > HELD) {
			clock().run(creeps == Action.SHUTTLE_ON ? Shuttle.SLOW : -Shuttle.SLOW);
		}
	}

	private static boolean isDown(Action action) {
		return Editor.keys().of(action).stream().anyMatch(one -> com.mojang.blaze3d.platform.InputConstants.isKeyDown(one.key()));
	}

	/** See {@link ScenePlayer#leaps}. */
	int leaps() {
		return player == null ? 0 : player.leaps();
	}

	double waited() {
		return player == null ? 0 : player.waited();
	}

	/** See {@link ScenePlayer#isLeaping}. */
	boolean isLeaping() {
		return player != null && player.isLeaping();
	}

	/** How fast it is watched now, backward below 0. */
	public double speed() {
		return pace * (clock().isPlaying() ? clock().rate() : 1);
	}

	/** What a key does with the time, in the editor and without it. False if it is about something else. */
	boolean time(Action action) {
		Scene scene = scene();
		int second = scene == null ? 60 : (int) Math.max(1, Math.round(scene.fps()));
		switch (action) {
			case PLAY -> play();
			case SLOWER, FASTER -> hurry(action == Action.FASTER);
			case SHUTTLE_BACK, SHUTTLE_ON, SLOW_BACK, SLOW_ON -> shuttle(action);
			case STOP -> clock().pause();
			case BACK -> frames(-1);
			case FORWARD -> frames(1);
			case FIVE_BACK -> frames(-5);
			case FIVE_FORWARD -> frames(5);
			case GO_IN, GO_OUT -> jump(action == Action.GO_IN);
			case MARKER_BEFORE, MARKER_AFTER -> marker(action == Action.MARKER_AFTER);
			case TICK_BACK, TICK_FORWARD -> step(action == Action.TICK_FORWARD);
			case SECOND_BACK -> frames(-second);
			case SECOND_FORWARD -> frames(second);
			case KEY_BEFORE, KEY_AFTER -> leap(action == Action.KEY_AFTER);
			case START, END -> jump(action == Action.START);
			default -> {
				return false;
			}
		}
		return true;
	}

	/** To the nearest frame. */
	public void go(double seconds) {
		Scene scene = scene();
		if (scene == null) return;
		clock().seek(Math.clamp(Axis.frame(seconds, scene.begins(), scene.fps()), 0, axis.length()));
	}

	/** So many frames of the video on, or back. */
	public void frames(int count) {
		if (scene() == null) return;
		clock().step(count);
		if (clock().time() > axis.length()) go(axis.length());
		axis.follow(clock().time());
	}

	/** To the beginning of the video, or to its end. */
	public void jump(boolean beginning) {
		Scene scene = scene();
		if (scene == null) return;
		clock().pause();
		go(beginning ? scene.begins() : scene.seconds() > 0 ? scene.ends() : axis.length());
		axis.follow(clock().time());
	}

	/** To the moment at which the recording is one tick further, or one tick back. A tick is the smallest step in which the world changes. */
	public void step(boolean on) {
		if (flow == null) return;
		clock().pause();
		double t = flow.step(clock().time(), on);
		if (Double.isNaN(t)) return;
		clock().seek(t);
		axis.follow(t);
	}

	/** The tick of the recording that is seen now, or -1 while nobody knows it. */
	public long tick() {
		return flow == null ? -1 : Flow.whole(flow.tick(clock().time()));
	}

	/** The next keyframe of the tracks that are on, or the one before. */
	public void leap(boolean on) {
		Scene scene = scene();
		if (scene != null) leap(scene.tracks().stream().filter(Track::enabled).toList(), on);
	}

	/** Whether these tracks have a keyframe after the playhead, or before it. */
	public boolean hasMore(Track track, boolean on) {
		double now = clock().time(), near = 0.4 / Objects.requireNonNull(scene()).fps();
		return !track.keys().isEmpty() && (on ? track.keys().getLast().t() > now + near : track.keys().getFirst().t() < now - near);
	}

	/** The next keyframe of these tracks, or the one before. */
	public void leap(List<Track> tracks, boolean on) {
		Scene scene = scene();
		if (scene == null) return;
		double now = clock().time(), near = 0.4 / scene.fps();
		var all = tracks.stream().flatMap(one -> one.keys().stream()).mapToDouble(Key::t);
		var next = on ? all.filter(t -> t > now + near).min() : all.filter(t -> t < now - near).max();
		if (next.isEmpty()) return;
		clock().pause();
		clock().seek(next.getAsDouble());
		axis.follow(next.getAsDouble());
	}

	// ---- edits

	/** What the core says about the moment of the playhead: {@code pos}, {@code fov}, {@code world_tick} and so on. */
	private void ask(double[] times, Consumer<List<JsonObject>> then) {
		if (desk == null) return;
		JsonObject args = new JsonObject();
		args.addProperty("scene_id", desk.id().toString());
		JsonArray t = new JsonArray();
		for (double one : times) t.add(one);
		args.add("t", t);
		new CoreTools().call("camera_at", args).whenComplete((answer, failure) -> {
			if (failure != null) {
				failed(failure);
				return;
			}
			List<JsonObject> all = new ArrayList<>();
			for (JsonElement one : answer.getAsJsonObject().getAsJsonArray("items")) all.add(one.getAsJsonObject());
			if (!closed) then.accept(all);
		});
	}

	/** The scene's camera exactly at these moments. Null if the core did not say; the picture has something nearly as good, so nobody needs to hear of it. */
	void lenses(List<Double> times, Consumer<java.util.@Nullable Map<Double, teseract.editor.model.Lens>> then) {
		JsonObject args = new JsonObject();
		args.addProperty("scene_id", Objects.requireNonNull(desk).id().toString());
		JsonArray t = new JsonArray();
		times.forEach(t::add);
		args.add("t", t);
		new CoreTools().call("camera_at", args).whenComplete((answer, failure) -> {
			if (failure != null) {
				then.accept(null);
				return;
			}
			java.util.Map<Double, teseract.editor.model.Lens> all = new java.util.HashMap<>();
			JsonArray items = answer.getAsJsonObject().getAsJsonArray("items");
			for (int i = 0; i < Math.min(items.size(), times.size()); i++) {
				JsonObject one = items.get(i).getAsJsonObject();
				JsonArray pos = one.getAsJsonArray("pos");
				all.put(times.get(i), new teseract.editor.model.Lens(pos.get(0).getAsDouble(), pos.get(1).getAsDouble(), pos.get(2).getAsDouble(), one.get("yaw").getAsDouble(), one.get("pitch").getAsDouble(), one.get("roll").getAsDouble(), one.get("fov").getAsDouble()));
			}
			then.accept(all);
		});
	}

	/** Puts keyframes down and picks them. */
	void put(List<Desk.Put> all) {
		if (desk != null) desk.put(all).thenAccept(this::pickSoon).exceptionally(_ -> null);
	}

	/** As soon as the scene has them. */
	private void pickSoon(List<UUID> ids) {
		wanted = ids;
		Scene scene = scene();
		if (scene != null && !ids.isEmpty() && ids.stream().allMatch(one -> scene.trackOf(one) != null)) {
			picks.only(ids);
			wanted = List.of();
		}
	}

	/** The camera on the screen becomes a keyframe at the playhead. The track for it is made if there is none. */
	public void putCamera() {
		Value here = here();
		Scene scene = scene();
		if (here == null || scene == null || desk == null) {
			if (replay == null) say(Say.say("no_picture.camera"), Say.say("no_picture.camera.hint"), true);
			return;
		}
		putView(Kept.track(scene, picks), here);
	}

	/** Whether a keyframe that is added to this track takes what is on the screen, and not what the track has at that moment: somebody has gone to look from somewhere else. */
	public boolean putsView(Track track) {
		return track.kind() == Kind.CAMERA && view != View.SCENE && replay != null;
	}

	/** This view at the playhead. Without a track one is made. */
	private void putView(@Nullable Track track, Value here) {
		if (desk == null || refuses(track)) return;
		// Whoever puts a view down wants to see it.
		if (rows.isAlone() && (track == null || rows.leavesOut(track))) showAllRows();
		clock().pause();
		double roll = view == View.FREE && replay != null ? replay.viewer().flight().roll() : Double.NaN;
		left = false;
		Scene scene = scene();
		if (!Double.isNaN(roll)) {
			roll = Kind.ROLL.fields.getFirst().tidy(roll);
			// Whoever has come back to upright in a scene that does not lean has changed nothing.
			Track leaning = scene == null ? null : Kept.leaning(scene);
			if (roll == 0 && (leaning == null || leaning.keys().isEmpty())) roll = Double.NaN;
			// Another camera has this moment, and the lean would tilt that one.
			if (scene != null && !Double.isNaN(roll) && new Kept(clock().time(), here).willHide(scene, track) != null) {
				roll = Double.NaN;
				left = true;
			}
		}
		Kept kept = new Kept(clock().time(), here, roll);
		// A track for the view before, or for its lean, is on its way to the core. This one would make a second one of it. That takes a moment, or as long as there is no core.
		if (desk.isBusy() && (track == null && makesCamera || !Double.isNaN(roll) && makesRoll && scene != null && Kept.leaning(scene) == null)) {
			sayWait();
			return;
		}
		// One that needs no new track says nothing about whether that of the view before is there.
		if (!desk.isBusy()) makesCamera = makesRoll = false;
		place(track, kept);
	}

	/** Whether a track for the camera, or for its lean, was sent to the core since the desk was busy. */
	private boolean makesCamera, makesRoll;

	private void place(@Nullable Track track, Kept kept) {
		Desk desk = this.desk;
		if (desk == null) return;
		Scene scene = scene();
		Value here = kept.value();
		if (!Double.isNaN(kept.roll()) && scene != null) {
			// Somebody has leaned the camera, so that belongs to the view.
			Track leaning = Kept.leaning(scene);
			if (refuses(leaning)) return;
			if (rows.isAlone() && (leaning == null || rows.leavesOut(leaning))) showAllRows();
			Desk.Put put = track != null ? kept.put(track) : fresh(NEW, Kind.CAMERA, kept.t(), here);
			Desk.OnTrack lean = kept.lean(scene, track, Kind.ROLL.key());
			makesCamera |= track == null;
			makesRoll |= leaning == null;
			prove(kept, desk.putOn(List.of(new Desk.OnTrack(track == null ? null : track.id(), Kind.CAMERA, Kind.CAMERA.key(), List.of(put)), lean)));
			if (leaning == null) say(Say.say("lean.row"), lean.keys().size() > 1 ? Say.say("lean.row.hint") : "", false);
			return;
		}
		makesCamera |= track == null;
		prove(kept, track != null ? desk.put(List.of(kept.put(track))) : desk.addTrack(Kind.CAMERA, Kind.CAMERA.key(), Kind.CAMERA.color, null, List.of(fresh(NEW, Kind.CAMERA, kept.t(), here))));
	}

	/**
	 * A view that is on its way into the scene. {@code from} is where the free camera was. {@code key} is null until the core has it.
	 */
	private record Proof(Kept kept, View view, List<Double> from, @Nullable UUID key, long since) {}

	private @Nullable Proof proof;
	/** So long after the core has a view, it says why the scene shows another one, and so long at most it waits for it. */
	private static final long OTHERWISE = 500_000_000L, NEVER = 5_000_000_000L;

	/** The last view was put down without its lean, because the video shows another camera there. */
	private boolean left;

	/** Picks what was put down, and from then on waits for the scene to show it: see {@link #proves}. */
	private void prove(Kept kept, java.util.concurrent.CompletableFuture<List<UUID>> put) {
		Proof waits = view == View.SCENE || replay == null ? null : new Proof(kept, view, flown(), null, 0);
		proof = waits;
		boolean upright = left;
		put.thenAccept(ids -> {
			// The keyframe of the camera comes first. Those for a lean are not what somebody goes on with.
			pickSoon(ids.subList(0, Math.min(1, ids.size())));
			if (waits != null && proof == waits && !ids.isEmpty()) proof = new Proof(kept, waits.view, waits.from, ids.getFirst(), System.nanoTime());
			if (inside != null) Inside.kept(true, upright, kept.t(), clock().fps());
		}).exceptionally(_ -> {
			if (inside != null) Inside.kept(false, false, kept.t(), clock().fps());
			return null;
		});
	}

	private List<Double> flown() {
		var flight = Objects.requireNonNull(replay).viewer().flight();
		return List.of(flight.x(), flight.y(), flight.z(), (double) flight.yaw(), (double) flight.pitch(), flight.roll());
	}

	private boolean flies;

	/** Whether somebody holds the picture now. */
	void flies(boolean on) {
		flies = on;
	}

	/**
	 * Goes over to the scene's camera once that shows the view that was put down. The picture stays, and that is the proof: from now on it is the video that one sees. If something else in the scene has
	 * the camera at this moment, the view stays on the screen and it is said why the video does not have it. Whoever has moved on in the meantime, or still holds the picture, keeps their view, but hears of the latter as well.
	 */
	private void proves() {
		Proof now = proof;
		if (now == null) return;
		if (inside != null || view != now.view || clock().isPlaying() || clock().time() != now.kept.t()) {
			proof = null;
			return;
		}
		Scene scene = scene();
		Track track = now.key == null || scene == null ? null : scene.trackOf(now.key);
		if (track == null) return;
		long waited = System.nanoTime() - now.since;
		Kept.Hidden hidden = now.kept.hidden(scene, track);
		// While only some rows are shown, the picture proves nothing about the video.
		boolean some = rows.isAlone() && hidden != null, moved = view == View.FREE && !flown().equals(now.from);
		if (some || hidden != null && waited > OTHERWISE) {
			say(Say.say("view.hidden"), Say.say("view.hidden." + hidden.key()) + (left ? " " + Say.say("view.hidden.lean") : ""), false);
		} else if (hidden != null) {
			return;
		} else if (!moved) {
			// As long as somebody holds the picture it is theirs, also while their hand rests.
			if (flies) return;
			if (isShown() && now.kept.isShown(scene, camera())) seeScene();
			else if (waited < NEVER) return;
		}
		proof = null;
	}

	/** Stands for a track that is made together with its keyframes. */
	private static final UUID NEW = new UUID(0, 0);

	private static Desk.Put fresh(UUID track, Kind kind, double t, Value value) {
		return new Desk.Put(track, kind, null, t, value, kind == Kind.TIMELAPSE ? Way.LINEAR : null, null, null);
	}

	/** One that is there already keeps its way. */
	private void put(Track track, double t, Value value) {
		Key there = track.at(t);
		put(List.of(there == null ? fresh(track.id(), track.kind(), t, value) : Desk.Put.change(track, there.with(value))));
	}

	/** Whether a track takes one more keyframe at the playhead. */
	public boolean takesMore(Track track) {
		return !rows.isLocked(track.id()) && (track.kind() != Kind.TIMELAPSE || track.keys().size() < 2 || track.at(clock().time()) != null);
	}

	/** What a keyframe at the playhead does to this track, as the end of the name of a tip. */
	String adds(Track track) {
		List<Key> keys = track.keys();
		double t = clock().time();
		if (rows.isLocked(track.id())) return "locked";
		if (putsView(track)) return track.at(t) == null ? "view" : "view.over";
		if (!takesMore(track)) return "full";
		if (keys.isEmpty()) return "first";
		if (track.at(t) != null) return "there";
		if (!track.kind().range) return "add";
		if (keys.size() == 1) return "range";
		boolean early = t < keys.getFirst().t(), shake = track.kind() == Kind.CAMERA_SHAKE;
		return early ? shake ? "earlier.shake" : "earlier" : t > keys.getLast().t() ? "later" : "add";
	}

	/**
	 * A keyframe at the playhead. It has the value that the track itself has there, so that everything goes on moving as it did. But whoever looks from somewhere else than the scene's camera gets, on a
	 * track for the camera, what is on the screen: see {@link #putsView}.
	 */
	public void putKey(Track track) {
		if (refuses(track)) return;
		Value here = putsView(track) ? here() : null;
		if (here != null) {
			putView(track, here);
			return;
		}
		clock().pause();
		double t = clock().time();
		Key there = track.at(t);
		if (there != null) picks.only(List.of(there.id()));
		else if (track.keys().isEmpty() || track.kind() == Kind.TIMELAPSE) valueAt(track.kind(), track, t, value -> put(track, t, value));
		else if (desk != null) desk.add(track.id(), t).thenAccept(id -> pickSoon(List.of(id))).exceptionally(_ -> null);
	}

	/** The same at another moment. The playhead goes there, but the view that is put down is the one from before: eyes would see something else by then. */
	public void putKey(Track track, double time) {
		if (refuses(track)) return;
		Value here = putsView(track) ? here() : null;
		go(time);
		if (here == null) putKey(track);
		else putView(track, here);
	}

	/** What the first keyframe of a track begins with: what is there now, or something that can be seen at once. For a timelapse also the second one. */
	private void valueAt(Kind kind, @Nullable Track track, double t, Consumer<Value> then) {
		switch (kind) {
			case CAMERA -> {
				Value here = here();
				if (here != null) {
					then.accept(here);
					return;
				}
				ask(new double[] {t}, all -> {
					JsonObject now = all.getFirst();
					JsonArray pos = now.getAsJsonArray("pos");
					Value there = new Value(pos.get(0).getAsDouble(), pos.get(1).getAsDouble(), pos.get(2).getAsDouble(), now.get("yaw").getAsDouble(), now.get("pitch").getAsDouble());
					// Without a track for the camera these are the eyes of the player.
					Scene scene = scene();
					then.accept(tidy(scene == null || scene.first(Kind.CAMERA) == null ? there.ahead(OUT_OF_A_HEAD) : there));
				});
			}
			case FOV, TIME_OF_DAY -> ask(new double[] {t}, all -> then.accept(new Value(kind.fields.getFirst().tidy(all.getFirst().get(kind.key()).getAsDouble()))));
			// Upright. The camera of the moment may lean because it is shaken.
			case ROLL -> then.accept(new Value(0));
			case SPEED -> then.accept(new Value(1));
			case TIMELAPSE -> ask(new double[] {t}, all -> {
				double tick = Math.rint(all.getFirst().get("world_tick").getAsDouble());
				Key first = track == null || track.keys().isEmpty() ? null : track.keys().getFirst();
				// Ten times as fast is a timelapse that one can see.
				if (first != null && first.t() < t) tick = Math.min(info.durationTicks() - 1, first.value().get(0) + Math.rint((t - first.t()) * 200));
				if (first != null && first.t() > t) tick = Math.min(tick, first.value().get(0));
				then.accept(new Value(tick));
			});
			case TRACK_ENTITY -> then.accept(new Value(0, 1, -4));
			case ORBIT -> then.accept(new Value(6, 2, 30));
			case CAMERA_SHAKE -> then.accept(new Value(1, 2));
			case FOG, FOG_COLOR, SKY_COLOR, WEATHER, NIGHT_VISION -> then.accept(seen(kind));
		}
	}

	/** A new track with the keyframes it needs to do something. A kind with a target needs one. */
	public void addTrack(Kind kind, @Nullable Target target) {
		if (desk == null) return;
		clock().pause();
		double t = clock().time();
		JsonObject settings = null;
		if (kind.hasTarget() || kind == Kind.CAMERA_SHAKE) settings = new JsonObject();
		if (kind == Kind.CAMERA_SHAKE) settings.addProperty("seed", new java.util.Random().nextInt(100_000));
		if (kind.hasTarget()) {
			if (target == null) return;
			settings.addProperty("target_uuid", target.id.toString());
			names.put(target.id, target.name);
			if (kind == Kind.TRACK_ENTITY) settings.addProperty("anchor", "head");
		}
		Desk to = desk;
		JsonObject with = settings;
		valueAt(kind, null, t, value -> {
			List<Desk.Put> all = new ArrayList<>();
			Scene now = to.scene();
			if (kind == Kind.TIMELAPSE) {
				all.add(fresh(NEW, kind, t, value));
				all.add(fresh(NEW, kind, t + APART, new Value(Math.min(info.durationTicks() - 1, value.get(0) + APART * 200))));
			} else if (kind.range && now != null) {
				// They work from the first to the last keyframe, so one alone would do nothing.
				double[] span = now.spans(kind, t);
				// Once around, so that something is seen at once.
				Value first = kind == Kind.ORBIT ? kind.tidy(value.with(2, 360 / (span[1] - span[0]))) : value;
				for (double one : span) all.add(fresh(NEW, kind, one, first));
			} else all.add(fresh(NEW, kind, t, value));
			makesCamera |= kind == Kind.CAMERA;
			makesRoll |= kind == Kind.ROLL;
			var added = to.addTrack(kind, kind.key(), kind.color, with, all);
			if (kind == Kind.CAMERA) prove(new Kept(t, value), added);
			else added.thenAccept(this::pickSoon).exceptionally(_ -> null);
		});
	}

	/** False if one of them is still on its way to the core: it would come back without a word. */
	boolean removeKeys(List<UUID> keys) {
		if (desk == null) return false;
		if (keys.stream().anyMatch(Desk::isNotYet)) {
			sayWait();
			return false;
		}
		desk.removeKeys(keys);
		return true;
	}

	private void sayWait() {
		say(Say.say("camera.put.wait"), Say.say("camera.put.wait.hint"), false);
	}

	public void removePicked() {
		Scene scene = scene();
		if (desk == null || scene == null) return;
		if (!picks.keys().isEmpty()) {
			if (!removeKeys(List.copyOf(picks.keys()))) return;
		} else if (picks.track() != null) {
			if (refuses(scene.track(picks.track()))) return;
			desk.removeTrack(picks.track());
		}
		picks.clear();
	}

	public void copyPicked() {
		Scene scene = scene();
		Clip now = scene == null ? null : Clip.of(scene, picks);
		if (now != null) clip = now;
	}

	/** At the playhead. */
	public void paste() {
		Scene scene = scene();
		Clip now = clip;
		if (now == null || scene == null || desk == null) return;
		clock().pause();
		double t = clock().time();
		UUID picked = picks.track();
		if (picked == null && !picks.keys().isEmpty()) {
			Track of = scene.trackOf(picks.keys().iterator().next());
			picked = of == null ? null : of.id();
		}
		List<Desk.Put> all = new ArrayList<>();
		for (Clip.Row row : now.rows()) if (refuses(now.target(scene, row, picked))) return;
		for (Clip.Row row : now.rows()) {
			Track to = now.target(scene, row, picked);
			if (to != null) {
				// What is replaced keeps nothing of its own.
				all.addAll(Clip.puts(row, to.id(), t));
				continue;
			}
			JsonObject settings = row.settings().isEmpty() ? null : row.settings();
			desk.addTrack(row.kind(), row.name(), row.color(), settings, Clip.puts(row, NEW, t)).thenAccept(this::pickSoon).exceptionally(_ -> null);
		}
		put(all);
	}

	public void pickAll() {
		Scene scene = scene();
		if (scene != null) picks.only(scene.tracks().stream().filter(one -> !rows.isLocked(one.id())).filter(one -> picks.track() == null || one.id().equals(picks.track())).flatMap(one -> one.keys().stream()).map(Key::id).toList());
	}

	/** Moves what is picked by so many frames of the video. */
	public void nudge(int frames) {
		Scene scene = scene();
		if (desk == null || scene == null || picks.keys().isEmpty()) return;
		List<Desk.Put> all = picks.moved(scene, frames / scene.fps());
		if (all == null) say(Say.say("taken"), Say.say("taken.hint"), true);
		else desk.put(all).exceptionally(_ -> List.of());
	}

	/** The timeline shows what is picked, or everything if nothing is, or if it shows just that already. */
	public void zoomToPicked() {
		Scene scene = scene();
		double[] span = scene == null ? null : picks.span(scene);
		double from = axis.from(), to = axis.to();
		if (span != null) axis.show(span[0], span[1]);
		if (span == null || Math.abs(axis.from() - from) + Math.abs(axis.to() - to) < 1e-6) axis.whole();
	}

	/** Where a track for the look of the world begins: with what the game shows by itself, so that nothing jumps. Only seeing in the dark begins with all of it, because the game shows nothing of it. */
	static Value seen(Kind kind) {
		return kind == Kind.NIGHT_VISION ? new Value(1) : kind.tidy(Objects.requireNonNull(Value.of(kind, Air.now())));
	}

	/** Gives the scene a track for the look of the world. With its one keyframe it is like this all the time. It is not picked: whoever switches it on in the panel for that goes on there. */
	void addLook(Kind kind, Value value) {
		if (desk == null) return;
		// Whoever switches it on wants to see it.
		if (rows.isAlone()) showAllRows();
		desk.addTrack(kind, kind.key(), kind.color, null, List.of(fresh(NEW, kind, clock().time(), value))).exceptionally(_ -> List.of());
	}

	/** Changes every picked keyframe. {@code done} sends it; until then it is only shown. */
	public void change(java.util.function.BiFunction<Track, Key, Key> how, boolean done) {
		Scene scene = scene();
		if (desk == null || scene == null) return;
		desk.drag(null);
		scene = Objects.requireNonNull(desk.scene());
		List<Desk.Put> all = new ArrayList<>();
		for (Picks.Picked one : picks.in(scene)) {
			Key now = how.apply(one.track(), one.key());
			if (!now.equals(one.key())) all.add(Desk.Put.change(one.track(), now));
		}
		if (all.isEmpty()) return;
		if (done) desk.put(all).exceptionally(_ -> List.of());
		else desk.hold(all);
	}

	/** The way from every picked keyframe to its next one. */
	public void way(Way way) {
		change((_, key) -> key.with(way), true);
	}

	/** Here the video begins or ends. At the place where it is already, that is taken away again. */
	public void mark(boolean in) {
		Scene scene = scene();
		if (desk == null || scene == null) return;
		Double now = clock().time(), start = scene.in(), end = scene.out();
		if (in) start = start != null && Math.abs(start - now) < 1e-6 ? null : now;
		else end = end != null && Math.abs(end - now) < 1e-6 ? null : now;
		// The other end makes room, instead of an error about it.
		if (start != null && end != null && end <= start || start == null && end != null && end <= 0) {
			if (in) end = null;
			else start = null;
		}
		if (end != null && end <= 0) return;
		desk.range(start, end);
	}

	/** Takes away where the video begins, or ends, or both. */
	public void unmark(boolean in, boolean out) {
		Scene scene = scene();
		if (desk == null || scene == null) return;
		Double start = in ? null : scene.in(), end = out ? null : scene.out();
		if (!Objects.equals(start, scene.in()) || !Objects.equals(end, scene.out())) desk.range(start, end);
	}

	/** What a key does with the ends of the video and the markers, in the editor and without it. False if it is about something else. */
	boolean marks(Action action) {
		switch (action) {
			case MARK_IN, MARK_OUT -> mark(action == Action.MARK_IN);
			case CLEAR_IN, CLEAR_OUT, CLEAR_BOTH -> unmark(action != Action.CLEAR_OUT, action != Action.CLEAR_IN);
			case MARKER -> marker();
			default -> {
				return false;
			}
		}
		return true;
	}

	/** To the next marker, or to the one before. */
	private void marker(boolean on) {
		Scene scene = scene();
		if (scene == null) return;
		double now = clock().time(), near = 0.4 / scene.fps();
		var all = markers().values().stream().flatMap(List::stream).mapToDouble(one -> Axis.frame(one, scene.begins(), scene.fps()));
		var next = on ? all.filter(one -> one > now + near).min() : all.filter(one -> one < now - near).max();
		if (next.isEmpty()) return;
		clock().pause();
		clock().seek(next.getAsDouble());
		axis.follow(next.getAsDouble());
	}

	/** A marker in the recording, at the moment that is seen. */
	public void marker() {
		if (desk == null) return;
		ask(new double[] {clock().time()}, all -> {
			JsonObject args = new JsonObject();
			args.addProperty("recording_id", info.id().toString());
			args.addProperty("tick", Math.clamp(Math.round(all.getFirst().get("world_tick").getAsDouble()), 0, info.durationTicks() - 1));
			new CoreTools().call("marker_insert", args).whenComplete((_, failure) -> {
				if (failure != null) failed(failure);
			});
		});
	}

	public void renameMarker(Facts.Marker marker, String label) {
		JsonObject args = new JsonObject();
		args.addProperty("recording_id", info.id().toString());
		args.addProperty("marker_id", marker.id().toString());
		args.addProperty("label", label);
		markerTool("marker_update", args);
	}

	public void removeMarker(Facts.Marker marker) {
		JsonObject args = new JsonObject();
		args.addProperty("recording_id", info.id().toString());
		args.addProperty("marker_id", marker.id().toString());
		markerTool("marker_remove", args);
	}

	private void markerTool(String tool, JsonObject args) {
		new CoreTools().call(tool, args).whenComplete((_, failure) -> {
			if (failure != null) failed(failure);
		});
	}

	/** Takes back all that the AI did in its last turn, and remembers what stayed. */
	public void undoAiTurn() {
		var asked = desk == null ? null : desk.undoAiTurn();
		if (asked == null) return;
		asked.thenAccept(answer -> {
			cancelled = answer;
			if (!EditorScreen.isCompact()) return;
			// There is no list beside the picture, so the line of the turn says it.
			List<String> kept = Say.kept(answer.kept(), scene());
			say(Say.say(answer.changed() ? "undo_ai.done" : "undo_ai.nothing"), kept.isEmpty() ? "" : Say.say("undo_ai.kept") + " " + String.join(", ", kept), false);
		}).exceptionally(_ -> null);
	}

	// ---- whom to follow

	/** Waits for a click on somebody in the picture. */
	public void pick(@Nullable Consumer<Target> then) {
		picking = then;
	}

	public @Nullable Consumer<Target> picking() {
		return picking;
	}

	public void picked(Target target) {
		Consumer<Target> then = picking;
		picking = null;
		names.put(target.id, target.name);
		if (then != null) then.accept(target);
	}

	/** Everybody who is there at the playhead, the nearest first. */
	public void targets(Consumer<List<Target>> then) {
		ask(new double[] {clock().time()}, all -> {
			JsonObject now = all.getFirst();
			JsonArray pos = now.getAsJsonArray("pos");
			Vec3 eye = new Vec3(pos.get(0).getAsDouble(), pos.get(1).getAsDouble(), pos.get(2).getAsDouble());
			Vec3 from = view == View.SCENE || replay == null ? eye : game.gameRenderer.mainCamera().position();
			JsonObject args = new JsonObject();
			args.addProperty("recording_id", info.id().toString());
			args.addProperty("tick", Math.clamp(Math.round(now.get("world_tick").getAsDouble()), 0, info.durationTicks() - 1));
			new CoreTools().call("summary_at", args).whenComplete((answer, failure) -> {
				if (failure != null) {
					failed(failure);
					return;
				}
				List<Target> found = new ArrayList<>();
				List<Boolean> players = new ArrayList<>();
				for (JsonElement one : answer.getAsJsonObject().getAsJsonArray("entities")) {
					JsonObject entity = one.getAsJsonObject();
					JsonArray at = entity.getAsJsonArray("pos");
					double far = from.distanceTo(new Vec3(at.get(0).getAsDouble(), at.get(1).getAsDouble(), at.get(2).getAsDouble()));
					Target target = new Target(UUID.fromString(entity.get("uuid").getAsString()), named(entity), far);
					// Things that lie around are rarely meant.
					if (entity.get("kind").getAsString().equals("player")) found.add(players.size(), target);
					else if (entity.get("kind").getAsString().equals("mob")) found.add(target);
					if (entity.get("kind").getAsString().equals("player")) players.add(true);
				}
				found.subList(players.size(), found.size()).sort(Comparator.comparingDouble(Target::distance));
				if (!closed) then.accept(found);
			});
		});
	}

	private boolean hiding;

	/** Whether a click in the picture picks something to hide. */
	public boolean isHiding() {
		return hiding;
	}

	public void hiding(boolean on) {
		hiding = on && replay != null;
	}

	private boolean lookWanted;

	/** Shows this group of the panel for how the world looks, wherever somebody asks for it. */
	void wantLook(String group) {
		picks.clear();
		Groups.want(group);
		lookWanted = true;
	}

	/** True once after {@link #wantLook}. */
	boolean takeLookWanted() {
		boolean now = lookWanted;
		lookWanted = false;
		return now;
	}

	boolean isLookWanted() {
		return lookWanted;
	}

	/** Such as {@code minecraft:zombie}, for everybody who was ever seen in the recording. */
	private final Map<UUID, String> types = new HashMap<>();

	/** The entry that speaks of all like this one: {@code players}, or that of its kind. Null as long as nobody knows. */
	@Nullable String kindOf(UUID who) {
		name(who);
		String type = types.get(who);
		return type == null ? null : type.equals("minecraft:player") ? "players" : "entity:" + type;
	}

	/** The kinds of creatures and things in the recording, as far as they are known. */
	java.util.Set<String> typesSeen() {
		if (!namesAsked) name(info.id());
		return new java.util.HashSet<>(types.values());
	}

	private static String named(JsonObject entity) {
		String name = entity.get("name").getAsString();
		return name.isBlank() ? Say.creature(entity.get("type").getAsString()) : name;
	}

	/** The name of somebody in the recording. */
	public String name(UUID who) {
		if (!namesAsked) {
			namesAsked = true;
			JsonObject args = new JsonObject();
			args.addProperty("recording_id", info.id().toString());
			args.addProperty("from_tick", 0);
			args.addProperty("to_tick", Math.max(0, info.durationTicks() - 1));
			new CoreTools().call("summary_entities_in_range", args).thenAccept(answer -> {
				for (JsonElement one : answer.getAsJsonObject().getAsJsonArray("items")) {
					JsonObject each = one.getAsJsonObject();
					UUID id = UUID.fromString(each.get("uuid").getAsString());
					names.putIfAbsent(id, named(each));
					types.put(id, each.get("type").getAsString());
				}
			}).exceptionally(_ -> null);
		}
		return names.getOrDefault(who, Say.say("somebody", Say.brief(who)));
	}

	// ---- the end

	/** Lets go of everything. Edits that are on their way still get there. */
	@Override
	public void close() {
		if (closed) return;
		last = open();
		leaveScene();
		closed = true;
		if (replay != null) replay.viewer().controls(true);
		pictures.close();
		recordings.close();
		RecordingPictures.closed();
		shelf.open(null);
	}
}
