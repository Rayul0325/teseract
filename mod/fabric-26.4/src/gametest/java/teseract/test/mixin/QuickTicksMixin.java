package teseract.test.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import teseract.test.HourCheck;

/** The player's game never ticks more than 20 times in a second, whatever the server does. For a long recording that is a long wait. */
@Mixin(Minecraft.class)
abstract class QuickTicksMixin {
	@ModifyReturnValue(method = "getTickTargetMillis", at = @At("RETURN"))
	private float teseract$quick(float millis) {
		Minecraft game = (Minecraft) (Object) this;
		return HourCheck.isQuick() && game.level != null ? Math.min(millis, game.level.tickRateManager().millisecondsPerTick()) : millis;
	}
}
