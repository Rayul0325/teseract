package spike.mixin;

import java.util.concurrent.CompletableFuture;
import net.minecraft.client.sounds.SoundBufferLibrary;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import spike.Sound;

/**
 * Sound files load on another thread; a frame-exact sound must wait for them.
 * Hooked here and not in SoundEngine.play, where Fabric's sound API already redirects the same call.
 */
@Mixin(SoundBufferLibrary.class)
abstract class SoundBufferLibraryMixin {
	@Inject(method = {"getCompleteBuffer", "getStream"}, at = @At("RETURN"))
	private void spike$wait(CallbackInfoReturnable<CompletableFuture<?>> info) {
		if (Sound.LOOPBACK) info.getReturnValue().join();
	}
}
