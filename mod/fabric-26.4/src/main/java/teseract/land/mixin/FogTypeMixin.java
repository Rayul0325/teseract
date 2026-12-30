package teseract.land.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.client.Camera;
import net.minecraft.world.level.material.FogType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import teseract.land.Land;

@Mixin(Camera.class)
abstract class FogTypeMixin {
	@ModifyReturnValue(method = "getFogType", at = @At("RETURN"))
	private FogType teseract$around(FogType real) {
		return Land.around(real);
	}
}
