package teseract.replay.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.util.RandomSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import teseract.replay.Chance;

/** Smoke of torches and the like: the same for the same tick. */
@Mixin(ClientLevel.class)
abstract class ClientLevelMixin {
	@WrapOperation(method = "animateTick", at = @At(value = "INVOKE", target = "Lnet/minecraft/util/RandomSource;createThreadLocalInstance()Lnet/minecraft/util/RandomSource;"))
	private RandomSource teseract$chance(Operation<RandomSource> original) {
		return Chance.isHeld() ? RandomSource.create(Chance.next()) : original.call();
	}
}
