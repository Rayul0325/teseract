package teseract.air.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import teseract.air.Air;

/** Sodium leaves out land that is wholly in the fog, because one could not tell it from the sky behind it. One can if the sky has another color. */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager", remap = false)
abstract class SodiumFarMixin {
	@ModifyExpressionValue(method = "getEffectiveRenderDistance", at = @At(value = "INVOKE", target = "Lnet/caffeinemc/mods/sodium/client/util/FogParameters;cullDistance()F"), remap = false, require = 0)
	private float teseract$allLand(float ends) {
		return Air.standsOut() ? Float.MAX_VALUE : ends;
	}
}
