package spike.mixin;

import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import spike.Spike;

/** The game grabs the mouse when a world opens; a hidden game must not. */
@Mixin(MouseHandler.class)
abstract class MouseHandlerMixin {
	@Inject(method = "grabMouse", at = @At("HEAD"), cancellable = true)
	private void spike$noGrab(CallbackInfo info) {
		if (Spike.HIDDEN) info.cancel();
	}
}
