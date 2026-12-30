package teseract.worker.mixin;

import net.minecraft.client.GameNarrator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.worker.Worker;

/** The narrator speaks through the system and not through the game's sound. */
@Mixin(GameNarrator.class)
abstract class GameNarratorMixin {
	@Inject(method = "narrateMessage", at = @At("HEAD"), cancellable = true)
	private void teseract$saysNothing(CallbackInfo info) {
		if (Worker.isActive()) info.cancel();
	}
}
