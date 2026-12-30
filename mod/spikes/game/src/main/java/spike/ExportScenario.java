package spike;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.blaze3d.systems.RenderSystem;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.StandardOpenOption;
import net.minecraft.client.Minecraft;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.system.MemoryUtil;

/** Questions 3 and 5 in the real game: draw a recording frame by frame on its own clock, take its sound, and hand the frames to a shared file. */
final class ExportScenario implements Spike.Scenario {
	private static final int FPS = 60, FRAMES = Integer.getInteger("spike.frames", 300);
	private static final long SLOW_MS = Long.getLong("spike.slow", 0);
	private static final boolean READ = Boolean.parseBoolean(System.getProperty("spike.read", "true"));
	private Replay replay;
	private int phase, ready, stopIn = -1, frames, delivered;
	private long began, copyNs;
	private MappedByteBuffer shared;

	@Override
	public void tickStart(Minecraft mc) {
		if (replay == null && Spike.atMenu(mc)) {
			try {
				mc.gui.hud.toggle();
				replay = new Replay(Spike.OUT.resolve("recording.bin"));
				replay.begin(mc);
				shared = FileChannel.open(Spike.OUT.resolve("frames.shm"), StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE)
						.map(FileChannel.MapMode.READ_WRITE, 0, (long) Spike.W * Spike.H * 4 * 3);
			} catch (Exception e) {
				Spike.LOG.error("SPIKE export failed", e);
				mc.stop();
			}
			return;
		}
		if (phase == 1 && replay.tick < replay.ticks) replay.feed();
	}

	@Override
	public void tickEnd(Minecraft mc) {
		if (phase == 1 && replay.tick < replay.ticks) replay.tick++;
	}

	@Override
	public void frameEnd(Minecraft mc) {
		if (replay == null || mc.level == null) return;
		if (stopIn > 0 && --stopIn == 0) mc.stop();
		if (phase == 0) {
			ready = Spike.terrainReady(mc) ? ready + 1 : 0;
			if (ready < 60) return;
			replay.begin(mc);
			mc.setCameraEntity(replay.recorded(mc));
			mc.getSoundManager().stop();
			Clock.start(FPS);
			phase = 1;
			began = System.nanoTime();
			return;
		}
		if (phase != 1) return;
		int f = frames++;
		// Marks: the same click in the middle, far left and far right of the listener.
		if (Sound.LOOPBACK) {
			if (f == 60 || f == 121 || f == 200) {
				var cam = mc.gameRenderer.mainCamera();
				Vec3 side = new Vec3(cam.leftVector()).scale(f == 60 ? 0 : f == 121 ? 6 : -6);
				Vec3 at = cam.position().add(side);
				mc.getSoundManager().play(new net.minecraft.client.resources.sounds.SimpleSoundInstance(SoundEvents.NOTE_BLOCK_HAT.value(), SoundSource.RECORDS, 1, 1,
						net.minecraft.util.RandomSource.create(1), at.x, at.y, at.z));
			}
			Sound.frame(mc, FPS);
		}
		if (READ) read(mc, f);
		if (SLOW_MS > 0) try {
			Thread.sleep(SLOW_MS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		if (frames == FRAMES) {
			phase = 2;
			double s = (System.nanoTime() - began) / 1e9;
			Spike.LOG.info("SPIKE export {} frames {}x{} in {} s = {} fps, {} delivered, copy {} ms each", FRAMES, Spike.W, Spike.H, Spike.f(s), Spike.f(FRAMES / s), delivered, Spike.f(copyNs / 1e6 / Math.max(1, delivered)));
			if (Sound.LOOPBACK) try {
				Sound.save(Spike.OUT.resolve("sound.wav"));
				Spike.LOG.info("SPIKE sound {} samples = {} s, {} ms of work per frame", Sound.samples, Spike.f(Sound.samples / (double) Sound.RATE), Spike.f(Sound.renderNs / 1e6 / FRAMES));
			} catch (Exception e) {
				Spike.LOG.error("SPIKE sound save failed", e);
			}
			Spike.shot(mc, "export-last");
			stopIn = 30;
		}
	}

	/** Copies the finished picture off the graphics card without waiting for it, then into the shared file. */
	private void read(Minecraft mc, int f) {
		var texture = mc.gameRenderer.mainRenderTarget().getColorTexture();
		long size = (long) Spike.W * Spike.H * 4;
		GpuBuffer buffer = RenderSystem.getDevice().createBuffer(() -> "frame", GpuBuffer.USAGE_MAP_READ | GpuBuffer.USAGE_COPY_DST, size);
		RenderSystem.getDevice().createCommandEncoder().copyTextureToBuffer(texture, buffer, 0, 0);
		RenderSystem.queueFencedTask(() -> {
			long t = System.nanoTime();
			try (GpuBufferSlice.MappedView view = buffer.map(true, false)) {
				MemoryUtil.memCopy(MemoryUtil.memAddress(view.data()), MemoryUtil.memAddress(shared, 0) + (f % 3) * size, size);
			}
			buffer.close();
			copyNs += System.nanoTime() - t;
			delivered++;
		});
	}
}
