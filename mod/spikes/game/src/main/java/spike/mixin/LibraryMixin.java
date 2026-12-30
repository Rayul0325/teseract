package spike.mixin;

import com.mojang.blaze3d.audio.Library;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import org.lwjgl.openal.ALC10;
import org.lwjgl.openal.SOFTLoopback;
import org.lwjgl.system.MemoryStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import spike.Sound;

/** Opens OpenAL's loopback device instead of the speakers. Nothing plays; samples come only when asked for. */
@Mixin(Library.class)
abstract class LibraryMixin {
	@Redirect(method = "tryOpenDevice", at = @At(value = "INVOKE", target = "Lorg/lwjgl/openal/ALC10;alcOpenDevice(Ljava/lang/CharSequence;)J"))
	private static long spike$loopback(CharSequence name) {
		if (!Sound.LOOPBACK) return ALC10.alcOpenDevice(name);
		return Sound.device = SOFTLoopback.alcLoopbackOpenDeviceSOFT((ByteBuffer) null);
	}

	@Inject(method = "createAttributes", at = @At("HEAD"), cancellable = true)
	private void spike$format(MemoryStack stack, boolean hrtf, CallbackInfoReturnable<IntBuffer> info) {
		if (!Sound.LOOPBACK) return;
		info.setReturnValue(stack.ints(SOFTLoopback.ALC_FORMAT_CHANNELS_SOFT, SOFTLoopback.ALC_STEREO_SOFT, SOFTLoopback.ALC_FORMAT_TYPE_SOFT, SOFTLoopback.ALC_SHORT_SOFT,
				ALC10.ALC_FREQUENCY, Sound.RATE, 6546, 0, 6554, Sound.LIMITER ? 1 : 0, 0));
	}
}
