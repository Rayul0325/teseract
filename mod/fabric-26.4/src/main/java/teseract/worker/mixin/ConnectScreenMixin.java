package teseract.worker.mixin;

import net.minecraft.client.gui.screens.ConnectScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.worker.Worker;

/** A hidden game only plays recordings. It never joins a server. */
@Mixin(ConnectScreen.class)
abstract class ConnectScreenMixin {
	@Inject(method = "startConnecting", at = @At("HEAD"), cancellable = true)
	private static void teseract$stayHome(CallbackInfo info) {
		if (Worker.isActive()) info.cancel();
	}
}
