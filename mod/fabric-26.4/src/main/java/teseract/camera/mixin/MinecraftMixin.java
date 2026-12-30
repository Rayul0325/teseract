package teseract.camera.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.camera.Shots;

/** The replay has brought the world to its moment. The game puts its ears to the camera before it moves the camera, so they would be a frame late. */
@Mixin(Minecraft.class)
abstract class MinecraftMixin {
	@Inject(method = "runTick", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/sounds/SoundManager;updateSource(Lnet/minecraft/client/Camera;)V"))
	private void teseract$begin(CallbackInfo info) {
		Shots.begin((Minecraft) (Object) this);
	}
}
