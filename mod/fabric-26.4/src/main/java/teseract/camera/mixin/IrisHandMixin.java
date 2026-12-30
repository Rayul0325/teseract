package teseract.camera.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.replay.Replays;

/** With a shader pack, Iris draws the hands in the game's place. */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.pathways.HandRenderer", remap = false)
abstract class IrisHandMixin {
	@Inject(method = "canRender", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
	private void teseract$onlyIfWanted(CallbackInfoReturnable<Boolean> info) {
		if (Replays.isOn() && !Replays.shown().viewer().showsHand()) info.setReturnValue(false);
	}
}
