package spike;

import net.minecraft.util.Util;

/** Time that moves by one frame per frame, however long the frame really took. */
public final class Clock {
	/** 0 = normal real time. */
	public static int fps;
	public static long frame;

	private Clock() {}

	static void start(int perSecond) {
		long base = Util.getNanos();
		frame = 0;
		fps = perSecond;
		Util.setTimeSource(() -> base + frame * 1_000_000_000L / fps);
	}
}
