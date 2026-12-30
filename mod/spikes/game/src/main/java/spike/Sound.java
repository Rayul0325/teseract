package spike;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import org.lwjgl.openal.SOFTLoopback;
import org.lwjgl.system.MemoryUtil;
import spike.mixin.SoundEngineAccess;
import spike.mixin.SoundManagerAccess;

/** Question 3: the game's sound, one frame's worth at a time. */
public final class Sound {
	public static final boolean LOOPBACK = Boolean.getBoolean("spike.loopback");
	public static final boolean LIMITER = Boolean.getBoolean("spike.limiter");
	public static final int RATE = 48000;
	public static volatile long device;
	/** Set while fast-forwarding: sounds of skipped time must not start. */
	public static boolean muted;

	private static final ShortBuffer PIECE = MemoryUtil.memAllocShort(RATE / 10 * 2);
	private static short[] all = new short[RATE * 2 * 10];
	static int samples;
	static long renderNs;

	private Sound() {}

	/** Runs on the sound thread after everything this frame queued there, so a sound started in this frame starts at this frame's first sample. */
	static void frame(Minecraft mc, int fps) {
		int n = (int) ((Clock.frame) * RATE / fps - (Clock.frame - 1) * RATE / fps);
		var executor = ((SoundEngineAccess) ((SoundManagerAccess) mc.getSoundManager()).spike$engine()).spike$executor();
		long t = System.nanoTime();
		CompletableFuture.runAsync(() -> SOFTLoopback.alcRenderSamplesSOFT(device, PIECE, n), executor).join();
		renderNs += System.nanoTime() - t;
		if (samples * 2 + n * 2 > all.length) all = java.util.Arrays.copyOf(all, all.length * 2);
		PIECE.get(0, all, samples * 2, n * 2);
		samples += n;
	}

	static void save(Path file) throws IOException {
		int bytes = samples * 4;
		ByteBuffer b = ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN);
		b.put("RIFF".getBytes()).putInt(36 + bytes).put("WAVEfmt ".getBytes()).putInt(16).putShort((short) 1).putShort((short) 2).putInt(RATE).putInt(RATE * 4)
				.putShort((short) 4).putShort((short) 16).put("data".getBytes()).putInt(bytes);
		for (int i = 0; i < samples * 2; i++) b.putShort(all[i]);
		b.flip();
		try (FileChannel c = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
			c.write(b);
		}
	}
}
