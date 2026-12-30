package teseract.camera.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.client.ClientClockManager;
import net.minecraft.world.clock.ClockInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import teseract.camera.SceneLight;

/** How late it is in a picture. Ticks of the recording see the recorded time. */
@Mixin(ClientClockManager.ClientClockInstance.class)
abstract class ClockMixin {
	@ModifyReturnValue(method = "totalTicks", at = @At("RETURN"))
	private long teseract$ofTheScene(long real) {
		return SceneLight.shown((ClockInstance) this, real);
	}
}
