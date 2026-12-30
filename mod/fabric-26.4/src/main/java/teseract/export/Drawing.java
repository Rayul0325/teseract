package teseract.export;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.device.GpuOutOfMemoryException;
import com.mojang.renderpearl.api.textures.GpuTexture;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import teseract.camera.CameraRange;
import teseract.camera.ShaderPacks;
import teseract.camera.Shots;
import teseract.core.Core;
import teseract.link.Cameras;
import teseract.link.Facts;
import teseract.link.GameFault;
import teseract.link.PictureRing;
import teseract.replay.Replay;
import teseract.replay.Replays;
import teseract.replay.Shows;
import teseract.replay.SodiumLand;
import teseract.worker.Worker;

/**
 * Draws one order of the core, frame by frame. The clock on the wall has no say: the world goes to the moment of a frame, all that belongs on it is waited for, the picture is taken, and only then comes
 * the next one.
 *
 * <p><b>The way there.</b> A video that goes on later begins at a frame in the middle. The world, with all that sounds in it and all smoke in the air, then passes through the frames before, without being
 * drawn. It arrives as if the video had been made in one go. With a shader pack the last few of them are drawn too, because packs put a picture together from those before.
 *
 * <p><b>Sound</b> for a frame is known when the world has come to the next one, so the pictures wait for it. The moment after the last frame is worked out for that.
 */
final class Drawing implements Replay.Driver {
	/** What came of it. */
	enum End {
		DONE, CANCELLED, FAILED,
		/** The core is gone. */
		LOST,
		/** The core is there but does not answer, and the user did not want to wait. */
		LEFT
	}

	/** The graphics card has not enough memory for pictures of this size. */
	static final class NoRoom extends RuntimeException {
		NoRoom(String why) {
			super(why);
		}

		static boolean isIn(Throwable why) {
			for (Throwable one = why; one != null; one = one.getCause()) if (one instanceof NoRoom || one instanceof GpuOutOfMemoryException) return true;
			return false;
		}
	}

	interface Listener {
		/** Everything was given back. {@code why} only if it failed. */
		void ended(Drawing drawing, End end, @Nullable GameFault why);
	}

	private enum Phase {
		/** The cameras of all frames are on their way. */
		WAITS,
		/** Through the frames before the first one that is drawn. */
		WALKS, DRAWS,
		/** The last pictures are on their way to the core. */
		ENDS
	}

	private static final Logger LOG = LogUtils.getLogger();
	/** So many ticks are run through at most, 10 minutes of the world. That takes some seconds. Whatever still sounds from before then is a song or a sound that goes round, and those know by themselves where they are. */
	private static final double LONGEST_WAY = 12_000;
	/** Without sound it is only about what flies in the air. */
	private static final double SHORT_WAY = 600;
	private static final int MOST_FRAMES = 500_000;
	/**
	 * Sodium needs some frames to find and build what has come into view. Then the game first only looks, frame after frame, and draws once when all is there. That is quicker, and a shader pack needs it: it
	 * makes smooth edges from the frames before, and a moment that was drawn five times looks sharper than one that was drawn twice.
	 */
	private static final boolean LOOKS = FabricLoader.getInstance().isModLoaded("sodium");
	/** A block that came into view may be built one frame later. */
	private static final int LEAST = 3;
	/** In blocks, and in degrees. */
	private static final double CLOSE = 4, CLOSE_DEGREES = 20;
	/** Before the core gives up. The words of the game are better. */
	private static final long LONGEST_NANOS = 120_000_000_000L;
	/** So often the core hears that it goes on, if no picture comes. It gives up after five minutes without a word. */
	private static final long WORD_NANOS = 30_000_000_000L;
	/** A core that is well takes a picture or says something much sooner. */
	private static final long SILENT_NANOS = 5_000_000_000L;
	/** For the way there, in one round of the game. */
	private static final long BUDGET = Worker.isActive() ? 200_000_000 : 40_000_000;
	/** So often is the menu drawn. Buttons still follow the mouse, and the video hardly notices. */
	private static final long MENU_NANOS = 60_000_000;

	final Facts.ExportOrder order;
	private final Minecraft game = Minecraft.getInstance();
	private final Replay replay;
	private final Listener listener;
	private final Worker.Work work = Worker.work();
	private final Pictures pictures;
	private final PictureRing ring;
	private final CameraRange cameras;
	private final Moments moments;
	private final Hearing hearing;
	private final Runnable putBack;
	private final Shows shows;
	private List<String> without = List.of();
	private final int first, total;
	private Phase phase = Phase.WAITS;
	private int known;
	/** The first frame that is drawn, the frame that is wanted now, how often it was drawn, and how often everything was on it. */
	private int visible, target, drawn, complete;
	/** All land is there for the frame that is wanted now; and whether this round was drawn, not only looked. */
	private boolean looked, rendered;
	/** Something on the picture did not come in time. */
	private boolean lacks;
	/** Whoever wants the video was told that it shows land that was not recorded yet. Once is enough. */
	private boolean told;
	/** The game cannot find the land any more. */
	private boolean blind;
	/** The one that was drawn last, and the one on the last picture that was good. */
	private @Nullable ClientLevel world, taken;
	/** What was drawn before has nothing to do with the frame that is wanted now, so it is drawn until nothing of that is left. */
	private boolean settles;
	/** The world is still on its way to the frame. */
	private boolean arriving, drew, pausing, paused, said, over;
	private int delivered;
	private long begun = System.nanoTime(), lastNews = begun, lastWord = begun, drawsSince, lastMenu;
	private int extra;
	/** Nanoseconds since the first picture: looking for what is on a picture, drawing it, waiting for a place for it. The rest is the way of the world. And when the present round began, and its drawing. */
	private long looking, drawing, waiting, roundBegan, drawingBegan;

	/** Fails if the picture file cannot be used or the graphics card has no room for such pictures. */
	Drawing(Facts.ExportOrder order, Replay replay, Listener listener) throws IOException {
		this.order = order;
		this.replay = replay;
		this.listener = listener;
		first = Math.toIntExact(order.firstFrame());
		total = Math.toIntExact(order.framesTotal());
		Facts.ExportSettings settings = order.settings();
		shows = Shows.of(settings, order.visible());
		try {
			checkRoom(order.ring().width(), order.ring().height());
			ring = Core.client().openRing(order.ring());
			try {
				pictures = new Pictures(Core.client(), ring, order);
			} catch (RuntimeException e) {
				ring.close();
				throw e;
			}
		} catch (IOException | RuntimeException e) {
			work.close();
			throw e;
		}
		moments = new Moments(settings.fps(), total, replay.last(), order.sound() == null ? 48_000 : order.sound().rate());
		hearing = new Hearing(game, moments, order.recordingId(), order.sound(), settings.gameMusic());
		cameras = new CameraRange(Facts.CameraSource.job(order.jobId()));
		putBack = remember();
		try {
			cameras.ask(order.start(), settings.fps(), total + 1);
			// What sounds now is of another moment.
			game.getSoundManager().stop();
			replay.playback().pause();
			replay.listen(hearing);
			replay.viewer().show(shows);
			Canvas.begin(game, order.ring().width(), order.ring().height());
			SodiumLand.atOnce(true);
			replay.drive(this);
		} catch (Throwable e) {
			over = true;
			giveBack(false, true);
			throw e;
		}
	}

	/** Two pictures of this size, as the game needs at least. Without room for them it would break down in the middle. */
	private static void checkRoom(int width, int height) {
		int most = RenderSystem.getDevice().getDeviceInfo().limits().maxTextureSize();
		if (width > most || height > most) throw new NoRoom("the graphics card has pictures of at most " + most + "x" + most);
		List<GpuTexture> some = new ArrayList<>();
		try {
			for (GpuFormat format : List.of(GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT, GpuFormat.D32_FLOAT)) some.add(RenderSystem.getDevice().createTexture("Teseract room", GpuTexture.USAGE_RENDER_ATTACHMENT, format, width, height, 1, 1));
		} finally {
			some.forEach(GpuTexture::close);
		}
	}

	/** What has to be put back when it is over. */
	private Runnable remember() {
		Runnable view = replay.viewer().keep();
		Replay.Driver driver = replay.driver();
		boolean hidden = game.gui.hud.isHidden();
		if (hidden) game.gui.hud.toggle();
		return () -> {
			if (hidden != game.gui.hud.isHidden()) game.gui.hud.toggle();
			if (Replays.current() != replay) return;
			view.run();
			replay.listen(null);
			if (!replay.isDrivenBy(this)) return;
			if (Worker.isActive()) {
				// The recording stays open where it is: the next order is often about the same one.
				replay.playback().go(replay.time());
				replay.drive(null);
			} else {
				replay.drive(driver);
				Exports.comesBack(replay);
			}
		};
	}

	// ---- what others ask

	int total() {
		return total;
	}

	/** The core has so many frames of the video, those from before included. */
	int done() {
		return first + delivered;
	}

	/** The next frame is not drawn yet, but the world is on its way there. */
	boolean isOnTheWay() {
		return phase == Phase.WAITS || phase == Phase.WALKS;
	}

	/** Seconds until all is drawn, or -1 if nobody can tell yet. */
	double left() {
		double seconds = (System.nanoTime() - drawsSince) / 1e9;
		return delivered < 20 || seconds < 1 ? -1 : seconds / delivered * (total - first - delivered);
	}

	/** The core should have taken a picture or sent cameras long ago. */
	boolean isCoreSilent() {
		return !paused && (phase == Phase.WAITS || phase == Phase.ENDS || !pictures.hasPlace()) && System.nanoTime() - lastNews > SILENT_NANOS;
	}

	/** What this game cannot show of the scene. Empty until the first picture is drawn. */
	List<String> without() {
		return without;
	}

	boolean isPaused() {
		return paused;
	}

	void pause() {
		pausing = true;
	}

	void resume() {
		pausing = paused = said = false;
		lastNews = System.nanoTime();
	}

	// ---- the replay

	@Override
	public void frame(Replay replay, double seconds) {
		Cameras.Camera camera = phase == Phase.WAITS ? null : cameras.get(Math.min(target, total));
		if (camera != null) Shots.take(replay, camera, pace(), 0, true);
	}

	private Shots.Pace pace() {
		if (phase == Phase.DRAWS && settles) return Shots.Pace.still(drawn);
		// If a frame has to be drawn more than once, no time passes for it.
		return new Shots.Pace(drawn == 0 ? 1 / order.settings().fps() : 0, target);
	}

	/** The replay has done what it could for this round of the game, and nothing is drawn yet. */
	void moved() {
		if (over || !arriving || !replay.isShown()) return;
		arriving = false;
		// What was drawn on the way was something else.
		drawn = 0;
		settles = target == visible || isCut();
		getsAhead();
		byte[] sound = hearing.arrived(phase != Phase.WALKS && target > first);
		if (sound != null) pictures.sound(target - 1, sound);
		if (target == total) phase = Phase.ENDS;
	}

	/** Something of the video got done, if only one of the many drawings for its first picture. However long the whole takes, nobody gives up then. */
	private void getsAhead() {
		lastNews = System.nanoTime();
		if (lastNews - lastWord < WORD_NANOS) return;
		lastWord = lastNews;
		Exports.say(order, Facts.ExportGameState.RUNNING, done(), null, without);
	}

	/** Whether the picture has nothing to do with the one before: another moment, another place, or another world. */
	private boolean isCut() {
		if (moments.isCut(target) || taken != null && taken != game.level) return true;
		Cameras.Camera before = target < 1 ? null : cameras.get(target - 1), now = cameras.get(target);
		return before != null && now != null && Cuts.isCut(target < 2 ? null : cameras.get(target - 2), before, now, target >= total ? null : cameras.get(target + 1));
	}

	/** Whether hardly any land comes into view from one frame to the next: no cut, and no camera that leaps. */
	private boolean isClose(int frame) {
		Cameras.Camera a = cameras.get(target), b = cameras.get(frame);
		if (frame != target + 1 || a == null || b == null || moments.isCut(frame)) return false;
		double x = a.x() - b.x(), y = a.y() - b.y(), z = a.z() - b.z();
		return x * x + y * y + z * z < CLOSE * CLOSE && turn(a.yaw() - b.yaw()) + turn(a.pitch() - b.pitch()) + turn(a.roll() - b.roll()) + Math.abs(a.fov() - b.fov()) < CLOSE_DEGREES;
	}

	private static double turn(double degrees) {
		return Math.abs(Math.IEEEremainder(degrees, 360));
	}

	/** The world goes to this frame next. */
	private void go(int frame) {
		replay.follows(isClose(frame));
		target = frame;
		drawn = complete = 0;
		arriving = true;
		looked = lacks = false;
		hearing.comesTo(frame);
		// The two before are still needed to compare.
		cameras.forget(frame - 2);
	}

	/**
	 * Whether the game should draw nothing in this round, because nothing changes: it waits for the cameras or for the core. On the way to the first frame it does draw, although nobody looks: a
	 * graphics card with Sodium and Iris once hung there while worlds took each other's place without a frame in between. Whether that was the reason is not known; no other game does it.
	 */
	boolean isIdle() {
		drew = !(paused && pictures.isEmpty() || phase == Phase.WAITS || phase == Phase.DRAWS && !arriving && target >= first && !pictures.hasPlace());
		rendered = false;
		return !drew;
	}

	/** The game begins to look for what is on the picture. */
	void begins() {
		roundBegan = drawingBegan = System.nanoTime();
	}

	/** The picture is with the graphics card, or there was none. */
	void ended() {
		long now = System.nanoTime();
		if (!rendered) drawingBegan = now;
		looking += drawingBegan - roundBegan;
		drawing += now - drawingBegan;
	}

	/** Whether this round is drawn. If not, the game only looks for what there is to see. */
	boolean renders() {
		drawingBegan = System.nanoTime();
		// The first frame of a world is empty in every game, and Sodium and Iris make ready in it what they need to draw land.
		rendered = !LOOKS || arriving || looked || world != game.level;
		if (rendered) world = game.level;
		if (rendered) drawn++;
		return rendered;
	}

	@Override
	public boolean isExact() {
		return true;
	}

	@Override
	public void drawn(Replay replay) {
		if (over || !drew || phase != Phase.DRAWS || arriving) return;
		if (replay.isBlind()) {
			// Each picture would take half a minute, and none would show the land.
			blind = true;
			return;
		}
		if (!replay.isWhole()) lacks = true;
		if (!LOOKS) complete();
		else if (!rendered) looked = true;
	}

	/** Everything is on the picture that was drawn last. */
	private void complete() {
		complete++;
		getsAhead();
		if (complete < (settles ? Math.max(LEAST, ShaderPacks.settle()) : 1)) return;
		taken = game.level;
		extra += drawn - 1;
		if (target >= first) {
			// Right after a cut, and then once for each second.
			long landFrom = !told && (settles || target == first || target % Math.max(1, Math.round(order.settings().fps())) == 0) ? replay.landFrom((double) order.ring().width() / order.ring().height()) : -1;
			told |= landFrom >= 0;
			pictures.take(target, game.gameRenderer.mainRenderTarget(), lacks, landFrom);
			if (target == first) {
				drawsSince = System.nanoTime();
				looking = drawing = waiting = 0;
				Cameras.Camera camera = cameras.get(target);
				without = Shots.without(camera == null ? null : camera.look(), shows);
				if (!without.isEmpty()) Exports.say(order, Facts.ExportGameState.RUNNING, done(), null, without);
			}
		}
		if (pausing && target + 1 > first) paused = true;
		go(target + 1);
	}

	// ---- one round of the game after the other

	/** After every frame of the game, drawn or not. */
	void work() {
		if (over) return;
		int count = pictures.look();
		if (count > 0) {
			delivered += count;
			lastNews = lastWord = System.nanoTime();
		}
		if (ring.isLost()) {
			end(End.LOST, null);
			return;
		}
		if (Replays.current() != replay) {
			fail(Replays.isMemoryFull(replay) ? Exports.NO_MEMORY : Exports.CLOSED);
			return;
		}
		if (blind) {
			fail(Exports.NO_LAND);
			return;
		}
		if (pictures.broken() != null) {
			fail(String.valueOf(pictures.broken()));
			return;
		}
		if (cameras.ended() != null) {
			fail("no cameras: " + cameras.ended().message());
			return;
		}
		if (replay.isBuilding()) getsAhead();
		if (paused) {
			if (!drew && !said) Exports.say(order, Facts.ExportGameState.PAUSED, done(), null, List.of());
			said |= !drew;
			sleep();
		} else if (System.nanoTime() - lastNews > LONGEST_NANOS) {
			fail("frame " + target + " of " + total + " did not come, " + phase + (arriving ? ", the world is on its way" : ""));
			return;
		}
		switch (phase) {
			case WAITS -> begin();
			case WALKS -> walk();
			case DRAWS -> {
				if (!drew) sleep();
				else if (LOOKS && rendered && looked && !arriving) complete();
			}
			case ENDS -> {
				if (pictures.isEmpty()) {
					end(End.DONE, null);
					return;
				}
			}
		}
		if (!Worker.isActive() && System.nanoTime() - lastMenu > MENU_NANOS) {
			Canvas.drawMenu(game);
			lastMenu = System.nanoTime();
		}
	}

	private void sleep() {
		long since = System.nanoTime();
		pictures.await(2);
		waiting += System.nanoTime() - since;
	}

	private void begin() {
		for (Cameras.Camera one; known <= total && (one = cameras.get(known)) != null; known++) {
			moments.put(known, one.worldTick());
			lastNews = System.nanoTime();
		}
		if (known <= total) {
			sleep();
			return;
		}
		boolean sound = order.sound() != null;
		int from = moments.lead(first, sound ? order.settings().gameMusic() ? Double.MAX_VALUE : LONGEST_WAY : SHORT_WAY, MOST_FRAMES);
		visible = ShaderPacks.isInUse() ? Math.max(from, first - ShaderPacks.settle()) : first;
		LOG.info("Draws a video of {} frames, {}x{}, from frame {} on; the way there begins at frame {}", total, order.ring().width(), order.ring().height(), first, from);
		phase = from < visible ? Phase.WALKS : Phase.DRAWS;
		// The world may be there already, but nobody has heard how it came there.
		replay.again();
		go(from);
	}

	/** Through the frames that are not drawn. Those without a tick of their own are left out, but not the last ones: the camera has to come from the right place. */
	private void walk() {
		long until = System.nanoTime() + BUDGET;
		ClientLevel here = game.level;
		// A new world is drawn before it goes on.
		while (!over && System.nanoTime() < until && game.level == here) {
			if (arriving) {
				Replays.frame();
				if (Replays.current() != replay) return;
				if (replay.isShown()) game.gameRenderer.mainCamera().update(game.getDeltaTracker());
				moved();
				// Data is on its way.
				if (arriving) return;
			}
			if (target >= visible) {
				phase = Phase.DRAWS;
				return;
			}
			int next = target + 1;
			while (next < visible - 2 && moments.ticks(next) == moments.ticks(target)) next++;
			// The first one that is drawn belongs to the drawing.
			if (next == visible) phase = Phase.DRAWS;
			go(next);
			if (phase == Phase.DRAWS) return;
		}
	}

	private void fail(String detail) {
		end(End.FAILED, GameFault.exportFailed(detail));
	}

	/** The game breaks down, or goes on after it ran out of memory. {@code card} is false if the graphics card is lost: then nothing is asked of it. */
	void breaks(boolean card) {
		if (over) return;
		over = true;
		giveBack(false, card);
	}

	/** Whatever goes wrong with one of these, the others are still done. */
	private void giveBack(boolean done, boolean card) {
		quietly(() -> SodiumLand.atOnce(false));
		quietly(() -> pictures.close(done, card));
		quietly(hearing::close);
		quietly(cameras::close);
		world = taken = null;
		if (card) quietly(Canvas::end);
		quietly(putBack);
		quietly(work::close);
	}

	static void quietly(Runnable part) {
		try {
			part.run();
		} catch (Throwable e) {
			LOG.error("After a video, a part of the game was not put back", e);
		}
	}

	/** Where the time of the game went, in milliseconds for each picture. */
	private String times(double seconds) {
		double each = 1e6 * delivered;
		return String.format(java.util.Locale.ROOT, "%.2f ms looking, %.2f ms drawing, %.2f ms waiting for a place, %.2f ms for the world and the rest", looking / each, drawing / each, waiting / each, (seconds * 1e9 - looking - drawing - waiting) / each);
	}

	/** Gives everything back. */
	void end(End end, @Nullable GameFault why) {
		if (over) return;
		over = true;
		double seconds = (System.nanoTime() - drawsSince) / 1e9;
		if (delivered > 0) LOG.info("Drew {} frames of a video in {} s, {} for each second; {} s until the first one; {} frames drawn twice; {}; {}", delivered, (float) seconds, (float) (delivered / seconds), (float) ((drawsSince - begun) / 1e9), extra, pictures.times(delivered), times(seconds));
		if (why != null) LOG.warn("The video ends at frame {}: {}", done(), why.detail());
		giveBack(end == End.DONE, true);
		listener.ended(this, end, why);
	}
}
