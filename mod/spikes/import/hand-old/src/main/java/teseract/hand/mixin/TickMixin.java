package teseract.hand.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.hand.Hand;

@Mixin(Minecraft.class)
abstract class TickMixin {
	@Inject(method = "runTick", at = @At("TAIL"))
	private void hand$drawn(CallbackInfo info) {
		Hand.drawn((Minecraft) (Object) this);
	}
}
