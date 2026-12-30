package teseract.camera.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.Projection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import teseract.camera.Shots;

/** Hands are stretched like the rest of the picture. */
@Mixin(GameRenderer.class)
abstract class HudShapeMixin {
	@WrapOperation(method = "render3dHud", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/Projection;setupPerspective(FFFFF)V"))
	private void teseract$shape(Projection self, float near, float far, float fov, float width, float height, Operation<Void> original) {
		original.call(self, near, far, fov, Shots.aspect(width / height) * height, height);
	}
}
