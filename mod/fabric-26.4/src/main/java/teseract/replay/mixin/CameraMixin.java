package teseract.replay.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.client.Camera;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.replay.Replays;
import teseract.replay.Viewer;

/** A camera that is not the eyes of anybody. */
@Mixin(Camera.class)
abstract class CameraMixin {
	@Shadow
	@Final
	private Quaternionf rotation;

	@Shadow
	@Final
	private Vector3f forwards;

	@Shadow
	@Final
	private Vector3f up;

	@Shadow
	@Final
	private Vector3f left;

	@Shadow
	private boolean detached;

	@Shadow
	private float fovModifier;

	@Shadow
	private float oldFovModifier;

	@Shadow
	protected abstract void setRotation(float yaw, float pitch);

	@Shadow
	protected abstract void setPosition(Vec3 position);

	@Inject(method = "alignWithEntity", at = @At("TAIL"))
	private void teseract$place(float partial, CallbackInfo info) {
		if (!Replays.isOn()) return;
		Viewer.Camera camera = Replays.shown().viewer().camera();
		if (camera == null) return;
		setPosition(new Vec3(camera.x(), camera.y(), camera.z()));
		setRotation(camera.yaw(), camera.pitch());
		detached = false;
		// The game's own way is off by a hundredth of a degree when it looks south, because cosines are worked out from sines as floats. That is many pixels for a narrow angle of view.
		rotation.set(new Quaterniond().rotationYXZ(Math.PI - Math.toRadians(camera.yaw()), -Math.toRadians(camera.pitch()), 0).rotateZ(-Math.toRadians(camera.roll())));
		new Vector3f(0, 0, -1).rotate(rotation, forwards);
		new Vector3f(0, 1, 0).rotate(rotation, up);
		new Vector3f(-1, 0, 0).rotate(rotation, left);
	}

	/** Nobody runs or flies with a body here. The angle is exactly the one in the settings, unless it is somebody's eyes. */
	@Inject(method = "calculateFov", at = @At("HEAD"))
	private void teseract$noBody(float partial, CallbackInfoReturnable<Float> info) {
		if (Replays.isOn() && Replays.shown().viewer().camera() != null) fovModifier = oldFovModifier = 1;
	}

	@ModifyReturnValue(method = "calculateFov", at = @At("RETURN"))
	private float teseract$fov(float fov) {
		if (!Replays.isOn()) return fov;
		double wanted = Replays.shown().viewer().fov();
		return Double.isNaN(wanted) ? fov : (float) wanted;
	}
}
