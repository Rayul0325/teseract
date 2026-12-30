package teseract.camera.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import teseract.replay.Replays;

/** What {@link FluidFogMixin} is for the game: Iris tells shader packs that a spectator is not in lava. */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.uniforms.CommonUniforms", remap = false)
abstract class IrisFluidMixin {
	@ModifyExpressionValue(method = "isEyeInWater", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;isSpectator()Z"), remap = false, require = 0)
	private static boolean teseract$asAnybody(boolean spectator) {
		return Replays.isOn() ? Replays.shown().viewer().seesAsSpectator() : spectator;
	}
}
