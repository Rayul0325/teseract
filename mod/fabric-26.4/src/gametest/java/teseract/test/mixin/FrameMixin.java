package teseract.test.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.test.FrameWatch;
import teseract.test.RecordBench;

/** After every frame, and after the mod had its turn. */
@Mixin(value = Minecraft.class, priority = 3000)
abstract class FrameMixin {
	@Inject(method = "runTick", at = @At("TAIL"))
	private void teseract$frame(CallbackInfo info) {
		RecordBench.drawn();
		FrameWatch.drawn();
	}
}
