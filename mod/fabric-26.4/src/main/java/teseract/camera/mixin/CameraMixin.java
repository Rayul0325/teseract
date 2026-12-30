package teseract.camera.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.camera.Shots;

/** The replay has put the camera to its place. This takes away what else the game lets the viewer's body and settings do to it. */
@Mixin(Camera.class)
abstract class CameraMixin {
	@Shadow
	private float fov;

	@WrapOperation(method = "update", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Camera;setupPerspective(FFFFF)V"))
	private void teseract$shape(Camera self, float near, float far, float fov, float width, float height, Operation<Void> original) {
		original.call(self, near, far, fov, Shots.aspect(width / height) * height, height);
	}

	@ModifyArg(method = "createCullFrustum", at = @At(value = "INVOKE", target = "Lorg/joml/Matrix4f;perspective(FFFFZ)Lorg/joml/Matrix4f;"), index = 1)
	private float teseract$shapeOfWhatIsSeen(float aspect) {
		return Shots.aspect(aspect);
	}

	/** Whether water covers the view is asked at the corners of the picture. They are those of the scene's angle of view, not of the one in the settings. */
	@ModifyArg(method = "calculateFogType", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Camera;getNearPlane(F)Lnet/minecraft/client/Camera$NearPlane;"))
	private float teseract$corners(float usual) {
		return Shots.isExact() ? fov : usual;
	}

	/** No steps, no blows. */
	@Inject(method = "extractRenderState", at = @At("TAIL"))
	private void teseract$steady(CameraRenderState state, DeltaTracker time, CallbackInfo info) {
		if (!Shots.isExact()) return;
		state.entityRenderState.isLiving = false;
		state.entityRenderState.isPlayer = false;
	}
}
