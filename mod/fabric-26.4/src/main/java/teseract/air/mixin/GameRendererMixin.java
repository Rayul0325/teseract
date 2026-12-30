package teseract.air.mixin;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.GameRenderState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.air.Air;

/** With "improved fog" the game takes the color of the fog from the sky that it has drawn. A color of the scene is that color everywhere. Only this frame's copy of the setting changes. */
@Mixin(GameRenderer.class)
abstract class GameRendererMixin {
	@Shadow
	@Final
	private GameRenderState gameRenderState;

	@Inject(method = "extractCamera", at = @At("TAIL"))
	private void teseract$oneColor(DeltaTracker time, float partial, CallbackInfo info) {
		if (Air.hasOneFog()) gameRenderState.optionsRenderState.improvedFog = false;
	}
}
