package teseract.test.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.test.Boom;

/** See {@link Boom#world}. */
@Mixin(targets = "teseract.record.WorldCopy", remap = false)
abstract class WorldCopyMixin {
	@Inject(method = "of", at = @At("HEAD"))
	private static void teseractTest$boom(CallbackInfoReturnable<Object> info) {
		Boom.at(Boom.world);
	}

	/** See {@link Boom#heldWorld}. On the writer's thread. */
	@Inject(method = "write(Ljava/util/List;Ljava/util/List;)[B", at = @At("HEAD"))
	private void teseractTest$held(CallbackInfoReturnable<Object> info) {
		while (Boom.heldWorld) teseract.test.StandInCore.sleep(2);
	}
}
