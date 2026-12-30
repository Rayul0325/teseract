package teseract.camera.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.world.attribute.EnvironmentAttribute;
import net.minecraft.world.attribute.EnvironmentAttributeProbe;
import org.spongepowered.asm.mixin.Mixin;
import teseract.camera.SceneLight;

/** What the sky, the fog and the light are at the camera. */
@Mixin(EnvironmentAttributeProbe.class)
abstract class ProbeMixin {
	@WrapMethod(method = "getValue")
	private <V> V teseract$ofThisFrame(EnvironmentAttribute<V> attribute, float partial, Operation<V> original) {
		return SceneLight.isOn() ? SceneLight.value(attribute) : original.call(attribute, partial);
	}
}
