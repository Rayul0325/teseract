package teseract.air.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.fog.FogRenderer;
import net.minecraft.world.entity.LivingEntity;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.air.Air;

@Mixin(FogRenderer.class)
abstract class FogMixin {
	/** After the last thing that the game writes down and before it gives the fog away: there Sodium and Iris read it. */
	@Inject(method = "setupFog", at = @At(value = "FIELD", target = "Lnet/minecraft/client/renderer/fog/FogData;shouldCreateBossFog:Z", opcode = Opcodes.PUTFIELD, shift = At.Shift.AFTER))
	private void teseract$ofTheScene(Camera camera, int distance, DeltaTracker time, float darkening, ClientLevel level, boolean boss, CallbackInfoReturnable<FogData> info, @Local FogData fog) {
		Air.fog(camera, fog);
	}

	/** Who sees in the dark sees the fog brighter, too. */
	@ModifyExpressionValue(method = "computeFogColor", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;hasEffect(Lnet/minecraft/core/Holder;)Z", ordinal = 0))
	private boolean teseract$seesInTheDark(boolean usual) {
		Double wanted = Air.nightVision();
		return wanted == null ? usual : wanted > 0;
	}

	@WrapOperation(method = "computeFogColor", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;nightVisionScale(Lnet/minecraft/world/entity/LivingEntity;F)F"))
	private float teseract$howWell(LivingEntity entity, float partial, Operation<Float> original) {
		Double wanted = Air.nightVision();
		return wanted == null ? original.call(entity, partial) : wanted.floatValue();
	}
}
