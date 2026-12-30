package teseract.hide.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import teseract.hide.Hide;
import teseract.replay.Replays;

/** The dust below running feet, the smoke of who burns, the bubbles of who has drunk something: all of it comes up while that one ticks. The same for blocks. */
@Mixin(ClientLevel.class)
abstract class LevelMixin {
	@WrapMethod(method = "tickNonPassenger")
	private void teseract$by(Entity who, Operation<Void> original) {
		if (Replays.isOn()) Hide.by(who, () -> original.call(who));
		else original.call(who);
	}

	@WrapMethod(method = "tickPassenger")
	private void teseract$byRider(Entity vehicle, Entity who, Operation<Void> original) {
		if (Replays.isOn()) Hide.by(who, () -> original.call(vehicle, who));
		else original.call(vehicle, who);
	}

	/** The flame of a torch, and bubbles in water. */
	@WrapOperation(method = "doAnimateTick", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/block/Block;animateTick(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;)V"))
	private void teseract$byBlock(Block block, BlockState state, Level level, BlockPos at, RandomSource chance, Operation<Void> original) {
		if (Replays.isOn()) Hide.by(state, () -> original.call(block, state, level, at, chance));
		else original.call(block, state, level, at, chance);
	}

	@WrapOperation(method = "doAnimateTick", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/material/FluidState;animateTick(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;)V"))
	private void teseract$byFluid(FluidState fluid, Level level, BlockPos at, RandomSource chance, Operation<Void> original) {
		if (Replays.isOn()) Hide.by(fluid.createLegacyBlock(), () -> original.call(fluid, level, at, chance));
		else original.call(fluid, level, at, chance);
	}

	@WrapMethod(method = "addDestroyBlockEffect")
	private void teseract$byBroken(BlockPos at, BlockState state, Operation<Void> original) {
		if (Replays.isOn()) Hide.by(state, () -> original.call(at, state));
		else original.call(at, state);
	}
}
