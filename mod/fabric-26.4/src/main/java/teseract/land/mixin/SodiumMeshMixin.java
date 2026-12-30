package teseract.land.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.land.Land;

/** What {@link CompilerMixin} is for the game. */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.compile.tasks.ChunkBuilderMeshingTask", remap = false)
abstract class SodiumMeshMixin {
	@ModifyExpressionValue(method = "execute", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/block/state/BlockState;getFluidState()Lnet/minecraft/world/level/material/FluidState;"), remap = false, require = 0)
	private FluidState teseract$dry(FluidState fluid) {
		return Land.fluid(fluid);
	}

	@Inject(method = "execute", at = @At("RETURN"), remap = false, require = 0)
	private void teseract$counts(CallbackInfoReturnable<Object> info) {
		Land.hasBuilt();
	}
}
