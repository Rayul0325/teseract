package teseract.test.mixin;

import com.mojang.blaze3d.platform.MacosUtil;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** See {@link NoWindowMixin}. On a Mac there is no menu bar either. */
@Mixin(MacosUtil.class)
abstract class NoMenuMixin {
	@Inject(method = "disableCloseWindowMenuItem", at = @At("HEAD"), cancellable = true)
	private static void teseract$noMenu(CallbackInfo info) {
		if (System.getProperty("teseract.test.windowless") != null) info.cancel();
	}
}
