package teseract.test.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.test.Slow;

/** The same for Sodium, if it is there. */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.async.CullTask", remap = false)
abstract class SlowSodiumMixin {
	@Inject(method = "runTask()Lnet/caffeinemc/mods/sodium/client/render/chunk/async/CullResult;", at = @At("HEAD"), remap = false)
	private void teseractTest$slow(CallbackInfoReturnable<Object> info) {
		Slow.searching();
	}
}
