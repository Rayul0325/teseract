package teseract.record.mixin;

import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.record.Capture;

/** Every sound begins here, also the player's own steps, which take a way of their own. */
@Mixin(SoundEngine.class)
abstract class SoundEngineMixin {
	@Inject(method = "play", at = @At("HEAD"))
	private void teseract$sound(SoundInstance sound, CallbackInfoReturnable<SoundEngine.PlayResult> info) {
		Capture.sound(sound);
	}
}
