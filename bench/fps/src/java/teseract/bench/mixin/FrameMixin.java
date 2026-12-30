package teseract.bench.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.bench.FrameClock;

/** Tells the clock about every frame. */
@Mixin(Minecraft.class)
abstract class FrameMixin {
	@Inject(method = "runTick", at = @At("TAIL"))
	private void teseractBench$drawn(CallbackInfo info) {
		FrameClock.drawn((Minecraft) (Object) this);
	}
}
