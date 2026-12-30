package teseract.core.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import net.minecraft.util.Util;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkSemaphoreWaitInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import teseract.core.CardWait;

/** Whether the graphics card is done: on a Mac the answer comes from {@link CardWait}. */
@Mixin(VulkanCommandEncoder.class)
abstract class CardWaitMixin {
	@WrapOperation(method = "awaitSubmitCompletion", at = @At(value = "INVOKE", target = "Lorg/lwjgl/vulkan/VK12;vkWaitSemaphores(Lorg/lwjgl/vulkan/VkDevice;Lorg/lwjgl/vulkan/VkSemaphoreWaitInfo;J)I"), require = 0)
	private int teseract$isItDone(VkDevice device, VkSemaphoreWaitInfo wanted, long nanos, Operation<Integer> original) {
		if (Util.getPlatform() != Util.OS.OSX) return original.call(device, wanted, nanos);
		return CardWait.await(device, wanted, nanos, left -> original.call(device, wanted, left));
	}
}
