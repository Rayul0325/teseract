package teseract.test.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.test.Boom;

/** See {@link Boom#chunk}. */
@Mixin(targets = "teseract.record.ChunkCopy", remap = false)
abstract class ChunkCopyMixin {
	@Inject(method = "write(ILnet/minecraft/core/RegistryAccess;)[B", at = @At("HEAD"))
	private void teseractTest$boom(CallbackInfoReturnable<Object> info) {
		Boom.at(Boom.chunk);
	}
}
