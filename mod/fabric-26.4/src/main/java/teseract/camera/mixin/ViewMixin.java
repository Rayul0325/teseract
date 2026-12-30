package teseract.camera.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.extract.LevelExtractor;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import teseract.camera.Shots;

/** The game chooses anew which land lies within the picture. Alone, because playing goes on without it: another mod may have taken this place, as with {@link teseract.replay.mixin.SearchMixin}. */
@Mixin(LevelExtractor.class)
abstract class ViewMixin {
	@Shadow
	@Final
	private Minecraft minecraft;

	@ModifyExpressionValue(method = "extract", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/SectionOcclusionGraph;consumeFrustumUpdate()Z"))
	private boolean teseract$looksAgain(boolean needed, @Local(argsOnly = true) Camera camera) {
		return Shots.seesAnew(camera, Shots.aspect((float) minecraft.getWindow().getWidth() / minecraft.getWindow().getHeight())) || needed;
	}
}
