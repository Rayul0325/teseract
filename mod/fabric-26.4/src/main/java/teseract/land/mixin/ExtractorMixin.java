package teseract.land.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.extract.TransientBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.land.Land;

/** Blocks that the game draws beside the land. */
@Mixin(LevelExtractor.class)
abstract class ExtractorMixin {
	/** The cracks of a block that somebody breaks, and the lines around one that somebody points at. */
	@ModifyExpressionValue(method = {"extractBlockDestroyAnimation", "extractBlockOutline"}, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/ClientLevel;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"))
	private BlockState teseract$notThere(BlockState state) {
		return Land.hides(state) ? Blocks.AIR.defaultBlockState() : state;
	}

	/** A block is drawn like this until the land around it is built. */
	@Inject(method = "queueTransientBlock", at = @At("HEAD"), cancellable = true)
	private void teseract$notNow(TransientBlock one, CallbackInfo info) {
		if (Land.hides(one.state())) info.cancel();
	}

	/** Eyes that are inside of a block. */
	@ModifyReturnValue(method = "getViewBlockingState", at = @At("RETURN"))
	private static @Nullable BlockState teseract$notBefore(@Nullable BlockState state) {
		return state != null && Land.hides(state) ? null : state;
	}

	/** Eyes that are in water. */
	@ModifyExpressionValue(method = "extractPlayerState", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;isEyeInFluid(Lnet/minecraft/tags/TagKey;)Z"))
	private boolean teseract$dry(boolean in) {
		return in && !Land.hides(Blocks.WATER.defaultBlockState());
	}
}
