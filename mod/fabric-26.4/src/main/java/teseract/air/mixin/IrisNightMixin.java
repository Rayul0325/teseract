package teseract.air.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import teseract.air.Air;

/** What {@link NightMixin} is for the game: Iris tells shader packs how well one sees in the dark. */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.uniforms.CommonUniforms", remap = false)
abstract class IrisNightMixin {
	@ModifyReturnValue(method = "getNightVision", at = @At("RETURN"), remap = false, require = 0)
	private static float teseract$ofTheScene(float real) {
		Double wanted = Air.nightVision();
		return wanted == null ? real : wanted.floatValue();
	}
}
