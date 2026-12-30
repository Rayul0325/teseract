package teseract.land.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.land.Land;

/** Sodium and Iris come here, too. */
@Mixin(BlockEntityRenderDispatcher.class)
abstract class BlockEntityMixin {
	@Inject(method = "tryExtractRenderState", at = @At("HEAD"), cancellable = true)
	private void teseract$hidden(CallbackInfoReturnable<BlockEntityRenderState> info, @Local(argsOnly = true) BlockEntity one) {
		if (Land.hides(one)) info.setReturnValue(null);
	}
}
