package teseract.test.mixin;

import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.test.Waits;

/** Asks the card itself whenever the game hears that something is done. */
@Mixin(VulkanCommandEncoder.class)
abstract class WaitMixin {
	@Shadow
	@Final
	private VulkanDevice device;
	@Shadow
	@Final
	private long submitSemaphore;

	@Inject(method = "awaitSubmitCompletion", at = @At("RETURN"))
	private void test$isIt(long order, long timeout, CallbackInfoReturnable<Boolean> info) {
		if (!info.getReturnValue()) return;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			var done = stack.callocLong(1);
			if (VK12.vkGetSemaphoreCounterValue(device.vkDevice(), submitSemaphore, done) == VK12.VK_SUCCESS) Waits.heard(order, done.get(0));
		}
	}
}
