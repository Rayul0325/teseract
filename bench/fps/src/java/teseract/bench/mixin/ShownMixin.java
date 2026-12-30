package teseract.bench.mixin;

import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.frontend.FrontendGpuSurface;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.bench.Shown;

/** The last step before the screen: here a picture has everything that a person sees, also what other mods draw over the game. */
@Mixin(FrontendGpuSurface.class)
abstract class ShownMixin {
	@Inject(method = "blitFromTexture", at = @At("HEAD"))
	private void teseractBench$shown(CommandEncoder encoder, GpuTextureView picture, CallbackInfo info) {
		Shown.passes(picture);
	}
}
