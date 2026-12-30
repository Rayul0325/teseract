package teseract.worker;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import org.lwjgl.openal.ALC10;
import org.lwjgl.openal.SOFTHRTF;
import org.lwjgl.openal.SOFTLoopback;
import org.lwjgl.openal.SOFTOutputLimiter;
import org.lwjgl.system.MemoryStack;

/**
 * The sound of a hidden game goes into OpenAL's loopback device instead of the speakers. The game plays as always, and samples
 * come out only when somebody asks for them with {@code alcRenderSamplesSOFT}.
 */
public final class SilentSound {
	private SilentSound() {}

	/** Stereo, as 32-bit floating point numbers: loud sounds together may go above 1 without breaking. */
	public static final int RATE = 48_000, CHANNELS = 2;
	private static volatile long device;

	/** The device to ask for samples, or 0 if the sound is not running. */
	public static long device() {
		return device;
	}

	public static long open() {
		return device = SOFTLoopback.alcLoopbackOpenDeviceSOFT((ByteBuffer) null);
	}

	/** The limiter would delay every sound by a millisecond. */
	public static IntBuffer attributes(MemoryStack stack) {
		return stack.ints(SOFTLoopback.ALC_FORMAT_CHANNELS_SOFT, SOFTLoopback.ALC_STEREO_SOFT, SOFTLoopback.ALC_FORMAT_TYPE_SOFT, SOFTLoopback.ALC_FLOAT_SOFT,
				ALC10.ALC_FREQUENCY, RATE, SOFTHRTF.ALC_HRTF_SOFT, 0, SOFTOutputLimiter.ALC_OUTPUT_LIMITER_SOFT, 0, 0);
	}
}
