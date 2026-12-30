package teseract.replay.mixin;

import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.extract.LevelExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.replay.Replays;

/** The camera of this picture is known, and what lies within it is chosen next. Alone, because playing goes on without it: see {@link OcclusionMixin}. */
@Mixin(LevelExtractor.class)
abstract class SearchMixin {
	@Inject(method = "extract", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/SectionOcclusionGraph;consumeFrustumUpdate()Z"))
	private void teseract$searches(DeltaTracker time, Camera camera, float partial, CallbackInfo info) {
		Replays.searchLand();
	}
}
