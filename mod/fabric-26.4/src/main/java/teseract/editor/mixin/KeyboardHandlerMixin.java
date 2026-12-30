package teseract.editor.mixin;

import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.input.KeyEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.editor.EditorScreen;
import teseract.editor.Inside;

/** Without its screen the editor still hears the keys that lead back to it. With it, a screenshot waits for a frame without lines over the picture. */
@Mixin(KeyboardHandler.class)
abstract class KeyboardHandlerMixin {
	@Inject(method = "keyPress", at = @At("HEAD"), cancellable = true)
	private void teseract$inside(long window, int action, KeyEvent event, CallbackInfo info) {
		if (action != 0 && (Inside.pressed(event) || EditorScreen.pressed(event))) info.cancel();
	}
}
