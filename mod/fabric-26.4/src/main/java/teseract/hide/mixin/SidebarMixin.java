package teseract.hide.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.gui.Hud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import teseract.replay.Replays;

/** A team can have a scoreboard of its own. The viewer is in no team. */
@Mixin(Hud.class)
abstract class SidebarMixin {
	@ModifyExpressionValue(method = "extractScoreboardSidebar", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;getScoreboardName()Ljava/lang/String;"))
	private String teseract$whoseTeam(String own) {
		String recorded = Replays.isOn() ? Replays.shown().viewer().recorderName() : null;
		return recorded == null ? own : recorded;
	}
}
