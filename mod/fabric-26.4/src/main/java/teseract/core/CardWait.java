package teseract.core;

import java.nio.LongBuffer;
import java.util.function.LongToIntFunction;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkSemaphoreWaitInfo;
import org.slf4j.LoggerFactory;

/**
 * Asks on a Mac whether the graphics card is done. MoltenVK (1.4.2) does not take a wait back whose time is over: when the card is done, it wakes whoever waits at the same address then, and that can be the next
 * question, about later work. The game, Sodium and the videos all ask with a wait of no time, again and again. The game then hears that something is done which is not, and writes into memory that the card still
 * reads. Once in many thousand pictures the land had the place of a later picture, or pieces of it were missing.
 *
 * <p>So short questions go to the counter of the card, which leaves nothing behind, and no long wait is believed without a look at it.
 */
public final class CardWait {
	private CardWait() {}

	/** Longer waits than this, in nanoseconds, do not run out unless the card is lost. */
	private static final long SHORT = 1_000_000;

	private static boolean told;

	/** As {@code vkWaitSemaphores}, which {@code wait} calls with the time that is left. */
	public static int await(VkDevice device, VkSemaphoreWaitInfo wanted, long nanos, LongToIntFunction wait) {
		LongBuffer semaphores = wanted.pSemaphores(), values = wanted.pValues();
		// The game always waits for one.
		if (semaphores == null || values == null || semaphores.remaining() != 1) return wait.applyAsInt(nanos);
		// Without a sign: less than zero is for ever.
		boolean brief = Long.compareUnsigned(nanos, SHORT) <= 0;
		long begun = System.nanoTime();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer done = stack.callocLong(1);
			while (true) {
				long left = nanos < 0 ? nanos : Math.max(0, nanos - (System.nanoTime() - begun));
				int waited = brief ? VK12.VK_SUCCESS : wait.applyAsInt(left);
				if (waited != VK12.VK_SUCCESS) return waited;
				int asked = VK12.vkGetSemaphoreCounterValue(device, semaphores.get(semaphores.position()), done);
				// The card is lost, for example. The game knows what to do then.
				if (asked != VK12.VK_SUCCESS) return asked;
				if (Long.compareUnsigned(done.get(0), values.get(values.position())) >= 0) return VK12.VK_SUCCESS;
				if (nanos >= 0 && System.nanoTime() - begun >= nanos) return VK12.VK_TIMEOUT;
				if (!brief && !told) {
					told = true;
					LoggerFactory.getLogger("teseract").warn("The graphics driver said too early that the card is done. The game waits on; without this, pictures could be wrong");
				}
				Thread.onSpinWait();
			}
		}
	}
}
