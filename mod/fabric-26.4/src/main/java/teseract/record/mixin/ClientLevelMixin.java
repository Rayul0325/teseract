package teseract.record.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.record.Capture;

/** Cracks, block effects, blocks changed ahead of the server, and sounds that the server leaves to the player's own game. */
@Mixin(ClientLevel.class)
abstract class ClientLevelMixin {
	@WrapMethod(method = "levelEvent")
	private void teseract$event(@Nullable Entity source, int type, BlockPos pos, int data, Operation<Void> original) {
		Capture.eventBegins(source, type, pos, data);
		try {
			original.call(source, type, pos, data);
		} finally {
			Capture.eventEnds();
		}
	}

	@Inject(method = "destroyBlockProgress", at = @At("HEAD"))
	private void teseract$cracks(int id, BlockPos pos, int progress, CallbackInfo info) {
		Capture.cracks(id, pos, progress);
	}

	@Inject(method = "setBlock", at = @At("RETURN"))
	private void teseract$predicted(BlockPos pos, BlockState state, int flags, int limit, CallbackInfoReturnable<Boolean> info) {
		if (info.getReturnValue()) Capture.predicted(pos, state);
	}

	/** The server's answer to what the player's game did ahead of it. */
	@WrapMethod(method = "syncBlockState")
	private void teseract$corrected(BlockPos pos, BlockState state, Vec3 player, Operation<Void> original) {
		ClientLevel level = (ClientLevel) (Object) this;
		BlockState before = level.getBlockState(pos);
		original.call(pos, state, player);
		BlockState now = level.getBlockState(pos);
		if (now != before) Capture.corrected(pos, now);
	}

	/** "Everybody but this one" means that this one's game plays it itself. */
	@WrapMethod(method = "playSeededSound(Lnet/minecraft/world/entity/Entity;DDDLnet/minecraft/core/Holder;Lnet/minecraft/sounds/SoundSource;FFJ)V")
	private void teseract$own(@Nullable Entity except, double x, double y, double z, Holder<SoundEvent> sound, SoundSource source, float volume, float pitch, long seed, Operation<Void> original) {
		boolean own = except != null && except == Minecraft.getInstance().player;
		if (own) Capture.ownBegins();
		try {
			original.call(except, x, y, z, sound, source, volume, pitch, seed);
		} finally {
			if (own) Capture.ownEnds();
		}
	}

	@WrapMethod(method = "playSeededSound(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/core/Holder;Lnet/minecraft/sounds/SoundSource;FFJ)V")
	private void teseract$own(@Nullable Entity except, Entity at, Holder<SoundEvent> sound, SoundSource source, float volume, float pitch, long seed, Operation<Void> original) {
		boolean own = except != null && except == Minecraft.getInstance().player;
		if (own) Capture.ownBegins();
		try {
			original.call(except, at, sound, source, volume, pitch, seed);
		} finally {
			if (own) Capture.ownEnds();
		}
	}
}
