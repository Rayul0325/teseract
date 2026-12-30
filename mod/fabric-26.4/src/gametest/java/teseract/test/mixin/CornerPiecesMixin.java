package teseract.test.mixin;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.test.RecordBench;

/** See {@code RecordParts}. */
@Mixin(targets = "teseract.core.Corner", remap = false)
abstract class CornerPiecesMixin {
	@Inject(method = "draw", at = @At("HEAD"), cancellable = true)
	private static void teseractTest$pieces(GuiGraphicsExtractor graphics, CallbackInfo info) {
		if (RecordBench.draws(graphics)) info.cancel();
	}
}
