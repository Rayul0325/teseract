package teseract.replay.mixin;

import net.minecraft.client.multiplayer.ClientPacketListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.replay.Chance;

/** A new world of a recording is there at once. The game would put up a loading screen in place of whatever is open, and draw it right away. */
@Mixin(ClientPacketListener.class)
abstract class ClientPacketListenerMixin {
	@Inject(method = "startWaitingForNewLevel", at = @At("HEAD"), cancellable = true)
	private void teseract$noWaiting(CallbackInfo info) {
		if (Chance.isHeld()) info.cancel();
	}
}
