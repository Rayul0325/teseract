package teseract.editor.mixin;

import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.editor.EditorScreen;

/** While somebody flies in the picture, the mouse turns the camera and stays where it is, so that no edge of the screen stops it. */
@Mixin(MouseHandler.class)
abstract class MouseHandlerMixin {
	@Inject(method = "onMove", at = @At("HEAD"), cancellable = true)
	private void teseract$turns(long window, double x, double y, double right, double down, CallbackInfo info) {
		if (EditorScreen.turned(right, down)) info.cancel();
	}
}
