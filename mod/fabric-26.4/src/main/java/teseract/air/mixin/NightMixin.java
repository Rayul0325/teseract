package teseract.air.mixin;

import net.minecraft.client.renderer.LightmapRenderStateExtractor;
import net.minecraft.client.renderer.state.LightmapRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.air.Air;

/** How well one sees in the dark. 0 also takes away what a potion gave to the recorded player. */
@Mixin(LightmapRenderStateExtractor.class)
abstract class NightMixin {
	@Inject(method = "extract", at = @At("TAIL"))
	private void teseract$ofTheScene(LightmapRenderState state, float partial, CallbackInfo info) {
		Double wanted = Air.nightVision();
		if (wanted != null) state.nightVisionEffectIntensity = wanted.floatValue();
	}
}
