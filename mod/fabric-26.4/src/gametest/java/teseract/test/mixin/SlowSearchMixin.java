package teseract.test.mixin;

import net.minecraft.client.renderer.SectionOcclusionGraph;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.test.Slow;

/** The search for land, on its own thread. See {@link Slow}. */
@Mixin(SectionOcclusionGraph.class)
abstract class SlowSearchMixin {
	@Inject(method = "lambda$scheduleFullUpdate$0", at = @At("HEAD"))
	private void teseractTest$slow(CallbackInfo info) {
		Slow.searching();
	}
}
