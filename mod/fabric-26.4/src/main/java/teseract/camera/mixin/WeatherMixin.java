package teseract.camera.mixin;

import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import teseract.camera.SceneLight;

@Mixin(Level.class)
abstract class WeatherMixin {
	@ModifyVariable(method = {"getRainLevel", "getThunderLevel"}, at = @At("HEAD"), argsOnly = true)
	private float teseract$ofThisFrame(float partial) {
		return SceneLight.weather(partial);
	}
}
