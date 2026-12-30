package teseract.export;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.lwjgl.openal.AL;
import org.lwjgl.openal.AL10;
import org.lwjgl.openal.AL11;
import org.lwjgl.openal.ALC;
import org.lwjgl.openal.ALC10;
import org.lwjgl.openal.SOFTDirectChannels;
import org.lwjgl.openal.SOFTHRTF;
import org.lwjgl.openal.SOFTLoopback;
import org.lwjgl.openal.SOFTOutputLimiter;
import org.lwjgl.system.MemoryUtil;

/** The sound library of the game, set up as the game does it but playing into memory and never to the speakers, against what a video sounds like. */
class SoundLikeTheGameTest {
	private static final int RATE = 48_000, LENGTH = 9600;
	private static long device, context;
	private static int tone;
	private static FloatBuffer out;

	@BeforeAll
	static void begin() {
		device = SOFTLoopback.alcLoopbackOpenDeviceSOFT((ByteBuffer) null);
		var can = ALC.createCapabilities(device);
		context = ALC10.alcCreateContext(device, new int[] {SOFTLoopback.ALC_FORMAT_CHANNELS_SOFT, SOFTLoopback.ALC_STEREO_SOFT, SOFTLoopback.ALC_FORMAT_TYPE_SOFT, SOFTLoopback.ALC_FLOAT_SOFT, ALC10.ALC_FREQUENCY, RATE, SOFTHRTF.ALC_HRTF_SOFT, 0,
				SOFTOutputLimiter.ALC_OUTPUT_LIMITER_SOFT, 0, 0});
		ALC10.alcMakeContextCurrent(context);
		AL.createCapabilities(can);
		// As the game's listener and its sources.
		AL10.alEnable(512);
		ShortBuffer data = MemoryUtil.memAllocShort(RATE);
		for (int i = 0; i < RATE; i++) data.put(i, (short) Math.round(16_384 * Math.sin(2 * Math.PI * 440 * i / RATE)));
		tone = AL10.alGenBuffers();
		AL10.alBufferData(tone, AL10.AL_FORMAT_MONO16, data, RATE);
		MemoryUtil.memFree(data);
		out = MemoryUtil.memAllocFloat(LENGTH * 2);
	}

	@AfterAll
	static void end() {
		ALC10.alcMakeContextCurrent(0);
		ALC10.alcDestroyContext(context);
		ALC10.alcCloseDevice(device);
		MemoryUtil.memFree(out);
	}

	/** Loudness left and right, where 1 is that of the file. The listener looks to the north, where z gets smaller. */
	private static double[] game(double x, double y, double z, float volume, float reach) {
		int source = AL10.alGenSources();
		AL10.alSourcef(source, AL10.AL_GAIN, volume);
		AL10.alSourcei(source, AL10.AL_DISTANCE_MODEL, AL11.AL_LINEAR_DISTANCE);
		AL10.alSourcef(source, AL10.AL_MAX_DISTANCE, reach);
		AL10.alSourcef(source, AL10.AL_ROLLOFF_FACTOR, 1);
		AL10.alSourcef(source, AL10.AL_REFERENCE_DISTANCE, 0);
		AL10.alSourcei(source, SOFTDirectChannels.AL_DIRECT_CHANNELS_SOFT, 0);
		AL10.alSource3f(source, AL10.AL_POSITION, (float) x, (float) y, (float) z);
		AL10.alSourcei(source, AL10.AL_BUFFER, tone);
		AL10.alSourcePlay(source);
		SOFTLoopback.alcRenderSamplesSOFT(device, out, LENGTH);
		assertEquals(AL10.AL_NO_ERROR, AL10.alGetError());
		double left = 0, right = 0;
		for (int i = LENGTH / 2; i < LENGTH; i++) {
			left += out.get(2 * i) * out.get(2 * i);
			right += out.get(2 * i + 1) * out.get(2 * i + 1);
		}
		AL10.alSourceStop(source);
		AL10.alDeleteSources(source);
		SOFTLoopback.alcRenderSamplesSOFT(device, out, LENGTH);
		return new double[] {Math.sqrt(left / (LENGTH / 2.0) * 8), Math.sqrt(right / (LENGTH / 2.0) * 8)};
	}

	private static double[] video(double x, double y, double z, float volume, float reach) {
		short[] data = new short[RATE];
		for (int i = 0; i < RATE; i++) data[i] = (short) Math.round(16_384 * Math.sin(2 * Math.PI * 440 * i / RATE));
		Mixer mixer = new Mixer(RATE);
		Mixer.Ears ears = new Mixer.Ears(0, 0, 0, new double[] {1, 0, 0}, new double[] {0, 1, 0}, new double[] {0, 0, -1});
		mixer.begin(new Samples.Whole(1, RATE, data), new Mixer.Kind(reach, false, false, 0), new Mixer.State(volume, 1, x, y, z), 0, 0);
		float[] all = new float[LENGTH * 2];
		mixer.look(ears, 1);
		mixer.pass(ears, ears, 1, 1, false, 0, LENGTH, all);
		double left = 0, right = 0;
		for (int i = LENGTH / 2; i < LENGTH; i++) {
			left += all[2 * i] * all[2 * i];
			right += all[2 * i + 1] * all[2 * i + 1];
		}
		mixer.close();
		return new double[] {Math.sqrt(left / (LENGTH / 2.0) * 8), Math.sqrt(right / (LENGTH / 2.0) * 8)};
	}

	private static void same(double x, double y, double z, float volume, float reach) {
		double[] game = game(x, y, z, volume, reach), video = video(x, y, z, volume, reach);
		String where = x + ", " + y + ", " + z + " of " + reach + " at " + volume;
		assertEquals(game[0], video[0], 0.02, "left ear, " + where);
		assertEquals(game[1], video[1], 0.02, "right ear, " + where);
	}

	@Test
	void fromEveryDirection() {
		for (int turn = 0; turn < 360; turn += 10) for (int up = -80; up <= 80; up += 20) {
			double a = Math.toRadians(turn), b = Math.toRadians(up);
			same(6 * Math.sin(a) * Math.cos(b), 6 * Math.sin(b), -6 * Math.cos(a) * Math.cos(b), 1, 16);
		}
	}

	@Test
	void fromEveryDistance() {
		for (double far : new double[] {0, 0.01, 0.5, 1, 4, 8, 12, 15.9, 16, 20}) {
			same(far, 0, 0, 1, 16);
			same(0, 0, -far, 0.5F, 16);
			same(far * 0.6, 0, far * 0.8, 0.8F, 64);
		}
	}
}
