package teseract.test.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.test.RecordBench;

/** See {@code RecordParts}. */
@Mixin(targets = "teseract.record.Recorder", remap = false)
abstract class NoCopyMixin {
	@Inject(method = "tickEnded", at = @At("HEAD"), cancellable = true)
	private void teseractTest$nothing(CallbackInfo info) {
		if (RecordBench.copiesNothing()) info.cancel();
	}
}
