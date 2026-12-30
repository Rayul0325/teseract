package teseract.test.mixin;

import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.test.Tables;

@Mixin(VulkanGpuTextureView.class)
abstract class PictureMadeMixin {
	@Shadow
	@Final
	private long vkImageView;

	@Inject(method = "<init>", at = @At("RETURN"))
	private void test$made(CallbackInfo info) {
		Tables.made(vkImageView);
	}

	@Inject(method = "destroy", at = @At("HEAD"))
	private void test$gone(CallbackInfo info) {
		Tables.isGone(vkImageView);
	}
}
