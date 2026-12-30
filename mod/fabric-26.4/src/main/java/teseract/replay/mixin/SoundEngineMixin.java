package teseract.replay.mixin;

import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.resources.sounds.TickableSoundInstance;
import net.minecraft.client.sounds.SoundEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.replay.Replays;

/** All sounds begin here. */
@Mixin(SoundEngine.class)
abstract class SoundEngineMixin {
	@Inject(method = "play", at = @At("HEAD"), cancellable = true)
	private void teseract$sound(SoundInstance sound, CallbackInfoReturnable<SoundEngine.PlayResult> info) {
		if (Replays.keepsQuiet(sound)) info.setReturnValue(SoundEngine.PlayResult.NOT_STARTED);
	}

	/** These wait for the next tick of the sounds, which may be far away in a replay. */
	@Inject(method = "queueTickingSound", at = @At("HEAD"), cancellable = true)
	private void teseract$later(TickableSoundInstance sound, CallbackInfo info) {
		if (Replays.keepsLater(sound)) info.cancel();
	}
}
