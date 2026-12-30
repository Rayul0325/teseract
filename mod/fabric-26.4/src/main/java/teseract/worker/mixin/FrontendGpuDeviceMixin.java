package teseract.worker.mixin;

import com.mojang.renderpearl.api.device.GpuSurface;
import com.mojang.renderpearl.frontend.FrontendGpuDevice;
import com.mojang.renderpearl.frontend.FrontendGpuSurface;
import java.util.function.BooleanSupplier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.worker.NoSurface;
import teseract.worker.Worker;

/** The one place both ways of drawing share: nothing of a hidden game is ever sent to a window. */
@Mixin(FrontendGpuDevice.class)
abstract class FrontendGpuDeviceMixin {
	@Inject(method = "createSurface", at = @At("HEAD"), cancellable = true)
	private void teseract$noSurface(long window, BooleanSupplier iconified, boolean dxgi, CallbackInfoReturnable<GpuSurface> info) {
		if (Worker.isActive()) info.setReturnValue(new FrontendGpuSurface(new NoSurface()));
	}
}
