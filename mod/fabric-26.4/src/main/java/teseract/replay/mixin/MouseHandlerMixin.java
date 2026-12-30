package teseract.replay.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.player.LocalPlayer;
import org.joml.Vector2i;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.replay.Replays;

/** The mouse turns the camera, and the wheel changes how fast it flies. */
@Mixin(MouseHandler.class)
abstract class MouseHandlerMixin {
	@WrapOperation(method = "turnPlayer", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;turn(DD)V"))
	private void teseract$turn(LocalPlayer player, double x, double y, Operation<Void> original) {
		if (Replays.isOn()) Replays.shown().viewer().turned(x, y);
		else original.call(player, x, y);
	}

	@Inject(method = "onScroll", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;isSpectator()Z"), cancellable = true)
	private void teseract$faster(CallbackInfo info, @Local Vector2i wheel) {
		if (!Replays.isOn()) return;
		Replays.shown().viewer().scrolled(wheel.y);
		info.cancel();
	}
}
