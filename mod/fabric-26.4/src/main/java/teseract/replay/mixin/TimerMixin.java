package teseract.replay.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import it.unimi.dsi.fastutil.floats.FloatUnaryOperator;
import net.minecraft.client.DeltaTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.replay.Replays;

/** How far the world is between two ticks, and how much time has passed for it. */
@Mixin(DeltaTracker.Timer.class)
abstract class TimerMixin {
	@Shadow
	private boolean frozen;

	@Inject(method = "getGameTimeDeltaPartialTick", at = @At("HEAD"), cancellable = true)
	private void teseract$partial(boolean ignoreFrozen, CallbackInfoReturnable<Float> info) {
		if (Replays.isOn()) info.setReturnValue(!ignoreFrozen && frozen ? 1 : Replays.partial());
	}

	@Inject(method = "getGameTimeDeltaTicks", at = @At("HEAD"), cancellable = true)
	private void teseract$passed(CallbackInfoReturnable<Float> info) {
		if (Replays.isOn()) info.setReturnValue(Replays.passed());
	}

	/** Menus go at their own speed, also if the recorded server ran slowly. */
	@WrapOperation(method = "advanceGameTime", at = @At(value = "INVOKE", target = "Lit/unimi/dsi/fastutil/floats/FloatUnaryOperator;apply(F)F"))
	private float teseract$menus(FloatUnaryOperator speed, float usual, Operation<Float> original) {
		return Replays.isOn() ? usual : original.call(speed, usual);
	}
}
