package teseract.replay.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.client.renderer.Lightmap;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.util.ARGB;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.replay.Replays;

/** Through somebody's eyes, the hands on the screen and what covers the view are those of that player. */
@Mixin(LevelExtractor.class)
abstract class LevelExtractorMixin {
	@WrapOperation(method = "extractPlayerState", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/extract/LevelExtractor;extractEntity(Lnet/minecraft/world/entity/Entity;F)Lnet/minecraft/client/renderer/entity/state/EntityRenderState;"))
	private EntityRenderState teseract$arms(LevelExtractor self, Entity player, float partial, Operation<EntityRenderState> original) {
		RemotePlayer worn = Replays.isOn() ? Replays.shown().viewer().worn() : null;
		return original.call(self, worn == null ? player : worn, partial);
	}

	@Inject(method = "extractPlayerState", at = @At("TAIL"))
	private void teseract$cover(Camera camera, DeltaTracker time, float partial, PlayerRenderState state, CallbackInfo info) {
		RemotePlayer worn = Replays.isOn() ? Replays.shown().viewer().worn() : null;
		if (worn == null) return;
		state.isOnFire = worn.isOnFire();
		state.isUnderWater = state.isEyeInWater = camera.getFogType() == FogType.WATER;
		if (!state.isEyeInWater) {
			state.waterOverlay = null;
			return;
		}
		float light = Lightmap.getBrightness(worn.level().dimensionType(), worn.level().getMaxLocalRawBrightness(BlockPos.containing(worn.getEyePosition())));
		state.waterOverlay = new PlayerRenderState.WaterOverlay(ARGB.colorFromFloat(0.1F, light, light, light), -worn.getYRot() / 64, worn.getXRot() / 64);
	}
}
