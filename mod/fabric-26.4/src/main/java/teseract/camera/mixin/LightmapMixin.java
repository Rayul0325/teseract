package teseract.camera.mixin;

import net.minecraft.client.renderer.LightmapRenderStateExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.camera.Shots;

/** The game looks how bright everything is once a tick. */
@Mixin(LightmapRenderStateExtractor.class)
abstract class LightmapMixin {
	@Shadow
	private boolean needsUpdate;

	/** The last frame had the light of a scene. */
	@Unique
	private boolean teseract$was;

	@Inject(method = "extract", at = @At("HEAD"))
	private void teseract$forThisFrame(CallbackInfo info) {
		boolean on = Shots.isOn();
		// Also once when the scene is left, or its light would stay until the next tick, and a world that stands still has none.
		if (on || teseract$was) needsUpdate = true;
		teseract$was = on;
	}
}
