package teseract.camera.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.renderer.fog.environment.LavaFogEnvironment;
import net.minecraft.client.renderer.fog.environment.PowderedSnowFogEnvironment;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import teseract.replay.Replays;

/** Spectators see through lava and snow. A camera in a replay does not. */
@Mixin({LavaFogEnvironment.class, PowderedSnowFogEnvironment.class})
abstract class FluidFogMixin {
	@ModifyExpressionValue(method = "setupFog", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;isSpectator()Z"))
	private boolean teseract$asAnybody(boolean spectator) {
		return Replays.isOn() ? Replays.shown().viewer().seesAsSpectator() : spectator;
	}
}
