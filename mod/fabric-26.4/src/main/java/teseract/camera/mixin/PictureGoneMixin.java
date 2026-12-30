package teseract.camera.mixin;

import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.camera.IrisMemory;

/** The game gives a picture back, and the next one can get its handle. Without Iris nobody listens. */
@Mixin(VulkanGpuTextureView.class)
abstract class PictureGoneMixin {
	@Shadow
	@Final
	private long vkImageView;

	@Inject(method = "destroy", at = @At("HEAD"))
	private void teseract$gone(CallbackInfo info) {
		IrisMemory.gone(vkImageView);
	}
}
