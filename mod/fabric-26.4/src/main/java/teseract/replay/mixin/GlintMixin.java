package teseract.replay.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.renderer.rendertype.TextureTransform;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import teseract.replay.Replays;

/** The shine of enchanted things. */
@Mixin(TextureTransform.class)
abstract class GlintMixin {
	@ModifyExpressionValue(method = "setupGlintTexturing", at = @At(value = "INVOKE", target = "Lnet/minecraft/util/Util;getMillis()J"))
	private static long teseract$time(long real) {
		return Replays.millis(real);
	}
}
