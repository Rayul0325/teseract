package teseract.test.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.record.Recording;
import teseract.test.Boom;

/** See {@link Boom#before}. */
@Mixin(value = Recording.class, remap = false)
abstract class RecordingMixin {
	@Inject(method = {"saysAnew", "leftWorld"}, at = @At("HEAD"))
	private static void teseractTest$before(CallbackInfo info) {
		Boom.away(Boom.before);
	}

	@Inject(method = {"saysAnew", "leftWorld"}, at = @At("RETURN"))
	private static void teseractTest$after(CallbackInfo info) {
		Boom.away(Boom.after);
	}
}
