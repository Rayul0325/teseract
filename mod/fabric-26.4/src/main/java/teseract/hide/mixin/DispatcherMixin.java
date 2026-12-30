package teseract.hide.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import teseract.hide.Hide;

/** Here, too, because Iris looks for those who throw a shadow by itself. */
@Mixin(EntityRenderDispatcher.class)
abstract class DispatcherMixin {
	@ModifyReturnValue(method = "shouldRender", at = @At("RETURN"))
	private boolean teseract$hidden(boolean seen, @Local(argsOnly = true) Entity who) {
		return seen && !Hide.hides(who);
	}
}
