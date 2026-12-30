package teseract.preview;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.logging.LogUtils;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.stream.IntStream;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import teseract.camera.ShaderPacks;
import teseract.camera.Shots;
import teseract.core.Core;
import teseract.link.Cameras;
import teseract.link.GameFault;
import teseract.link.Incoming;
import teseract.link.ToCore;
import teseract.link.ToGame;
import teseract.replay.Replay;
import teseract.replay.Replays;
import teseract.replay.Shows;
import teseract.worker.HiddenWindow;
import teseract.worker.Worker;

/**
 * Draws the pictures of a {@code preview_request}, one request after the other. Only in a hidden game: the user's game never hears of them. The moments are drawn in the order of the
 * recording, whatever order they came in, so that the world never goes back.
 */
public final class Previews {
	private Previews() {}

	private static final Logger LOG = LogUtils.getLogger();
	/** The core takes a game that says nothing for two minutes for one that hangs, and ends it. The words of the game are better. */
	private static final long LONGEST_NANOS = 100_000_000_000L;
	private static final int REST_WIDTH = 640, REST_HEIGHT = 360;
	/** At least so many frames of a moment, because a block that came into view may be built one frame later. */
	private static final int LEAST = 3;
	/** Shader packs work with halves and quarters of the picture, and Iris breaks down where nothing is left of it. Smaller pictures are drawn with this side and made smaller. */
	private static final int LEAST_SIDE = 16;
	/** So many pictures may wait to be packed. A large one takes 64 MB. */
	private static final int UNPACKED = 3;
	/** So many bytes may wait for the core before the next picture is sent. At 64 MB the link ends. */
	private static final long UNSENT = 8L << 20;

	private static final Queue<Order> waiting = new ArrayDeque<>();
	private static @Nullable Order now;

	/** Called once, in every game. */
	public static void begin() {
		if (!Worker.isActive()) {
			Thumbnails.begin();
			return;
		}
		Core.client().onRequest(ToGame.PreviewRequest.class, asked -> {
			waiting.add(new Order(asked));
			next();
		});
		ClientTickEvents.END_CLIENT_TICK.register(_ -> {
			if (now != null) now.look();
		});
	}

	/** The game breaks down with this in the middle of a picture. */
	public static void breaks(Throwable why) {
		if (now != null) now.fail(Replays.fault(why));
	}

	private static void next() {
		if (now != null) return;
		now = waiting.poll();
		if (now != null) now.start();
		else if (HiddenWindow.width() != REST_WIDTH || HiddenWindow.height() != REST_HEIGHT) HiddenWindow.resize(REST_WIDTH, REST_HEIGHT);
	}

	private static final class Order implements Replay.Driver {
		private final Incoming<ToGame.PreviewRequest> asked;
		private final ToGame.PreviewRequest want;
		private final Worker.Work work = Worker.work();
		private final Packing packing = new Packing();
		/** Since its turn has come. */
		private long since, lastNews;
		private Cameras cameras = new Cameras(new byte[0], null, null, null, null);
		/** Numbers of the pictures in the order in which they are drawn. */
		private List<Integer> order = List.of();
		private int at, frames, sent;
		private @Nullable Replay replay;
		private boolean over;

		Order(Incoming<ToGame.PreviewRequest> asked) {
			this.asked = asked;
			want = asked.message();
		}

		void start() {
			since = lastNews = System.nanoTime();
			try {
				cameras = new Cameras(asked.body(), null, want.eyes(), want.look(), want.falls());
				if (cameras.count() != want.count() || want.count() == 0) throw new IllegalArgumentException(cameras.count() + " cameras for " + want.count() + " pictures");
				if (want.width() < 1 || want.height() < 1) throw new IllegalArgumentException("pictures of " + want.width() + "x" + want.height());
			} catch (IllegalArgumentException e) {
				fail(new GameFault("invalid_argument", e.getMessage()));
				return;
			}
			order = IntStream.range(0, want.count()).boxed().sorted(Comparator.comparingDouble(index -> cameras.get(index).worldTick())).toList();
			if (asked.isCancelled()) {
				look();
				return;
			}
			Replays.open(want.recordingId(), null).whenComplete((opened, failure) -> {
				if (over) return;
				if (failure != null) {
					fail(Replays.fault(failure));
					return;
				}
				lastNews = System.nanoTime();
				replay = opened;
				int width = Math.max(want.width(), LEAST_SIDE), height = Math.max(want.height(), LEAST_SIDE);
				if (HiddenWindow.width() != width || HiddenWindow.height() != height) HiddenWindow.resize(width, height);
				opened.viewer().show(Shows.of(want));
				opened.drive(this);
			});
		}

		/** Also while no frame is asked for: whether it still makes sense to go on. */
		void look() {
			if (asked.isCancelled()) fail(GameFault.internal("nobody wants the pictures any more"));
			else if (replay != null && at < order.size() && Replays.current() != replay) fail(Replays.closed(replay));
			else if (System.nanoTime() - lastNews > LONGEST_NANOS) {
				String what = replay == null ? "the recording was not open" : at < order.size() ? "the moment at tick " + cameras.get(order.get(at)).worldTick() + " was not drawn" : "a picture did not arrive";
				fail(GameFault.internal(what + " after " + LONGEST_NANOS / 1_000_000_000 + " seconds"));
			}
		}

		@Override
		public void frame(Replay replay, double seconds) {
			if (at < order.size()) Shots.take(replay, cameras.get(order.get(at)), Shots.Pace.still(frames), Math.min(want.width(), want.height()) < LEAST_SIDE ? (double) want.width() / want.height() : 0, true);
		}

		@Override
		public boolean isExact() {
			return true;
		}

		@Override
		public void drawn(Replay replay) {
			// What did not come for so long does not come for the next frame either, and each would wait anew.
			if (at >= order.size() || ++frames < Math.max(LEAST, ShaderPacks.settle()) && replay.isWhole() || at - sent >= UNPACKED) return;
			int index = order.get(at);
			Boolean incomplete = replay.isWhole() ? null : true;
			long from = replay.landFrom((double) want.width() / want.height());
			ToCore.PreviewPicture picture = new ToCore.PreviewPicture(want.id(), index, incomplete, from < 0 ? null : from);
			Screenshot.takeScreenshot(Minecraft.getInstance().gameRenderer.mainRenderTarget(), image -> packing.add(image, one -> pack(picture, one)));
			lastNews = System.nanoTime();
			frames = 0;
			if (++at == order.size()) leave();
		}

		/** Not on the game's thread, which draws the next moment meanwhile. */
		private void pack(ToCore.PreviewPicture picture, NativeImage image) {
			try {
				byte[] png = Png.of(want.width(), want.height(), Png.shrink(image.getPixels(), image.getWidth(), image.getHeight(), want.width(), want.height()));
				while (asked.waiting() > UNSENT && !packing.isOver()) Thread.sleep(2);
				if (packing.isOver()) return;
				asked.send(picture, png);
				Minecraft.getInstance().execute(this::packed);
			} catch (RuntimeException | OutOfMemoryError | InterruptedException e) {
				LOG.error("A preview picture was lost", e);
				Minecraft.getInstance().execute(() -> fail(Replays.fault(e)));
			}
		}

		private void packed() {
			lastNews = System.nanoTime();
			if (over || ++sent < order.size()) return;
			LOG.info("Drew {} preview pictures of {}x{} in {} ms", sent, want.width(), want.height(), (lastNews - since) / 1_000_000);
			List<String> without = Shots.without(cameras.get(0).look(), Shows.of(want));
			asked.reply(without.isEmpty() ? null : Map.of("without", without));
			end();
		}

		private void fail(GameFault fault) {
			if (over) return;
			LOG.warn("No preview pictures: {} {}", fault.error(), fault.detail());
			asked.fail(fault);
			end();
		}

		private void end() {
			over = true;
			leave();
			packing.stop();
			work.close();
			now = null;
			next();
		}

		/** The recording stays open where it is: the next pictures are often of the same one. */
		private void leave() {
			Replay left = replay;
			if (left == null || Replays.current() != left || !left.isDrivenBy(this)) return;
			left.playback().pause();
			left.playback().go(left.time());
			left.drive(null);
		}
	}
}
