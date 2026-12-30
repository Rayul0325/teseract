package teseract.land.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.land.Land;

@Mixin(SectionCompiler.class)
abstract class CompilerMixin {
	@ModifyExpressionValue(method = "compile", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/block/state/BlockState;getFluidState()Lnet/minecraft/world/level/material/FluidState;"))
	private FluidState teseract$dry(FluidState fluid) {
		return Land.fluid(fluid);
	}

	@Inject(method = "compile", at = @At("RETURN"))
	private void teseract$counts(CallbackInfoReturnable<Object> info) {
		Land.hasBuilt();
	}
}
