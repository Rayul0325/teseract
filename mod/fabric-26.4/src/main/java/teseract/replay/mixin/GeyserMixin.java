package teseract.replay.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.particle.GeyserEruptionParticle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import teseract.replay.Limits;

/** In every tick it makes a particle for each block of water above it, however many it is told there are. */
@Mixin(GeyserEruptionParticle.class)
abstract class GeyserMixin {
	@ModifyExpressionValue(method = "<init>", at = @At(value = "INVOKE", target = "Lnet/minecraft/core/particles/GeyserParticleOptions;waterBlocks()I"))
	private int teseract$notTooMany(int blocks) {
		return Limits.geyser(blocks);
	}
}
