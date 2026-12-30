package teseract.worker.mixin;

import com.mojang.blaze3d.platform.MessageBox;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.worker.Worker;

/** A hidden game that cannot start writes down why instead of asking the user, who never started it. */
@Mixin(MessageBox.class)
abstract class MessageBoxMixin {
	@Inject(method = "error", at = @At("HEAD"), cancellable = true)
	private static void teseract$noBox(String message, CallbackInfo info) {
		if (!Worker.isActive()) return;
		teseract$write(message);
		info.cancel();
	}

	@Inject(method = "errorWithContinue", at = @At("HEAD"), cancellable = true)
	private static void teseract$goOn(String message, CallbackInfoReturnable<Boolean> info) {
		if (!Worker.isActive()) return;
		teseract$write(message);
		info.setReturnValue(true);
	}

	@Unique
	private static void teseract$write(String message) {
		LoggerFactory.getLogger("teseract").error("The hidden game wanted to show: {}", message);
	}
}
