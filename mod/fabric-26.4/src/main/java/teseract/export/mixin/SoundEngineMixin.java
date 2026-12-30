package teseract.export.mixin;

import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundEngine;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundSource;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.export.Exports;

/** While a video is made, the sounds of the recording are not here but in the video. What the game does with them has to be done there. */
@Mixin(SoundEngine.class)
abstract class SoundEngineMixin {
	@Inject(method = "tick", at = @At("HEAD"))
	private void teseract$ticks(boolean paused, CallbackInfo info) {
		Exports.soundsTick();
	}

	@Inject(method = "stop(Lnet/minecraft/client/resources/sounds/SoundInstance;)V", at = @At("HEAD"))
	private void teseract$stops(SoundInstance sound, CallbackInfo info) {
		Exports.soundStops(sound);
	}

	@Inject(method = "stop(Lnet/minecraft/resources/Identifier;Lnet/minecraft/sounds/SoundSource;)V", at = @At("HEAD"))
	private void teseract$stopsAll(@Nullable Identifier name, @Nullable SoundSource source, CallbackInfo info) {
		Exports.soundStops(name, source);
	}
}
