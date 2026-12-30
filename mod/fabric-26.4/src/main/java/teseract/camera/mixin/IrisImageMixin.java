package teseract.camera.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.camera.IrisMemory;

/** Pictures that a shader pack has of its own. Iris makes these itself. */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.vulkan.VulkanImage", remap = false)
abstract class IrisImageMixin {
	@Shadow(remap = false)
	private long view;

	/** It goes when the graphics card is done with it. Iris does not ask for it any more from now on. */
	@Inject(method = "close", at = @At("HEAD"), remap = false, require = 0)
	private void teseract$gone(CallbackInfo info) {
		IrisMemory.gone(view);
	}
}
