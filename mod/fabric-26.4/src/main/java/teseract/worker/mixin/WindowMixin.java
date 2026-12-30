package teseract.worker.mixin;

import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.platform.WindowEventHandler;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.worker.HiddenWindow;
import teseract.worker.Worker;

/** The game makes its window hidden and shows it later. A hidden game never does, and its pictures have a size of their own. */
@Mixin(Window.class)
abstract class WindowMixin implements HiddenWindow.Resizable {
	@Shadow
	private int framebufferWidth;
	@Shadow
	private int framebufferHeight;
	@Shadow
	@Final
	private WindowEventHandler eventHandler;

	/** Full screen would bring the window up, and so would moving or resizing it on some systems. */
	@Inject(method = {"show", "setMode", "updateFullscreenIfChanged"}, at = @At("HEAD"), cancellable = true)
	private void teseract$neverShow(CallbackInfo info) {
		if (Worker.isActive()) info.cancel();
	}

	@Inject(method = "refreshFramebufferSize", at = @At("TAIL"))
	private void teseract$ownSize(CallbackInfo info) {
		if (!Worker.isActive()) return;
		framebufferWidth = HiddenWindow.width();
		framebufferHeight = HiddenWindow.height();
	}

	@Inject(method = "onFramebufferResize", at = @At("HEAD"), cancellable = true)
	private void teseract$keepSize(CallbackInfo info) {
		if (Worker.isActive()) info.cancel();
	}

	@Override
	public void teseract$resize() {
		framebufferWidth = HiddenWindow.width();
		framebufferHeight = HiddenWindow.height();
		eventHandler.framebufferSizeChanged();
	}
}
