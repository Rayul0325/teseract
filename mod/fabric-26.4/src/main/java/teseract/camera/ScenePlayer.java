package teseract.camera;

import com.google.gson.JsonArray;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import teseract.link.Cameras;
import teseract.link.CoreError;
import teseract.link.Facts;
import teseract.replay.Replay;
import teseract.replay.Shows;

/**
 * A scene on the screen of the user's game. It drives an open recording: the {@link VideoClock} says which moment of the video is wanted, the core says what that looks like, and
 * the game shows it. At rest that is exactly the picture that a video has at this moment. When somebody changes the scene, the picture follows by itself.
 *
 * <pre>
 * ScenePlayer player = new ScenePlayer(replay, Facts.CameraSource.scene(id));
 * player.clock().frames(inPoint, fps);
 * player.clock().seek(2.5);
 * player.clock().play();
 * player.close();
 * </pre>
 */
public final class ScenePlayer implements Replay.Driver, AutoCloseable {
	/** While it plays, cameras for so many moments of a second are there, or more: no screen shows the way between two of them. */
	private static final double FINE = 240;
	/** So many seconds of them are asked for at once. The next ones are asked for when half of them are left. */
	private static final double AHEAD = 4;

	private final Replay replay;
	private final VideoClock clock = new VideoClock();
	/** One moment, for a clock at rest. */
	private final CameraRange still;
	private CameraRange playing, next;
	private boolean plays, through = true, closed;
	/**
	 * The world cannot run backward, it can only leap, and then its land is built anew. So while the clock goes back, the camera glides through a world that stands still, and from time to time the world
	 * leaps. Until all of it is there again nobody should see it: see {@link #isLeaping}.
	 */
	private boolean back, covered;
	private double world;
	private long leapt, arrived;
	private Cameras.@Nullable Camera waiting;
	/** There is nothing new in the world before the next tick, and nobody waits longer than this for the last bit of land. */
	private static final long TICK = 50_000_000, LONGEST = 1_000_000_000;
	private long waited;
	private int leaps;
	private double aspect;
	private Cameras.@Nullable Camera shown;
	private double shownTime = Double.NaN;
	/** Frames since something else was shown. */
	private int same;
	private @Nullable Shows shows;
	private List<Facts.WarningSpan> warnings = List.of();

	/**
	 * Drives this recording from now on. As in a video that nobody has set up, neither the screen nor the hands nor names are seen; tell {@link teseract.replay.Viewer#show} what the export settings of
	 * the scene say.
	 */
	public ScenePlayer(Replay replay, Facts.CameraSource scene) {
		this.replay = replay;
		still = new CameraRange(scene);
		playing = new CameraRange(scene);
		next = new CameraRange(scene);
		replay.viewer().show(false, false, false);
		replay.drive(this);
	}

	public VideoClock clock() {
		return clock;
	}

	/**
	 * Whether the scene's camera is the one that is looked through, as from the beginning. Otherwise the {@link teseract.replay.Viewer} of the recording is free, to fly for example, and only the moment and the
	 * time of day are those of the scene.
	 */
	public void throughCamera(boolean on) {
		if (through && !on) letGo();
		through = on;
	}

	/** Shows the scene as if it had only these tracks, or all of it for null. */
	public void only(@Nullable List<UUID> tracks) {
		for (CameraRange one : List.of(still, playing, next)) one.only(tracks);
	}

	/** Shows the moment at rest as if these keyframes were in the scene already, or as it is for null. For what somebody drags. What plays is the scene as it is. */
	public void draft(@Nullable JsonArray keyframes) {
		still.draft(keyframes);
	}

	/** The free camera begins where the scene's was. */
	private void letGo() {
		if (shown != null) replay.viewer().flight().put(shown.x(), shown.y(), shown.z(), Shots.angle(shown.yaw()), Shots.angle(shown.pitch()));
		replay.viewer().fly();
	}

	/**
	 * The width of the video divided by its height. The game still fills its whole picture, so whoever shows that in a frame of this shape sees what the video will show. 0 is the shape
	 * of the picture itself, as from the beginning.
	 */
	public void aspect(double aspect) {
		this.aspect = aspect;
	}

	/** What the core said about the moment on the screen, or null before the first answer. */
	public Cameras.@Nullable Camera camera() {
		return shown;
	}

	/** What is not as the scene wants it at the moment on the screen. */
	public List<Facts.WarningSpan> warnings() {
		return warnings;
	}

	/** The world and the camera are at the moment of the clock. */
	public boolean isShown() {
		return shownTime == clock.time() && replay.isShown();
	}

	/** Why the core has no more cameras, for example because the scene was deleted, or null. The last picture stays. */
	public @Nullable CoreError ended() {
		return still.ended() != null ? still.ended() : playing.ended() != null ? playing.ended() : next.ended();
	}

	/** Standing still, it is what a preview and the video show. While somebody moves it, a search for each frame would cost too much. */
	@Override
	public boolean isExact() {
		return !clock.isPlaying() && through && same > 0;
	}

	@Override
	public void frame(Replay replay, double seconds) {
		if (closed) return;
		if (clock.isPlaying() && ended() != null) clock.pause();
		if (clock.isPlaying()) {
			if (!plays || back != clock.isGoingBack()) {
				if (clock.isGoingBack()) turn(replay);
				else if (back) straight(replay);
				ask(playing, clock.time());
			}
			plays = true;
			// While the world or the cameras are still on their way, the clock waits. Backward the world is always on its way.
			if ((back || replay.isShown()) && at(clock.time()) != null) clock.pass(seconds);
		}
		if (back && !clock.isPlaying()) straight(replay);
		double time = clock.time();
		Cameras.Camera camera;
		if (clock.isPlaying()) {
			camera = at(time);
			if (camera != null) warnings = playing.warnings(index(playing, time));
		} else {
			plays = false;
			still.ask(time, clock.fps(), 1);
			camera = still.get(0);
			if (camera != null) warnings = still.warnings(0);
		}
		Shows wanted = replay.viewer().shows();
		same = (camera == null || camera.equals(shown)) && wanted.equals(shows) ? same + 1 : 0;
		shows = wanted;
		if (camera != null) {
			shown = camera;
			shownTime = time;
		}
		if (shown == null) return;
		Cameras.Camera shown = back ? behind(replay, this.shown) : this.shown;
		Shots.Pace pace = clock.isPlaying() ? new Shots.Pace(seconds, -1) : same < ShaderPacks.settle() ? Shots.Pace.still(same) : new Shots.Pace(seconds, same);
		if (through) Shots.take(replay, shown, pace, aspect, false);
		else Shots.around(replay, shown, pace, aspect);
	}

	private void turn(Replay replay) {
		back = true;
		world = Double.NaN;
		leaps = 0;
		waited = 0;
		leapt = arrived = 0;
		waiting = null;
		// The same second of sounds again and again, from further back each time.
		replay.silent(true);
	}

	private void straight(Replay replay) {
		back = false;
		replay.silent(false);
	}

	/** The camera as it is, and the world as far as it has come. */
	private Cameras.Camera behind(Replay replay, Cameras.Camera now) {
		long nanos = System.nanoTime();
		if (Double.isNaN(world)) {
			world = now.worldTick();
			leapt = arrived = nanos;
		} else if (isLeaping()) {
			// All land of a picture is known to be there only while the camera stands.
			if (waiting != null && !replay.isDrawn() && nanos - leapt < LONGEST) return waiting;
			arrived = nanos;
			waited += arrived - leapt;
		} else if (covered && nanos - arrived >= Math.max(TICK, arrived - leapt) && Math.ceil(now.worldTick()) != Math.ceil(world)) {
			world = now.worldTick();
			leapt = nanos;
			leaps++;
			return waiting = in(now, world);
		}
		return in(now, world);
	}

	private static Cameras.Camera in(Cameras.Camera now, double tick) {
		return new Cameras.Camera(now.x(), now.y(), now.z(), now.yaw(), now.pitch(), now.roll(), now.fov(), tick, now.timeOfDay(), now.eyes(), now.aside(), now.look());
	}

	/** While this is so, the land is not there yet, and whoever shows the picture keeps the one before. */
	public boolean isLeaping() {
		return back && arrived < leapt;
	}

	/** Whether somebody does that. Otherwise the world stands still while the clock goes back. */
	public void covered(boolean on) {
		covered = on;
	}

	/** How often the world has leapt since the clock began to go back, and how many seconds that took. For tests, which measure how it looks. */
	public int leaps() {
		return leaps;
	}

	public double waited() {
		return waited / 1e9;
	}

	/** Asks for the moments that come next, seen from this one. */
	private void ask(CameraRange of, double time) {
		if (!clock.isGoingBack()) {
			of.ask(time, rate(), size());
			return;
		}
		int count = (int) Math.min(size(), Math.floor(time * rate() + 0.5) + 1);
		of.ask(time - (count - 1) / rate(), rate(), count);
	}

	/** Every frame of the video is among the moments, and with a power of two it is exactly the same moment. */
	private double rate() {
		double rate = clock.fps();
		while (rate < FINE) rate *= 2;
		return rate;
	}

	private int size() {
		return (int) Math.ceil(AHEAD * rate());
	}

	private static int index(CameraRange of, double time) {
		return Math.clamp(Math.round((time - of.start()) * of.fps()), -1, Integer.MAX_VALUE);
	}

	/** The camera while it plays, or null if it has not come yet. */
	private Cameras.@Nullable Camera at(double time) {
		if (playing.fps() != rate() || index(playing, time) < 0 || index(playing, time) >= playing.count()) {
			// Somebody went somewhere else, or the next ones are late.
			if (next.fps() == rate() && index(next, time) >= 0 && index(next, time) < next.count()) swap();
			else ask(playing, time);
		}
		int index = index(playing, time);
		boolean goesBack = clock.isGoingBack();
		// The first one of all has nothing before it.
		if (goesBack ? index < playing.count() / 2 && playing.start() * playing.fps() >= 1 : index > playing.count() / 2) {
			ask(next, playing.start() + playing.count() / 2 / playing.fps());
			if (next.get(index(next, time)) != null) {
				swap();
				index = index(playing, time);
			}
		}
		return playing.get(index);
	}

	private void swap() {
		CameraRange old = playing;
		playing = next;
		next = old;
	}

	/** Gives the recording back to its plain clock, at the moment where it stands, if no other driver has taken it over. */
	@Override
	public void close() {
		if (closed) return;
		closed = true;
		if (back) straight(replay);
		still.close();
		playing.close();
		next.close();
		// Somebody else may have taken over already.
		if (!replay.isDrivenBy(this)) return;
		replay.playback().pause();
		replay.playback().go(replay.time());
		replay.drive(null);
		replay.viewer().show(true, true, true);
		if (through) letGo();
	}
}
