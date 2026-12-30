package teseract.camera.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.camera.Shots;

/** Shader packs make their noise from the number of the frame. */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.uniforms.SystemTimeUniforms$FrameCounter", remap = false)
abstract class IrisCounterMixin {
	@Inject(method = "getAsInt", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
	private void teseract$number(CallbackInfoReturnable<Integer> info) {
		// As Iris does it: a number that many others divide.
		if (Shots.isOn() && Shots.pace().number() >= 0) info.setReturnValue(Shots.pace().number() % 720720);
	}
}
