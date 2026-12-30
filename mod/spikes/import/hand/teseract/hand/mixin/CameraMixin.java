package teseract.hand.mixin;

import net.minecraft.client.Camera;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.hand.Hand;

/** Keeps the camera at a place for a picture, whatever is played. */
@Mixin(Camera.class)
abstract class CameraMixin {
	@Shadow
	private boolean detached;

	@Shadow
	protected abstract void setRotation(float yaw, float pitch);

	@Shadow
	protected abstract void setPosition(double x, double y, double z);

	@Inject(method = "alignWithEntity", at = @At("TAIL"))
	private void hand$look(float partial, CallbackInfo info) {
		if (Hand.look == null) return;
		detached = true;
		setRotation((float) Hand.look[3], (float) Hand.look[4]);
		setPosition(Hand.look[0], Hand.look[1], Hand.look[2]);
	}
}
