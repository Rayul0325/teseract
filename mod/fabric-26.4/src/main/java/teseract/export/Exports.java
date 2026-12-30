package teseract.export;

import com.mojang.logging.LogUtils;
import com.mojang.renderpearl.api.device.GpuDeviceLossException;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundSource;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import teseract.core.Core;
import teseract.core.Corner;
import teseract.link.CoreClient;
import teseract.link.Facts;
import teseract.link.GameFault;
import teseract.link.Incoming;
import teseract.link.ToCore;
import teseract.link.ToGame;
import teseract.replay.Chance;
import teseract.replay.Loading;
import teseract.replay.Replay;
import teseract.replay.ReplayMenus;
import teseract.replay.Replays;
import teseract.worker.Worker;

/**
 * Takes the orders of the core for videos, in a hidden game and in the user's game. There is one at a time: the core calls off the old one before it gives another. Everything runs on the game's
 * thread; {@link Drawing} does the work.
 */
public final class Exports {
	private Exports() {}

	private static final Logger LOG = LogUtils.getLogger();
	/** For the core, which has words for them. */
	static final String CLOSED = "recording_closed", NO_ROOM = "no_room", NO_CARD = "graphics_lost", OTHER_MOD = "other_mod", NO_MEMORY = "no_memory", NO_LAND = "no_land";

	/** An order from its arrival until everything is given back. */
	private static final class Session {
		final Incoming<ToGame.ExportBegin> asked;
		final Facts.ExportOrder order;
		/** Only in the user's game. */
		final @Nullable ExportScreen screen;
		boolean opened, over;
		/** The user is asked whether to leave the world, and has not answered; and has said no. */
		boolean asks, declined;
		Runnable withdraw = () -> {};
		@Nullable Drawing drawing;

		Session(Incoming<ToGame.ExportBegin> asked, @Nullable ExportScreen screen) {
			this.asked = asked;
			order = asked.message().order();
			this.screen = screen;
		}
	}

	private static Gate gate = (_, _, then) -> {
		then.yes();
		return () -> {};
	};

	/** There is one: the editor's. */
	public static void gate(Gate one) {
		gate = one;
	}

	private static @Nullable Session now;
	private static @Nullable UUID lastJob;
	private static long lastGeneration, frames;
	/** A replay on its way back to where it was before the video. Until then it is silent. */
	private static @Nullable Replay returning;

	/** Called once, in every game. */
	public static void begin() {
		CoreClient core = Core.client();
		core.onRequest(ToGame.ExportBegin.class, Exports::begin);
		core.on(ToGame.ExportCancel.class, cancel -> cancel(cancel.jobId()));
		core.on(ToGame.ExportPause.class, pause -> {
			if (isAbout(pause.jobId()) && now.drawing != null) now.drawing.pause();
		});
		core.on(ToGame.ExportResume.class, resume -> {
			if (!isAbout(resume.jobId()) || now.drawing == null) return;
			now.drawing.resume();
			say(now.order, Facts.ExportGameState.RUNNING, now.drawing.done(), null, now.drawing.without());
		});
		if (!Worker.isActive()) {
			ExportScreen.begin();
			core.addListener(new CoreClient.Listener() {
				@Override
				public void disconnected() {
					// Nobody waits for this order any more, so nobody should give up a world or a recording for it. One that is being drawn notices by itself.
					if (now != null && now.drawing == null) stop(now, Drawing.End.LOST, null);
				}
			});
		}
		ClientLifecycleEvents.CLIENT_STOPPING.register(_ -> {
			if (now != null) stop(now, Drawing.End.LOST, null);
		});
	}

	private static boolean isAbout(UUID job) {
		return now != null && now.order.jobId().equals(job);
	}

	// ---- orders

	private static void begin(Incoming<ToGame.ExportBegin> asked) {
		Facts.ExportOrder order = asked.message().order();
		// It would have been called off first. If not, the newer one counts.
		if (now != null) stop(now, Drawing.End.CANCELLED, null);
		lastJob = order.jobId();
		lastGeneration = order.ring().generation();
		Session session = new Session(asked, Worker.isActive() ? null : new ExportScreen(order.jobId()));
		now = session;
		// Also for one that is refused at once.
		if (session.screen != null) session.screen.before(current());
		if (order.framesTotal() < 1 || order.firstFrame() < 0 || order.firstFrame() >= order.framesTotal() || order.framesTotal() >= Integer.MAX_VALUE || order.sound() != null && order.sound().channels() != 2) {
			refuse(session, new GameFault("invalid_argument", "frame " + order.firstFrame() + " of " + order.framesTotal() + ", sound " + order.sound()));
			return;
		}
		if (!ExportMixins.areIn()) {
			refuse(session, GameFault.exportFailed(OTHER_MOD));
			return;
		}
		if (session.screen == null) {
			open(session, null);
			return;
		}
		session.asks = true;
		boolean[] answered = {false};
		Runnable waits = gate.ask(order.jobId(), order.recordingId(), new Gate.Answer() {
			@Override
			public void yes() {
				answered[0] = true;
				if (!session.over) leaveWorld(session);
			}

			@Override
			public void later() {
				answered[0] = true;
				session.withdraw = () -> {};
				session.asks = false;
				session.declined = true;
			}

			@Override
			public void over() {
				if (!session.over) refuse(session, GameFault.CLIENT_BUSY);
			}
		});
		if (!answered[0]) session.withdraw = waits;
	}

	/** Where the user is, to come back to it after the video. Null for the game itself, or the title screen where there is none. A screen that only waits for something is no such place. */
	private static @Nullable Screen current() {
		Minecraft game = Minecraft.getInstance();
		if (game.level != null && !Replays.isOn()) return null;
		Screen screen = game.gui.screen();
		if (screen instanceof ExportScreen old) screen = old.before();
		return screen instanceof Loading ? null : screen;
	}

	/** The question can have been there for long, so only now it is known where the user is. */
	private static void leaveWorld(Session session) {
		Screen back = current();
		session.screen.before(back);
		boolean[] answered = {false};
		Runnable waits = ReplayMenus.ask(back, yes -> {
			answered[0] = true;
			if (session.over) return;
			session.withdraw = () -> {};
			session.asks = false;
			session.declined = !yes;
			if (yes) open(session, back);
			else refuse(session, GameFault.CLIENT_BUSY);
		});
		if (!answered[0]) session.withdraw = waits;
	}

	/** Whether a video is being made here or waits for its beginning. */
	public static boolean isWanted() {
		return now != null;
	}

	private static void open(Session session, @Nullable Screen back) {
		now = session;
		session.opened = Replays.current() == null || !Replays.current().info().id().equals(session.order.recordingId());
		Replays.open(session.order.recordingId(), back).whenComplete((replay, failure) -> {
			if (session.over) return;
			if (failure != null) {
				refuse(session, GameFault.isMemory(failure) ? GameFault.exportFailed(NO_MEMORY) : Replays.fault(failure));
				return;
			}
			try {
				session.drawing = new Drawing(session.order, replay, (_, end, why) -> ended(session, end, why));
			} catch (IOException e) {
				refuse(session, GameFault.exportFailed("the picture file cannot be used: " + e.getMessage()));
				return;
			} catch (Throwable e) {
				// Nobody would hear of it otherwise: whoever completes this future does not look.
				LOG.error("A video of {}x{} cannot be drawn", session.order.ring().width(), session.order.ring().height(), e);
				refuse(session, GameFault.exportFailed(Drawing.NoRoom.isIn(e) ? NO_ROOM : e.toString()));
				return;
			}
			if (session.screen != null) Minecraft.getInstance().gui.setScreen(session.screen);
			session.asked.reply(null);
		});
	}

	private static void refuse(Session session, GameFault fault) {
		LOG.warn("No video: {} {}", fault.error(), fault.detail());
		session.asked.fail(fault);
		stop(session, Drawing.End.FAILED, null);
	}

	/** Whatever it is doing, it ends now, and everything is given back. */
	private static void stop(Session session, Drawing.End end, @Nullable GameFault why) {
		if (session.over) return;
		if (session.drawing != null) session.drawing.end(end, why);
		else ended(session, end, why);
	}

	/** The core wants to hear it in any case, also if there is nothing to stop. */
	private static void cancel(UUID job) {
		if (isAbout(job)) {
			stop(now, Drawing.End.CANCELLED, null);
			return;
		}
		Core.client().send(new ToCore.ExportState(job, job.equals(lastJob) ? lastGeneration : 0, Facts.ExportGameState.CANCELLED, 0, null, null));
	}

	private static void ended(Session session, Drawing.End end, @Nullable GameFault why) {
		session.over = true;
		if (now == session) now = null;
		// Whoever opened the recording closes it. A hidden game keeps it after a video that is done: the next order is often about the same one.
		boolean closes = session.opened && (session.screen != null || end != Drawing.End.DONE);
		Replay open = Replays.current();
		if (closes && (open == null || open.info().id().equals(session.order.recordingId()))) Replays.close();
		session.withdraw.run();
		if (session.screen != null && session.asks) Corner.note(Component.translatable(end == Drawing.End.LOST ? "teseract.export.lost" : "teseract.export.called_off"));
		else if (session.screen != null && !session.declined) session.screen.ended(end);
		if (session.drawing == null && end == Drawing.End.FAILED) return;
		long next = session.drawing == null ? session.order.firstFrame() : session.drawing.done();
		switch (end) {
			case DONE -> say(session.order, Facts.ExportGameState.DONE, next, null, session.drawing == null ? List.of() : session.drawing.without());
			case CANCELLED, LEFT -> say(session.order, Facts.ExportGameState.CANCELLED, next, null, List.of());
			case FAILED -> say(session.order, Facts.ExportGameState.FAILED, next, why, List.of());
			case LOST -> {}
		}
	}

	/** {@code without} is what this game cannot show of the scene. */
	static void say(Facts.ExportOrder order, Facts.ExportGameState state, long next, @Nullable GameFault error, List<String> without) {
		Core.client().send(new ToCore.ExportState(order.jobId(), order.ring().generation(), state, next, error, without.isEmpty() ? null : without));
	}

	/** The core does not answer, and the user goes. What the core has it keeps, and the video can go on later. */
	static void leave() {
		if (now != null) stop(now, Drawing.End.LEFT, null);
	}

	/** What is drawn now, or null. */
	static @Nullable Drawing drawing() {
		return now == null ? null : now.drawing;
	}

	/** This replay goes back to its own moment, and nobody wants to hear the way. */
	static void comesBack(Replay replay) {
		replay.silent(true);
		returning = replay;
	}

	// ---- for the mixins

	/** The game draws a frame. False if nothing is to be drawn this time. */
	public static void draw(Runnable frame) {
		frames++;
		Drawing drawing = drawing();
		if (drawing == null) frame.run();
		else if (!drawing.isIdle()) {
			drawing.begins();
			Canvas.draw(frame);
			drawing.ended();
		}
	}

	/** Whether the frame is really drawn. If not, the game only looks for what is on it. */
	public static boolean renders() {
		return !Canvas.isOn() || now == null || now.drawing == null || now.drawing.renders();
	}

	/** The replay has brought the world to its moment, and the camera is in its place. */
	public static void moved() {
		Drawing drawing = drawing();
		if (drawing != null) drawing.moved();
	}

	/** After every round of the game. */
	public static void roundEnded() {
		Drawing drawing = drawing();
		if (drawing != null) drawing.work();
		if (returning == null) return;
		if (Replays.current() == returning && !returning.isShown()) return;
		returning.silent(false);
		returning = null;
	}

	/** The number of the game's frame. */
	public static long frame() {
		return frames;
	}

	/**
	 * The game breaks down with this. After the first time without memory it goes on, so everything is given back all the same. The core hears why before the game is gone, so that whoever ordered the video gets an answer, and can go on with it in the next game.
	 */
	public static void breaks(Throwable why) {
		Session session = now;
		if (session == null || session.over) return;
		session.over = true;
		now = null;
		String detail = Drawing.NoRoom.isIn(why) ? NO_ROOM : String.valueOf(why);
		for (Throwable one = why; one != null; one = one.getCause()) {
			// It says that the device is lost, or, if the card does not even say that, waits for it for six seconds.
			if (one instanceof OutOfMemoryError) detail = NO_MEMORY;
			if (one instanceof GpuDeviceLossException || String.valueOf(one.getMessage()).contains("timeout reached when waiting for VK semaphore")) detail = NO_CARD;
		}
		LOG.error("The game breaks down in the middle of a video: {}", detail);
		if (session.drawing == null) session.asked.fail(GameFault.exportFailed(detail));
		else {
			session.drawing.breaks(!detail.equals(NO_CARD));
			say(session.order, Facts.ExportGameState.FAILED, session.drawing.done(), GameFault.exportFailed(detail), List.of());
		}
	}

	/** Pictures are drawn as fast as it goes. */
	public static boolean isBusy() {
		return drawing() != null;
	}

	public static void soundsTick() {
		if (Chance.isHeld()) Hearing.ticked();
	}

	public static void soundStops(SoundInstance sound) {
		if (Chance.isHeld()) Hearing.stopped(sound);
	}

	public static void soundStops(@Nullable Identifier name, @Nullable SoundSource source) {
		if (Chance.isHeld()) Hearing.stopped(name, source);
	}
}
