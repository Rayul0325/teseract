package teseract.air.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import teseract.air.Air;

/** Sky, light, fog, rain and shader packs all ask here. */
@Mixin(Level.class)
abstract class WeatherMixin {
	@ModifyReturnValue(method = "getRainLevel", at = @At("RETURN"))
	private float teseract$rain(float real) {
		return (Object) this instanceof ClientLevel ? Air.rain(real) : real;
	}

	@ModifyReturnValue(method = "getThunderLevel", at = @At("RETURN"))
	private float teseract$thunder(float real) {
		return (Object) this instanceof ClientLevel ? Air.thunder(real) : real;
	}
}
