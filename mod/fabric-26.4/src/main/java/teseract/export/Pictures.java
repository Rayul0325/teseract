package teseract.export;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.GpuFence;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuTexture;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import org.jspecify.annotations.Nullable;
import org.slf4j.LoggerFactory;
import teseract.link.CoreClient;
import teseract.link.Facts;
import teseract.link.PictureRing;
import teseract.link.ToCore;

/**
 * The way of the pictures from the graphics card to the core. The game draws the next one while the last ones are still on their way: copied by the graphics card into memory that this program can read, then
 * by a thread of its own into the shared file. If the core is slower, all places fill up, and the drawing waits.
 */
final class Pictures {
	private static final long MEMORY = 400L << 20;
	private static final int MOST = 6, LEAST = 3;

	/** A picture on its way. */
	private static final class Shot {
		final int frame;
		final GpuBuffer buffer;
		final GpuFence fence;
		final boolean incomplete;
		final long landFrom;
		byte @Nullable [] sound;
		GpuBufferSlice.@Nullable MappedView view;

		Shot(int frame, GpuBuffer buffer, GpuFence fence, boolean incomplete, long landFrom) {
			this.landFrom = landFrom;
			this.incomplete = incomplete;
			this.frame = frame;
			this.buffer = buffer;
			this.fence = fence;
		}
	}

	/** Tests look at the pictures before the core has them. */
	static volatile @Nullable Watch watch;

	interface Watch {
		void sees(int frame, java.nio.ByteBuffer pixels);
	}

	private final CoreClient core;
	private final PictureRing ring;
	private final Facts.ExportOrder order;
	private final boolean sounds;
	private final Queue<GpuBuffer> free = new ArrayDeque<>();
	private final List<GpuBuffer> buffers = new ArrayList<>();
	/** With the graphics card, or waiting for their sound. In their order. */
	private final Queue<Shot> drawn = new ArrayDeque<>();
	/** All that are on their way, wherever they are. */
	private final java.util.Set<Shot> all = new java.util.HashSet<>();
	private final BlockingQueue<Shot> toWrite = new LinkedBlockingQueue<>(), written = new LinkedBlockingQueue<>();
	private final Thread writer;
	private int withWriter;
	private volatile boolean over;
	private volatile @Nullable Throwable broken;
	/** Nanoseconds of the writer: waiting for a place in the file, and copying. */
	private volatile long waited, copied;

	/** The core's file for the pictures of this order, and memory for some of them. */
	Pictures(CoreClient core, PictureRing ring, Facts.ExportOrder order) {
		this.core = core;
		this.ring = ring;
		this.order = order;
		sounds = order.sound() != null;
		long size = ring.pictureBytes();
		GpuDevice device = RenderSystem.getDevice();
		int count = Math.clamp(MEMORY / size, LEAST, MOST);
		try {
			for (int i = 0; i < count; i++) {
				GpuBuffer one = device.createBuffer(() -> "Teseract video", GpuBuffer.USAGE_MAP_READ | GpuBuffer.USAGE_COPY_DST, size);
				buffers.add(one);
				free.add(one);
			}
		} catch (RuntimeException e) {
			buffers.forEach(GpuBuffer::close);
			throw e;
		}
		writer = Thread.ofPlatform().daemon().name("teseract-video").start(this::write);
	}

	/** There is a place for the next picture. */
	boolean hasPlace() {
		return !free.isEmpty();
	}

	/** Nothing is on its way any more. */
	boolean isEmpty() {
		return drawn.isEmpty() && withWriter == 0;
	}

	@Nullable Throwable broken() {
		return broken;
	}

	/** Takes the picture that was just drawn. {@code incomplete}: something is missing on it. {@code landFrom}: as {@link teseract.replay.Replay#landFrom} says it. */
	void take(int frame, RenderTarget from, boolean incomplete, long landFrom) {
		GpuTexture texture = java.util.Objects.requireNonNull(from.getColorTexture());
		if (texture.getWidth(0) != order.ring().width() || texture.getHeight(0) != order.ring().height()) throw new IllegalStateException("a picture of " + texture.getWidth(0) + "x" + texture.getHeight(0));
		GpuBuffer buffer = java.util.Objects.requireNonNull(free.poll());
		CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
		encoder.copyTextureToBuffer(texture, buffer, 0, 0);
		Shot shot = new Shot(frame, buffer, encoder.createFence(), incomplete, landFrom);
		all.add(shot);
		drawn.add(shot);
	}

	/** The sound that belongs to a picture. */
	void sound(int frame, byte[] sound) {
		for (Shot one : drawn) if (one.frame == frame) one.sound = sound;
	}

	/** Looks what has arrived. Gives how many pictures the core got since the last time. */
	int look() {
		for (Shot next; (next = drawn.peek()) != null && (!sounds || next.sound != null) && next.fence.awaitCompletion(0); ) {
			drawn.remove();
			next.fence.close();
			next.view = next.buffer.map(true, false);
			withWriter++;
			toWrite.add(next);
		}
		int count = 0;
		for (Shot one; (one = written.poll()) != null; count++) giveBack(one);
		return count;
	}

	/** Sleeps until the writer has done something, but not for long. */
	void await(long millis) {
		try {
			Shot one = written.poll(millis, java.util.concurrent.TimeUnit.MILLISECONDS);
			// For the next look.
			if (one != null) written.add(one);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	private void giveBack(Shot one) {
		java.util.Objects.requireNonNull(one.view).close();
		one.view = null;
		withWriter--;
		all.remove(one);
		free.add(one.buffer);
	}

	private void write() {
		try {
			while (!over) {
				Shot one = toWrite.take();
				try {
					write(one);
				} finally {
					written.add(one);
				}
			}
		} catch (InterruptedException e) {
			// The end.
		} catch (Throwable e) {
			LoggerFactory.getLogger("teseract").error("The pictures of a video cannot be written", e);
			broken = e;
		}
	}

	private void write(Shot one) throws InterruptedException {
		Watch watch = Pictures.watch;
		if (watch != null) watch.sees(one.frame, java.util.Objects.requireNonNull(one.view).data());
		long begun = System.nanoTime();
		int slot = -1;
		while (slot < 0 && !over && !ring.isLost()) slot = ring.take(200);
		long ready = System.nanoTime();
		waited += ready - begun;
		if (slot < 0 || over || !ring.write(slot, one.frame, java.util.Objects.requireNonNull(one.view).data())) return;
		copied += System.nanoTime() - ready;
		byte[] sound = one.sound;
		// Graphics cards have the lowest row first.
		core.send(new ToCore.ExportFrame(order.jobId(), order.ring().generation(), slot, one.frame, true, one.incomplete ? true : null, one.landFrom < 0 ? null : one.landFrom), sound == null ? new byte[0] : sound);
	}

	/** Milliseconds for each of so many pictures. */
	String times(int count) {
		return String.format(java.util.Locale.ROOT, "%.2f ms waiting for the core, %.2f ms copying", waited / 1e6 / Math.max(1, count), copied / 1e6 / Math.max(1, count));
	}

	/**
	 * Lets go of everything. If the video is done, the file stays open until the core has taken the last pictures out; otherwise it is closed when this returns.
	 *
	 * @param card false if the graphics card is lost. Then its memory is, too.
	 */
	void close(boolean done, boolean card) {
		over = true;
		if (!done) ring.close();
		writer.interrupt();
		try {
			writer.join(5_000);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		if (card) {
			for (Shot one : all) {
				Drawing.quietly(one.fence::close);
				GpuBufferSlice.MappedView view = one.view;
				if (view != null) Drawing.quietly(view::close);
			}
			buffers.forEach(one -> Drawing.quietly(one::close));
		}
		all.clear();
		drawn.clear();
		toWrite.clear();
		written.clear();
		if (done) Thread.ofPlatform().daemon().name("teseract-video-end").start(() -> {
			try {
				ring.awaitAllFree(10_000);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			ring.close();
		});
	}
}
