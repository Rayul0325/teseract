package teseract.camera.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.camera.Shots;
import teseract.replay.Replays;

@Mixin(LevelExtractor.class)
abstract class LevelExtractorMixin {
	@WrapOperation(method = "extractVisibleEntities", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/extract/LevelExtractor;isEntityVisible(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/culling/Frustum;DDDFJ)Z"))
	private boolean teseract$notFromInside(LevelExtractor self, Entity entity, Frustum frustum, double x, double y, double z, float partial, long fade, Operation<Boolean> original) {
		return original.call(self, entity, frustum, x, y, z, partial, fade) && !Shots.isInHead(entity);
	}

	/** No portals. For nausea see {@link SoberMixin}. */
	@Inject(method = "extractPlayerState", at = @At("TAIL"))
	private void teseract$sober(Camera camera, DeltaTracker time, float partial, PlayerRenderState state, CallbackInfo info) {
		if (Replays.isOn()) state.portalEffectIntensity = 0;
	}
}
