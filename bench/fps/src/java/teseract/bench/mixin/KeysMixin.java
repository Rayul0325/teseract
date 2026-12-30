package teseract.bench.mixin;

import com.mojang.blaze3d.platform.InputConstants;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.bench.Hand;

/** Who flies in the editor asks the real keyboard which keys are down. Those that our hand holds are down, too. */
@Mixin(InputConstants.class)
abstract class KeysMixin {
	@Inject(method = "isKeyDown", at = @At("HEAD"), cancellable = true)
	private static void teseractBench$held(int key, CallbackInfoReturnable<Boolean> info) {
		if (Hand.holds(key)) info.setReturnValue(true);
	}
}
