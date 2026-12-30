package teseract.hand.mixin;

import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.frontend.FrontendGpuSurface;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.hand.Shown;

@Mixin(FrontendGpuSurface.class)
abstract class ShownMixin {
	@Inject(method = "blitFromTexture", at = @At("HEAD"))
	private void hand$shown(CommandEncoder encoder, GpuTextureView picture, CallbackInfo info) {
		Shown.passes(picture);
	}
}
