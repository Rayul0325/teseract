package teseract.replay.mixin;

import net.minecraft.world.level.levelgen.RandomSupport;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.replay.Chance;

@Mixin(RandomSupport.class)
abstract class RandomSupportMixin {
	@Inject(method = "generateUniqueSeed", at = @At("HEAD"), cancellable = true)
	private static void teseract$chance(CallbackInfoReturnable<Long> info) {
		if (Chance.isHeld()) info.setReturnValue(Chance.next());
	}
}
