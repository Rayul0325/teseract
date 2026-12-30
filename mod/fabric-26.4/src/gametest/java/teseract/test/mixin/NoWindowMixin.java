package teseract.test.mixin;

import com.mojang.renderpearl.frontend.FrontendGpuDevice;
import com.mojang.renderpearl.frontend.FrontendGpuSurface;
import java.util.function.BooleanSupplier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.worker.NoSurface;

/** Lets a game of the user, not a hidden one, run on a computer nobody is signed in to. */
@Mixin(FrontendGpuDevice.class)
abstract class NoWindowMixin {
	@Inject(method = "createSurface", at = @At("HEAD"), cancellable = true)
	private void teseract$noSurface(long window, BooleanSupplier iconified, boolean dxgi, CallbackInfoReturnable<Object> info) {
		if (System.getProperty("teseract.test.windowless") != null) info.setReturnValue(new FrontendGpuSurface(new NoSurface()));
	}
}
