package teseract.camera.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.fog.environment.AtmosphericFogEnvironment;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import teseract.camera.SceneLight;
import teseract.camera.Shots;

@Mixin(AtmosphericFogEnvironment.class)
abstract class RainFogMixin {
	@Shadow
	private float rainFogMultiplier;

	/** What the game had before a scene came, or -1. It goes on from there when the scene is left. */
	@Unique
	private float teseract$before = -1;

	@WrapMethod(method = "updateRainFogState")
	private void teseract$ofThisFrame(Camera camera, ClientLevel level, DeltaTracker time, Operation<Void> original) {
		if (Shots.isOn()) {
			if (teseract$before < 0) teseract$before = rainFogMultiplier;
			rainFogMultiplier = SceneLight.rainFog(level, camera);
			return;
		}
		if (teseract$before >= 0) rainFogMultiplier = teseract$before;
		teseract$before = -1;
		original.call(camera, level, time);
	}
}
