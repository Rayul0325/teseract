package teseract.export.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.export.Exports;

/**
 * If Sodium is there. While it builds all land at once, it goes through its work several times in a frame, and each time takes the next one of three buffers for what the graphics card will be told to draw. The third
 * time it waits for the frame that it is still making, and the game breaks down. That is so where the card cannot be told many things at once, as on every Mac. Nothing was written in between, so the first one is good for the whole frame.
 */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.gpu.device.context.VKIndirectContext", remap = false)
abstract class SodiumRotateMixin {
	@Unique
	private long teseract$frame = -1;

	@Inject(method = "rotate", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
	private void teseract$onceForAFrame(CallbackInfo info) {
		if (!Exports.isBusy()) return;
		if (teseract$frame == Exports.frame()) info.cancel();
		teseract$frame = Exports.frame();
	}
}
