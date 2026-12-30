package teseract.test.mixin;

import net.minecraft.client.renderer.chunk.SectionCompiler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.test.Slow;

/** The building of one piece of land, on threads of its own. See {@link Slow}. */
@Mixin(SectionCompiler.class)
abstract class SlowBuildMixin {
	@Inject(method = "compile", at = @At("HEAD"))
	private void teseractTest$slow(CallbackInfoReturnable<Object> info) {
		Slow.building();
	}
}
