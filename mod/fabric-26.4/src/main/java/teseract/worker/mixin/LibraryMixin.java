package teseract.worker.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.audio.Library;
import java.nio.IntBuffer;
import org.lwjgl.system.MemoryStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.worker.SilentSound;
import teseract.worker.Worker;

@Mixin(Library.class)
abstract class LibraryMixin {
	@WrapOperation(method = "tryOpenDevice", at = @At(value = "INVOKE", target = "Lorg/lwjgl/openal/ALC10;alcOpenDevice(Ljava/lang/CharSequence;)J"))
	private static long teseract$notTheSpeakers(CharSequence name, Operation<Long> original) {
		return Worker.isActive() ? SilentSound.open() : original.call(name);
	}

	@Inject(method = "createAttributes", at = @At("HEAD"), cancellable = true)
	private void teseract$format(MemoryStack stack, boolean hrtf, CallbackInfoReturnable<IntBuffer> info) {
		if (Worker.isActive()) info.setReturnValue(SilentSound.attributes(stack));
	}
}
