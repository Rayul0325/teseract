package spike.mixin;

import com.mojang.blaze3d.platform.MacosUtil;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import spike.Spike;

/** With SDL's offscreen driver a Mac has no menu bar for this program, and the game crashes looking for it. */
@Mixin(MacosUtil.class)
abstract class MacosUtilMixin {
	@Inject(method = "disableCloseWindowMenuItem", at = @At("HEAD"), cancellable = true)
	private static void spike$noMenu(CallbackInfo info) {
		if (Spike.HIDDEN) info.cancel();
	}
}
