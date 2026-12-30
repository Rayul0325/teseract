package teseract.air.mixin;

import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.world.level.dimension.DimensionType;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.air.Air;

/** A sky of one color has no sun, no moon, no stars and no clouds. {@link SkyColorMixin} gives it its color. */
@Mixin(LevelExtractor.class)
abstract class SkyMixin {
	@Shadow
	@Final
	private LevelRenderState levelRenderState;

	@Inject(method = "extract", at = @At("TAIL"))
	private void teseract$empty(DeltaTracker time, Camera camera, float partial, CallbackInfo info) {
		if (Air.sky() == null) return;
		levelRenderState.skyRenderState.skybox = DimensionType.Skybox.NONE;
		levelRenderState.cloudColor = 0;
	}
}
