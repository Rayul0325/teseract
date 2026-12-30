package teseract.camera.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.renderer.blockentity.BlockEntityWithBoundingBoxRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import teseract.replay.Replays;

/** Spectators see the outlines of structure blocks. A camera in a replay does not. */
@Mixin(BlockEntityWithBoundingBoxRenderer.class)
abstract class BoxesMixin {
	@ModifyExpressionValue(method = "extract", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;isSpectator()Z"))
	private static boolean teseract$asAnybody(boolean spectator) {
		return Replays.isOn() ? Replays.shown().viewer().seesAsSpectator() : spectator;
	}
}
