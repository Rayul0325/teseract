package teseract.bench.mixin;

import com.mojang.renderpearl.frontend.FrontendGpuDevice;
import com.mojang.renderpearl.frontend.FrontendGpuSurface;
import java.util.function.BooleanSupplier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.bench.NoScreen;

/** Lets a game run without a screen, if it is asked to. */
@Mixin(FrontendGpuDevice.class)
abstract class NoScreenMixin {
	@Inject(method = "createSurface", at = @At("HEAD"), cancellable = true)
	private void teseractBench$noScreen(long window, BooleanSupplier iconified, boolean dxgi, CallbackInfoReturnable<Object> info) {
		if (NoScreen.WANTED) info.setReturnValue(new FrontendGpuSurface(new NoScreen()));
	}
}
