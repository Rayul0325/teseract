package teseract.camera.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.camera.Shots;

/** The clock of shader packs, if Iris is there. It goes by the clock on the wall; in a scene waves and leaves stand still when the recording does. */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.uniforms.SystemTimeUniforms$Timer", remap = false)
abstract class IrisTimerMixin {
	/** Packs know that it begins anew after an hour. */
	@Inject(method = "getFrameTimeCounter", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
	private void teseract$ofTheRecording(CallbackInfoReturnable<Float> info) {
		if (Shots.isOn()) info.setReturnValue((float) (Shots.worldSeconds() % 3600));
	}

	@Inject(method = "getLastFrameTime", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
	private void teseract$passed(CallbackInfoReturnable<Float> info) {
		if (Shots.isOn()) info.setReturnValue((float) Shots.pace().seconds());
	}
}
