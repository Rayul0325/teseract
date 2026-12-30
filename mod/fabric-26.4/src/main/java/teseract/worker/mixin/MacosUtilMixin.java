package teseract.worker.mixin;

import com.mojang.blaze3d.platform.MacosUtil;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.worker.Worker;

/** Without a window there is no menu bar either, and the game would crash looking for it. */
@Mixin(MacosUtil.class)
abstract class MacosUtilMixin {
	@Inject(method = "disableCloseWindowMenuItem", at = @At("HEAD"), cancellable = true)
	private static void teseract$noMenu(CallbackInfo info) {
		if (Worker.isActive()) info.cancel();
	}
}
