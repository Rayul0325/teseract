package teseract.air.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import teseract.air.Air;

/** What {@link GameRendererMixin} is for the game. Sodium does not look at the settings of the frame but at those of the user, and would want a picture of the sky that this frame does not have. */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.ShaderChunkRenderer", remap = false)
abstract class SodiumFogMixin {
	@ModifyExpressionValue(method = "begin", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/OptionInstance;get()Ljava/lang/Object;"), remap = false, require = 0)
	private Object teseract$oneColor(Object improved) {
		return Air.hasOneFog() ? Boolean.FALSE : improved;
	}
}
