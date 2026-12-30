package teseract.hand.mixin;

import com.mojang.blaze3d.platform.Window;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A window has no icon on a Mac. 1.16.5 with the newer LWJGL takes that for an error and waits for a click on a box. */
@Mixin(Window.class)
abstract class IconMixin {
	@Inject(method = "setIcon", at = @At("HEAD"), cancellable = true)
	private void hand$none(CallbackInfo info) {
		info.cancel();
	}
}
