package teseract.record.land.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.record.PointCopy;

/** Every way in which the blocks of a chunk change, just before it happens. A server in the same program comes by here too, on its own thread. */
@Mixin(LevelChunk.class)
abstract class LandMixin {
	@Inject(method = "setBlockState", at = @At("HEAD"))
	private void teseract$block(BlockPos pos, BlockState state, int flags, CallbackInfoReturnable<BlockState> info) {
		PointCopy.changing((LevelChunk) (Object) this);
	}

	@Inject(method = "replaceWithPacketData", at = @At("HEAD"))
	private void teseract$all(int x, int z, ClientboundLevelChunkPacketData data, CallbackInfo info) {
		PointCopy.changing((LevelChunk) (Object) this);
	}

	@Inject(method = "replaceBiomes", at = @At("HEAD"))
	private void teseract$biomes(FriendlyByteBuf data, CallbackInfo info) {
		PointCopy.changing((LevelChunk) (Object) this);
	}
}
