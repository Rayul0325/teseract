package spike.mixin;

import com.mojang.blaze3d.platform.Window;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import spike.Spike;

/** The game already creates its window hidden and shows it later; hiding it means never showing it. */
@Mixin(Window.class)
abstract class WindowMixin {
	@Shadow private int framebufferWidth;
	@Shadow private int framebufferHeight;

	@Inject(method = "show", at = @At("HEAD"), cancellable = true)
	private void spike$neverShow(CallbackInfo info) {
		if (Spike.HIDDEN) info.cancel();
	}

	/** The picture size no longer follows the window. */
	@Inject(method = "refreshFramebufferSize", at = @At("TAIL"))
	private void spike$size(CallbackInfo info) {
		if (Spike.HIDDEN) {
			framebufferWidth = Spike.W;
			framebufferHeight = Spike.H;
		}
	}

	@Inject(method = "onFramebufferResize", at = @At("HEAD"), cancellable = true)
	private void spike$keepSize(CallbackInfo info) {
		if (Spike.HIDDEN) info.cancel();
	}
}
