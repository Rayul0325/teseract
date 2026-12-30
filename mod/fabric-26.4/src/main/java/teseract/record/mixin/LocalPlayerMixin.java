package teseract.record.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import teseract.record.Capture;

/** What happens while the player ticks (steps, landing, splashes) is the player's own action. */
@Mixin(LocalPlayer.class)
abstract class LocalPlayerMixin {
	@WrapMethod(method = "tick")
	private void teseract$own(Operation<Void> original) {
		Capture.ownBegins();
		try {
			original.call();
		} finally {
			Capture.ownEnds();
		}
	}
}
