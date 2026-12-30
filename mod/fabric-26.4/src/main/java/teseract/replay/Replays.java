package teseract.replay;

import com.mojang.logging.LogUtils;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import net.minecraft.client.CameraType;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.resources.sounds.TickableSoundInstance;
import net.minecraft.world.entity.Entity;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import teseract.core.Core;
import teseract.link.CoreClient;
import teseract.link.CoreFailure;
import teseract.link.Facts;
import teseract.link.GameFault;
import teseract.link.Incoming;
import teseract.link.ToCore;
import teseract.link.ToGame;
import teseract.worker.Worker;

/**
 * Opens and closes recordings, in the user's game and in a hidden one. There is at most one at a time in a game; other games may have the same one open.
 * Mixins ask here what a replay changes in the game. While none is open, that costs a comparison. Only on the game's thread.
 */
public final class Replays {
	private Replays() {}

	private static final Logger LOG = LogUtils.getLogger();

	/** Somebody opened another recording, or closed this one, before it was shown. */
	public static final class CalledOff extends Exception {
		CalledOff() {
			super("another recording is opened, or this one was closed");
		}
	}

	/** This recording cannot be played here, and there are words for it. */
	static final class Unplayable extends Exception {
		enum Why { EMPTY, OTHER_MOD }

		final Why why;

		Unplayable(Why why) {
			super(why == Why.EMPTY ? "the recording is empty" : "another mod changes the same part of the game, so playing recordings is off");
			this.why = why;
		}
	}

	/** One recording from the wish to see it until it is closed. */
	private static final class Session {
		final UUID id;
		final @Nullable Screen back;
		final CompletableFuture<Replay> opened = new CompletableFuture<>();
		final Worker.Work work = Worker.work();
		@Nullable Replay replay;
		/** What went wrong, if that is why it ends. */
		@Nullable Throwable why;

		Session(UUID id, @Nullable Screen back) {
			this.id = id;
			this.back = back;
		}

		void ended() {
			opened.completeExceptionally(why == null ? new CalledOff() : why);
		}
	}

	private static @Nullable Session now;
	/** The world of a recording is on the screen. */
	private static boolean on;
	private static @Nullable Task points;
	private static long frameAt;
	/** Frames that are being made. More than one: while a world is left, the game shows a frame of its own. */
	private static int making;
	private static final List<Runnable> LATER = new ArrayList<>();
	private static @Nullable Double fade;
	private static @Nullable CameraType cameraType;

	/** Called once, in every game. */
	public static void begin() {
		LogGuard.begin();
		Packs.begin();
		CoreClient core = Core.client();
		core.onRequest(ToGame.OpenRecording.class, asked -> {
			if (Worker.isActive()) answer(asked, open(asked.message().recordingId(), null));
			else ReplayMenus.askToOpen(asked);
		});
		core.onRequest(ToGame.CloseRecording.class, asked -> {
			close();
			asked.reply(null);
		});
		if (Worker.isActive()) {
			core.onRequest(ToGame.MakeRestartPoints.class, Replays::makePoints);
			core.onRequest(ToGame.ImportBegin.class, Replays::bringIn);
		} else ReplayMenus.begin();
	}

	static void answer(Incoming<ToGame.OpenRecording> asked, CompletableFuture<Replay> opened) {
		opened.whenComplete((_, failure) -> {
			if (failure == null) asked.reply(null);
			else asked.fail(fault(failure));
		});
	}

	/** For the core: why {@link #open} failed. */
	public static GameFault fault(Throwable failure) {
		Throwable why = failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure;
		if (why instanceof CalledOff) return GameFault.CLIENT_BUSY;
		// That is about hidden games. The user's own has its memory from the launcher.
		if (Worker.isActive() && GameFault.isMemory(why)) return GameFault.NOT_ENOUGH_MEMORY;
		return why instanceof CoreFailure core && !core.code().equals(CoreFailure.NO_LINK) ? new GameFault(core.code(), null) : GameFault.internal(Unsaid.words(why));
	}

	/** For the core: why this recording is not open any more, in the middle of being drawn. */
	public static GameFault closed(Replay replay) {
		Throwable why = replay.broken();
		return why == null ? GameFault.internal("the recording was closed while it was drawn") : fault(why);
	}

	/** Whether this recording is not open any more because Java had no memory left. */
	public static boolean isMemoryFull(Replay replay) {
		return GameFault.isMemory(replay.broken());
	}

	// ---- open and close

	/** The open recording, also while it is still being opened to its first picture, or null. */
	public static @Nullable Replay current() {
		return now == null ? null : now.replay;
	}

	/**
	 * Opens a recording and stops at its beginning. The result comes when its first moment is there, or a {@link CoreFailure}, for example {@code version_mismatch} with words
	 * to show ({@code teseract.core.CoreTexts}).
	 *
	 * <p>Until the recording is there, a screen says that it is being opened. If the user is in a world, that world is saved and left first, and a server is left. Tell the user before you call this; {@link ReplayMenus#open} does. {@code back} is the
	 * screen that comes when the recording is closed, null for the title screen.
	 */
	public static CompletableFuture<Replay> open(UUID recording, @Nullable Screen back) {
		if (now != null && now.id.equals(recording) && !now.opened.isCompletedExceptionally()) return now.opened;
		if (!ReplayMixins.areIn()) return CompletableFuture.failedFuture(new Unplayable(Unplayable.Why.OTHER_MOD));
		if (on && making > 0) {
			CompletableFuture<Replay> later = new CompletableFuture<>();
			afterFrame(() -> open(recording, back).whenComplete((replay, failure) -> {
				if (failure == null) later.complete(replay);
				else later.completeExceptionally(failure);
			}));
			return later;
		}
		Minecraft game = Minecraft.getInstance();
		// Whoever is on the way to another recording comes back to where that way began.
		Screen from = back instanceof ReplayMenus.Opening ? now == null ? null : now.back : back;
		Screen opening = new ReplayMenus.Opening();
		if (now != null) end(opening);
		else game.gui.setScreen(opening);
		Session session = new Session(recording, from);
		now = session;
		Core.client().openReplay(recording).whenComplete((facts, failure) -> {
			if (now != session) return;
			if (failure != null) {
				fail(session, failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure);
				return;
			}
			if (facts.info().durationTicks() == 0) {
				fail(session, new Unplayable(Unplayable.Why.EMPTY));
				return;
			}
			if (game.level != null) {
				game.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE);
				if (now != session) return;
				game.gui.setScreen(new ReplayMenus.Opening());
			}
			session.replay = new Replay(game, facts);
			frameAt = System.nanoTime();
			tell(recording);
		});
		return session.opened;
	}

	/** Closes the recording. The screen from before comes back, and nothing of it is left. In the middle of a frame that happens right after it, as {@link #afterFrame} says. */
	public static void close() {
		Session session = now;
		afterFrame(() -> {
			if (now == session) end(null);
		});
	}

	/**
	 * Runs this now, or after the frame that is being made. The game first collects what is on a frame, then the menus are asked, and then all is drawn. The buttons of the editor are pressed in the middle of that, and the world that was
	 * collected has to be there until it is drawn. So whatever takes a world away goes through here if a menu can ask for it.
	 */
	public static void afterFrame(Runnable what) {
		if (making == 0) what.run();
		else LATER.add(what);
	}

	/**
	 * Around every frame that the game makes. New land fades in over real time, and creatures in fading land are not drawn at all, so while a recording is drawn nothing fades. Between the frames the setting is the user's own:
	 * the settings of the game can be opened and changed over a recording.
	 */
	public static void making(Runnable frame) {
		OptionInstance<Double> setting = on && fade == null ? Minecraft.getInstance().options.chunkSectionFadeInTime() : null;
		if (setting != null) {
			fade = setting.get();
			setting.set(0.0);
		}
		making++;
		try {
			frame.run();
		} finally {
			making--;
			if (setting != null) {
				// Unless somebody has chosen another one in the middle of the frame.
				if (setting.get() == 0) setting.set(fade);
				fade = null;
			}
		}
	}

	/** {@code instead} is shown instead of the screen from before. */
	private static void end(@Nullable Screen instead) {
		Session session = now;
		if (session == null) return;
		Screen next = instead != null ? instead : session.back != null ? session.back : new TitleScreen();
		Minecraft game = Minecraft.getInstance();
		if (on) {
			game.disconnect(next, false);
		} else {
			forget();
			// A world that was not left yet goes on.
			if (game.gui.screen() instanceof ReplayMenus.Opening) game.gui.setScreen(game.level == null ? next : null);
		}
		session.ended();
	}

	private static void fail(Session session, Throwable why) {
		LOG.warn("The recording {} cannot be played: {}", session.id, Unsaid.words(why));
		boolean shown = session.opened.isDone();
		// Whoever waits for it hears that, and not that it was called off, and only when the game is back where it belongs.
		session.why = why;
		if (now == session) end(null);
		session.ended();
		if (shown && !Worker.isActive()) ReplayMenus.broke(why);
	}

	/** Called before the game throws away any world, whoever wants it. */
	public static void leaving() {
		if (!on) return;
		Session session = now;
		Task making = points;
		if (session != null && session.replay != null) session.replay.leave();
		if (making != null) making.end();
		shows(false);
	}

	/** Called after the world is gone. */
	public static void left() {
		if (now != null && now.replay != null && !on) forget();
	}

	private static void forget() {
		Session session = now;
		now = null;
		points = null;
		if (session == null) return;
		if (session.replay != null) {
			session.replay.leave();
			session.replay.left();
			tell(null);
		}
		session.work.close();
		session.ended();
	}

	/** The core wants to know what is open: nobody deletes it then, and a hidden game that has it open is quicker. */
	private static void tell(@Nullable UUID recording) {
		if (Worker.isActive()) Core.client().send(new ToCore.GameState(recording == null ? Facts.Place.MENU : Facts.Place.REPLAY, recording, null, 0, null));
		else Core.play().opened(recording, null);
	}

	/** The first world of the recording is there, so the screen that says so can go. */
	static void hasWorld() {
		Minecraft game = Minecraft.getInstance();
		if (game.gui.screen() instanceof ReplayMenus.Opening) game.gui.setScreen(null);
	}

	/** Settings of the game that a replay needs to be different. They are put back afterwards and never saved. For the one that a user can change meanwhile see {@link #making}. */
	static void shows(boolean on) {
		if (Replays.on == on) return;
		Minecraft game = Minecraft.getInstance();
		// The world of the user is still there. The chat that waits is of that world, and goes into the log as if the player had left.
		if (on) game.gui.chatListener().flushQueue();
		Replays.on = on;
		if (on) {
			Atlases.forget();
			cameraType = game.options.getCameraType();
			game.options.setCameraType(CameraType.FIRST_PERSON);
			game.getMusicManager().stopPlaying();
		} else {
			if (cameraType != null) game.options.setCameraType(cameraType);
			cameraType = null;
			KeyMapping.releaseAll();
		}
	}

	/** While the settings are saved, they are the user's own. */
	public static void whileSaving(Runnable save) {
		Double own = fade;
		if (own == null) {
			save.run();
			return;
		}
		var setting = Minecraft.getInstance().options.chunkSectionFadeInTime();
		setting.set(own);
		try {
			save.run();
		} finally {
			setting.set(0.0);
		}
	}

	/** Something a hidden game does with an open recording instead of showing it. */
	interface Task {
		/** Goes on for a while. True when nothing is left to do. */
		boolean work();

		/** Answers and lets go. Fine if it is over already. */
		void end();
	}

	// ---- recordings of other mods

	private static void bringIn(Incoming<ToGame.ImportBegin> asked) {
		if (!ReplayMixins.areIn()) {
			asked.fail(fault(new Unplayable(Unplayable.Why.OTHER_MOD)));
			return;
		}
		afterFrame(() -> {
			Minecraft game = Minecraft.getInstance();
			if (now != null) end(new ReplayMenus.Opening());
			else game.gui.setScreen(new ReplayMenus.Opening());
			if (points != null) points.end();
			Import made = new Import(asked, Worker.work());
			Session session = new Session(asked.message().recordingId(), null);
			now = session;
			session.replay = new Replay(game, made.facts(), made);
			made.plays(session.replay);
			points = made;
		});
	}

	// ---- restart points

	private static void makePoints(Incoming<ToGame.MakeRestartPoints> asked) {
		Worker.Work work = Worker.work();
		open(asked.message().recordingId(), null).whenComplete((replay, failure) -> {
			if (failure != null) {
				work.close();
				asked.fail(fault(failure));
				return;
			}
			if (points != null) points.end();
			points = new Points(asked, replay, work);
		});
	}

	// ---- what the game asks

	/** Whether the world on the screen is that of a recording. */
	public static boolean isOn() {
		return on;
	}

	/** Only while {@link #isOn}. */
	public static Replay shown() {
		Session session = now;
		if (session == null || session.replay == null) throw new IllegalStateException("no recording is open");
		return session.replay;
	}

	/** In every frame, when its camera is known. */
	public static void searchLand() {
		if (on && now != null && now.replay != null) now.replay.searchLand();
	}

	/** Before every frame. */
	public static void frame() {
		Session session = now;
		if (session == null || session.replay == null) return;
		long time = System.nanoTime();
		double seconds = (time - frameAt) / 1e9;
		frameAt = time;
		Replay replay = session.replay;
		Task making = points;
		if (making != null) {
			if (making.work()) points = null;
			return;
		}
		replay.frame(seconds);
		Throwable broken = replay.broken();
		if (broken != null) {
			LOG.error("The recording {} broke", session.id, Unsaid.of(broken));
			fail(session, broken);
		} else if (!session.opened.isDone() && replay.isShown()) {
			session.opened.complete(replay);
			session.work.close();
		}
	}

	/** After every frame. */
	public static void frameEnded() {
		// One that is added meanwhile has its turn, too: it is not in the middle of a frame.
		while (!LATER.isEmpty()) LATER.removeFirst().run();
		if (on) shown().frameEnded();
	}

	public static float partial() {
		return shown().partial();
	}

	public static float passed() {
		return shown().passed();
	}

	/** The time for what the game moves by the clock on the wall. */
	public static long millis(long real) {
		return on ? shown().millis() : real;
	}

	public static void beforeTick(Entity entity) {
		if (on || now != null && now.replay != null) shown().stage().beforeTick(entity);
	}

	/** Whether the game may be loading packs of a recording now. */
	public static boolean loadsPacks() {
		return now != null && now.replay != null && now.replay.loadsPacks();
	}

	/** True if this sound must not be played. */
	public static boolean keepsQuiet(SoundInstance sound) {
		return now != null && now.replay != null && now.replay.keepsQuiet(sound);
	}

	/** True if this sound must not wait for the next tick of the game's sounds. */
	public static boolean keepsLater(TickableSoundInstance sound) {
		return now != null && now.replay != null && now.replay.keepsLater(sound);
	}
}
