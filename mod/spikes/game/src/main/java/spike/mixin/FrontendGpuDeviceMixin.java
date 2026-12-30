package spike.mixin;

import com.mojang.renderpearl.api.device.GpuSurface;
import com.mojang.renderpearl.frontend.FrontendGpuDevice;
import com.mojang.renderpearl.frontend.FrontendGpuSurface;
import java.util.function.BooleanSupplier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import spike.NoSurface;
import spike.Spike;

/** One place for both graphics modes: nothing is ever sent to a window. */
@Mixin(FrontendGpuDevice.class)
abstract class FrontendGpuDeviceMixin {
	@Inject(method = "createSurface", at = @At("HEAD"), cancellable = true)
	private void spike$noSurface(long window, BooleanSupplier iconified, boolean dxgi, CallbackInfoReturnable<GpuSurface> info) {
		if (Spike.HIDDEN) info.setReturnValue(new FrontendGpuSurface(new NoSurface()));
	}
}
