package spike.mixin;

import net.minecraft.client.player.RemotePlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import spike.Replay;

/** The recorded player is moved exactly, not smoothed, just before it ticks so its walk animation is right too. */
@Mixin(RemotePlayer.class)
abstract class RemotePlayerMixin {
	@Inject(method = "tick", at = @At("HEAD"))
	private void spike$move(CallbackInfo info) {
		Replay.moveRecorded((RemotePlayer) (Object) this);
	}
}
