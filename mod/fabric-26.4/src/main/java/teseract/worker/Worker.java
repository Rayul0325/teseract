package teseract.worker;

import com.mojang.blaze3d.systems.RenderSystem;
import java.nio.file.Path;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.InactivityFpsLimit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.util.Util;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import teseract.core.Core;
import teseract.core.DataFolder;
import teseract.link.CoreClient;
import teseract.link.CoreError;
import teseract.link.Facts;
import teseract.link.GameFault;
import teseract.link.Handshake;
import teseract.link.ToCore;
import teseract.link.ToGame;

/**
 * A hidden game. The core starts it with {@code -Dteseract.worker=<client id>} and {@code -Dteseract.data=<data folder>}, in a
 * folder of its own below {@code workers/}. See section 11 of the protocol.
 *
 * <p>It rests while it has nothing to do. Whoever gives it something to do holds a {@link #work} until that is finished.
 */
public final class Worker {
	private Worker() {}

	private static final Logger LOG = LoggerFactory.getLogger("teseract");
	/** At rest, this long passes between two frames, unless something arrives. */
	private static final long REST_MILLIS = 500;
	private static final long QUIT_MILLIS = 15_000, ANSWER_MILLIS = 30_000;
	/** Together with the goodbye to the core less than the ten seconds after which the core uses force. */
	private static final long THREADS_MILLIS = 5_000;
	private static final int WRONG_FOLDER = 4, HUNG = 5, NO_CORE = 6, THREADS_HANG = 7;
	private static final @Nullable UUID ID = id();

	private static final Object lock = new Object();
	private static boolean woken;
	/** How many pieces of work are held. Only on the game's thread. */
	private static int work;
	private static volatile boolean quitting;
	private static Facts.WorkerState state = Facts.WorkerState.STARTING;
	private static @Nullable String graphics;

	private static @Nullable UUID id() {
		String set = System.getProperty("teseract.worker");
		return set == null ? null : UUID.fromString(set);
	}

	/** Whether this game is a hidden one. */
	public static boolean isActive() {
		return ID != null;
	}

	/** Something this game has to do. */
	public interface Work extends AutoCloseable {
		@Override
		void close();
	}

	/**
	 * Call it on the game's thread when something begins, and close the result there when it is over. Meanwhile the game draws as fast as it can and
	 * the core sees it as {@code busy}. In the user's game it changes nothing.
	 */
	public static Work work() {
		if (!isActive()) return () -> {};
		work++;
		report();
		return new Work() {
			private boolean over;

			@Override
			public void close() {
				if (over) return;
				over = true;
				work--;
				report();
			}
		};
	}

	/** Called when the mod starts, in a hidden game instead of everything the user's game does. */
	public static void begin() {
		Path own = DataFolder.find().resolve("workers"), here = FabricLoader.getInstance().getGameDir().toAbsolutePath().normalize();
		if (!here.startsWith(own)) {
			// Going on would change the settings and worlds of the user's own game.
			LOG.error("A hidden game must run below {}, not in {}", own, here);
			Runtime.getRuntime().halt(WRONG_FOLDER);
		}
		CoreClient core = Core.open(Facts.Role.WORKER, ID, null);
		core.addListener(new CoreClient.Listener() {
			@Override
			public void connected(Handshake.Welcome welcome, @Nullable CoreError outdated) {
				sayState();
			}

			/** The core that started this game is gone, and the next one will start its own. */
			@Override
			public void disconnected() {
				quit("the core is gone");
			}

			@Override
			public void gone() {
				quit("no core answers");
			}
		});
		core.on(ToGame.WorkerStop.class, _ -> quit("the core says so"));
		ClientLifecycleEvents.CLIENT_STOPPING.register(_ -> Core.quit());
		core.start();
		awaitCore(core);
	}

	/**
	 * Goes on only when the core has answered. The game has nothing on the graphics card yet, so until then the core may end it at once. From then on it can
	 * be asked to close, and it always is: a program that is ended while the card draws for it can take the whole computer along.
	 */
	private static void awaitCore(CoreClient core) {
		long until = System.nanoTime() + ANSWER_MILLIS * 1_000_000;
		while (!core.isConnected()) {
			if (System.nanoTime() > until) {
				LOG.error("No core answers, so the hidden game ends before it has begun");
				Runtime.getRuntime().halt(NO_CORE);
			}
			try {
				Thread.sleep(5);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return;
			}
		}
	}

	/** Ends the game. If it hangs, the program is ended the hard way, because nobody could see and close it. */
	public static void quit(String why) {
		if (quitting) return;
		quitting = true;
		LOG.info("The hidden game ends: {}", why);
		Thread.ofPlatform().daemon().name("teseract-end").start(() -> {
			try {
				Thread.sleep(QUIT_MILLIS);
			} catch (InterruptedException e) {
				return;
			}
			LOG.error("The hidden game did not end by itself");
			Runtime.getRuntime().halt(HUNG);
		});
		state = Facts.WorkerState.STOPPING;
		sayState();
		wake();
	}

	/** The game breaks down with this. After the first time without memory Minecraft goes on somehow, but a hidden game would only keep the next one from being started. */
	public static void breaks(Throwable why) {
		if (isActive() && GameFault.isMemory(why)) quit("its memory is full");
	}

	/** Something arrived: no more rest for now. Any thread. */
	public static void wake() {
		if (!isActive()) return;
		synchronized (lock) {
			woken = true;
			lock.notifyAll();
		}
	}

	private static void report() {
		if (quitting) return;
		Facts.WorkerState now = work > 0 ? Facts.WorkerState.BUSY : Facts.WorkerState.READY;
		if (now == state) return;
		state = now;
		sayState();
	}

	private static void sayState() {
		Core.client().send(new ToCore.WorkerState(state, graphics));
	}

	/** The settings came from the user's game. These few would be seen or heard, or slow this one down. */
	public static void prepare(Options options) {
		options.pauseOnLostFocus = false;
		options.onboardAccessibility = false;
		options.fullscreen().set(false);
		options.enableVsync().set(false);
		options.inactivityFpsLimit().set(InactivityFpsLimit.MINIMIZED);
	}

	/**
	 * Called right before Minecraft closes the graphics device. It would end its background threads only after that, and whenever resources are loaded, these build
	 * shaders on the device. That breaks the program, or the driver: while the game starts, and also at the end of a recording with resource packs of a server, because
	 * closing its world begins to load the usual ones again. So the threads end before: what they have not begun is left out, and what they are at is waited for.
	 */
	public static void beforeClose() {
		long began = System.nanoTime();
		ExecutorService threads = Util.backgroundExecutor().service();
		threads.shutdownNow();
		boolean over = false;
		try {
			over = threads.awaitTermination(THREADS_MILLIS, TimeUnit.MILLISECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		LOG.info("The hidden game waited {} ms for its background threads", (System.nanoTime() - began) / 1_000_000);
		if (over) return;
		// Closing the device now would be the very thing that this is here to prevent.
		LOG.error("They are still at work, so the program ends as it is");
		Runtime.getRuntime().halt(THREADS_HANG);
	}

	/** Called after every frame. */
	public static void afterFrame(Minecraft game) {
		if (quitting) {
			game.stop();
			return;
		}
		if (!game.isGameLoadFinished() || game.gui.overlay() != null) return;
		if (graphics == null) {
			graphics = RenderSystem.getDevice().getDeviceInfo().backendName().toLowerCase(Locale.ROOT);
			LOG.info("The hidden game is ready: {}, {}", graphics, HiddenWindow.isWindowless() ? "no window" : "a window that is never shown");
			report();
		}
		if (work > 0) return;
		synchronized (lock) {
			if (!woken) {
				try {
					lock.wait(REST_MILLIS);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
			}
			woken = false;
		}
	}

	/** Frames for each second: enough to load quickly, and no limit for work. The rest is {@link #afterFrame}. */
	public static int frameLimit() {
		return graphics == null ? 60 : 260;
	}
}
