package teseract.test.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.test.Slow;

/** See {@link Slow#unhooked}. */
@Mixin(targets = "teseract.replay.Replays", remap = false)
abstract class UnhookedMixin {
	@Inject(method = "searchLand", at = @At("HEAD"), cancellable = true)
	private static void teseractTest$notCalled(CallbackInfo info) {
		if (Slow.unhooked) info.cancel();
	}
}
