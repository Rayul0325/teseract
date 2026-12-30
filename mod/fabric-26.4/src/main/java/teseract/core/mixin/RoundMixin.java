package teseract.core.mixin;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import teseract.core.Flat;

/** The game knows where a rectangle is and what it is cut off by. {@link Flat} says what it looks like. */
@Mixin(GuiGraphicsExtractor.class)
abstract class RoundMixin {
	@ModifyArg(method = "innerFill", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/state/gui/GuiRenderState;addGuiElement(Lnet/minecraft/client/renderer/state/gui/GuiElementRenderState;)V"), require = 0)
	private GuiElementRenderState teseract$shape(GuiElementRenderState plain) {
		return Flat.shaped(plain);
	}
}
