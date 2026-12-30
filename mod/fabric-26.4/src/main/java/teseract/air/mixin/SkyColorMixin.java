package teseract.air.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.renderer.LevelRenderer;
import org.joml.Vector4f;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import teseract.air.Air;

/**
 * Where no sky is drawn, one sees what the picture was filled with, and the game fills it with the color of the fog. Only here it becomes that of the sky: Sodium reads the same field
 * later in the frame, for the fog on the land.
 */
@Mixin(LevelRenderer.class)
abstract class SkyColorMixin {
	@ModifyExpressionValue(method = "lambda$addMainPass$0", at = @At(value = "FIELD", target = "Lnet/minecraft/client/renderer/fog/FogData;color:Lorg/joml/Vector4f;", opcode = Opcodes.GETFIELD))
	private Vector4f teseract$ofTheScene(Vector4f fog) {
		Vector4f sky = Air.sky();
		return sky == null ? fog : sky;
	}
}
