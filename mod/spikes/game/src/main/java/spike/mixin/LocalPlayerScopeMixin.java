package spike.mixin;

import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import spike.Spike;

/** What happens inside the player's own tick (steps, landing, splashes) is the player's own action. */
@Mixin(LocalPlayer.class)
abstract class LocalPlayerScopeMixin {
	@Inject(method = "tick", at = @At("HEAD"))
	private void spike$start(CallbackInfo info) {
		Spike.ownDepth++;
	}

	@Inject(method = "tick", at = @At("RETURN"))
	private void spike$end(CallbackInfo info) {
		Spike.ownDepth--;
	}
}
