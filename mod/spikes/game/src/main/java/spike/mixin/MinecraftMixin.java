package spike.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import spike.Spike;

@Mixin(Minecraft.class)
abstract class MinecraftMixin {
	@Inject(method = "tick", at = @At("HEAD"))
	private void spike$tickStart(CallbackInfo info) {
		Spike.tickStart();
	}

	@Inject(method = "tick", at = @At("TAIL"))
	private void spike$tickEnd(CallbackInfo info) {
		Spike.tickEnd();
	}

	@Inject(method = "runTick", at = @At("TAIL"))
	private void spike$frameEnd(CallbackInfo info) {
		Spike.frameEnd();
	}

	@Inject(method = "handleKeybinds", at = @At("HEAD"))
	private void spike$ownStart(CallbackInfo info) {
		Spike.ownDepth++;
	}

	@Inject(method = "handleKeybinds", at = @At("RETURN"))
	private void spike$ownEnd(CallbackInfo info) {
		Spike.ownDepth--;
	}
}
