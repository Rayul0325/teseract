package teseract.air.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.biome.Biome;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import teseract.air.Air;

@Mixin(ClientLevel.class)
abstract class RainMixin {
	/** What falls out of the sky at a place that is loaded. */
	@ModifyExpressionValue(method = "getPrecipitationAt", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/biome/Biome;getPrecipitationAt(Lnet/minecraft/core/BlockPos;I)Lnet/minecraft/world/level/biome/Biome$Precipitation;"))
	private Biome.Precipitation teseract$falls(Biome.Precipitation real) {
		return Air.falls(real);
	}

	@WrapMethod(method = "tickWeatherEffects")
	private void teseract$asSeen(Operation<Void> original) {
		Air.splash(original::call);
	}
}
