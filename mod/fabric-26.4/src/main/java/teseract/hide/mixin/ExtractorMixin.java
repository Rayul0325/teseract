package teseract.hide.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import teseract.hide.Hide;

/** The game draws some without asking {@link DispatcherMixin}, such as what its own player rides. */
@Mixin(LevelExtractor.class)
abstract class ExtractorMixin {
	@ModifyReturnValue(method = "isEntityVisible", at = @At("RETURN"))
	private boolean teseract$hidden(boolean seen, @Local(argsOnly = true) Entity who) {
		return seen && !Hide.hides(who);
	}
}
