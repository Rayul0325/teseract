package spike.mixin;

import net.minecraft.client.DeltaTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import spike.Clock;
import spike.Spike;

/** Frame-exact game time: whole ticks and the part of a tick come from the frame number, not from a clock. */
@Mixin(DeltaTracker.Timer.class)
abstract class TimerMixin {
	@Shadow private float deltaTicks;
	@Shadow private float deltaTickResidual;
	@Shadow private float realtimeDeltaTicks;

	@Inject(method = "advanceGameTime", at = @At("HEAD"), cancellable = true)
	private void spike$ticks(long ms, CallbackInfoReturnable<Integer> info) {
		if (Spike.frozen) {
			deltaTicks = 0;
			deltaTickResidual = 1;
			info.setReturnValue(0);
		} else if (Clock.fps > 0) {
			long before = Clock.frame * 20 / Clock.fps;
			Clock.frame++;
			long after = Clock.frame * 20 / Clock.fps;
			deltaTicks = 20F / Clock.fps;
			deltaTickResidual = (float) (Clock.frame * 20 % Clock.fps) / Clock.fps;
			info.setReturnValue((int) (after - before));
		}
	}

	@Inject(method = "advanceRealTime", at = @At("HEAD"), cancellable = true)
	private void spike$real(long ms, CallbackInfo info) {
		if (Clock.fps > 0) {
			realtimeDeltaTicks = 20F / Clock.fps;
			info.cancel();
		}
	}

	@Inject(method = "getGameTimeDeltaPartialTick", at = @At("HEAD"), cancellable = true)
	private void spike$partial(boolean ignoreFrozen, CallbackInfoReturnable<Float> info) {
		if (!Float.isNaN(Spike.forcedPartial)) info.setReturnValue(Spike.forcedPartial);
	}
}
