package teseract.export.mixin;

import com.mojang.blaze3d.platform.FramerateLimitTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.export.Exports;

/** A video goes as fast as it can, also while the user is away. */
@Mixin(FramerateLimitTracker.class)
abstract class FramerateLimitMixin {
	private static final int NONE = 260;

	@Inject(method = "getFramerateLimit", at = @At("HEAD"), cancellable = true)
	private void teseract$noLimit(CallbackInfoReturnable<Integer> info) {
		if (Exports.isBusy()) info.setReturnValue(NONE);
	}
}
