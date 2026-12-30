package teseract.worker.mixin;

import net.minecraft.client.sounds.SoundEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.worker.Worker;

/** The loopback device is in no list of speakers, so the game would think that its device vanished and open a real one. */
@Mixin(SoundEngine.class)
abstract class SoundEngineMixin {
	@Inject(method = "shouldChangeDevice", at = @At("HEAD"), cancellable = true)
	private void teseract$keepDevice(CallbackInfoReturnable<Boolean> info) {
		if (Worker.isActive()) info.setReturnValue(false);
	}
}
