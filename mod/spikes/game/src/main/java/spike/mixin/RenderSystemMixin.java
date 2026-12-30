package spike.mixin;

import net.minecraft.util.TimeSource;
import com.mojang.blaze3d.systems.RenderSystem;
import org.lwjgl.sdl.SDLHints;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import spike.Spike;

/** On a Mac: no Dock icon and never the front program. Must be set before SDL starts. */
@Mixin(RenderSystem.class)
abstract class RenderSystemMixin {
	@Inject(method = "initBackendSystem", at = @At("HEAD"))
	private static void spike$background(CallbackInfoReturnable<TimeSource.NanoTimeSource> info) {
		if (Spike.HIDDEN) SDLHints.SDL_SetHint("SDL_MAC_BACKGROUND_APP", "1");
	}
}
