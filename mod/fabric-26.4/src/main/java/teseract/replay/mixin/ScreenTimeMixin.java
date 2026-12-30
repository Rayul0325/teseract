package teseract.replay.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.gui.Hud;
import net.minecraft.client.gui.components.LerpingBossEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import teseract.replay.Replays;

/** Bars of bosses that glide and hearts that blink. */
@Mixin({LerpingBossEvent.class, Hud.class})
abstract class ScreenTimeMixin {
	@ModifyExpressionValue(method = {"<init>*", "setProgress", "getProgress", "tickPlayerHealth"}, at = @At(value = "INVOKE", target = "Lnet/minecraft/util/Util;getMillis()J"))
	private long teseract$time(long real) {
		return Replays.millis(real);
	}
}
