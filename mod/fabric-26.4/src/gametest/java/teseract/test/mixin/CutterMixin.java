package teseract.test.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.test.Boom;

/** See {@link Boom#tick}. */
@Mixin(targets = "teseract.record.Cutter", remap = false)
abstract class CutterMixin {
	@Inject(method = "tick", at = @At("HEAD"))
	private void teseractTest$boom(CallbackInfoReturnable<Object> info) {
		Boom.at(Boom.tick);
		while (Boom.held) teseract.test.StandInCore.sleep(2);
		if (Boom.ticks > 0) teseract.test.StandInCore.sleep(Boom.ticks);
	}

	@Inject(method = "start", at = @At("HEAD"))
	private void teseractTest$slow(CallbackInfoReturnable<Object> info) {
		while (Boom.slow) teseract.test.StandInCore.sleep(20);
	}
}
