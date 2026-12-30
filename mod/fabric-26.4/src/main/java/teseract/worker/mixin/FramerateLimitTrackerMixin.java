package teseract.worker.mixin;

import com.mojang.blaze3d.platform.FramerateLimitTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.worker.Worker;

/** The game slows down when nobody touches it, which is always so here. */
@Mixin(FramerateLimitTracker.class)
abstract class FramerateLimitTrackerMixin {
	@Inject(method = "getFramerateLimit", at = @At("HEAD"), cancellable = true)
	private void teseract$ownPace(CallbackInfoReturnable<Integer> info) {
		if (Worker.isActive()) info.setReturnValue(Worker.frameLimit());
	}
}
