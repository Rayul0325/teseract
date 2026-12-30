package teseract.replay.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.gui.Gui;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.replay.ReplayMenus;
import teseract.replay.Replays;

/** The screen of the recorded player moves with the ticks of the recording, and Escape opens the menu of the replay. */
@Mixin(Gui.class)
abstract class GuiMixin {
	@ModifyExpressionValue(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;isPaused()Z"))
	private boolean teseract$standsStill(boolean paused) {
		return paused || Replays.isOn();
	}

	@Inject(method = "setPauseScreen", at = @At("HEAD"), cancellable = true)
	private void teseract$menu(CallbackInfo info) {
		if (!Replays.isOn()) return;
		if (((Gui) (Object) this).screen() == null) ReplayMenus.pressedEscape();
		info.cancel();
	}

	/** The viewer has the hearts of the recorded player, but does not die with it. */
	@ModifyExpressionValue(method = "setScreen", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;isDeadOrDying()Z"))
	private boolean teseract$lives(boolean dead) {
		return dead && !Replays.isOn();
	}

	/** Nobody is there to hear it. */
	@Inject(method = "openChatScreen", at = @At("HEAD"), cancellable = true)
	private void teseract$noChat(CallbackInfo info) {
		if (Replays.isOn()) info.cancel();
	}
}
