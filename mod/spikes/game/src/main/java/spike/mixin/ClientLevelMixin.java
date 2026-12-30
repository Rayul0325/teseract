package spike.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.*;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import spike.Recorder;
import spike.Spike;

/** The player's own block cracks, block effects and predicted blocks. A server tells everyone else about these, not the player. */
@Mixin(ClientLevel.class)
abstract class ClientLevelMixin {
	private static boolean spike$own() {
		return Recorder.active != null && Spike.packetDepth == 0 && Minecraft.getInstance().isSameThread();
	}

	@Inject(method = "levelEvent", at = @At("HEAD"))
	private void spike$eventStart(@Nullable Entity source, int type, BlockPos pos, int data, CallbackInfo info) {
		if (spike$own() && Spike.ownDepth > 0) Recorder.active.own(new ClientboundLevelEventPacket(type, pos, data, false));
		Spike.eventDepth++;
	}

	@Inject(method = "levelEvent", at = @At("RETURN"))
	private void spike$eventEnd(@Nullable Entity source, int type, BlockPos pos, int data, CallbackInfo info) {
		Spike.eventDepth--;
	}

	@Inject(method = "destroyBlockProgress", at = @At("HEAD"))
	private void spike$cracks(int id, BlockPos pos, int progress, CallbackInfo info) {
		if (spike$own()) Recorder.active.own(new ClientboundBlockDestructionPacket(id, pos, progress));
	}

	@Inject(method = "setBlock", at = @At("RETURN"))
	private void spike$predicted(BlockPos pos, BlockState state, int flags, int limit, CallbackInfoReturnable<Boolean> info) {
		if (info.getReturnValue() && spike$own() && Spike.ownDepth > 0) Recorder.active.own(new ClientboundBlockUpdatePacket(pos.immutable(), state));
	}
}
