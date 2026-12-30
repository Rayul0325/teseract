package teseract.export.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.blaze3d.platform.Window;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import teseract.export.Canvas;

/** While a picture of a video is drawn, the game takes its size for that of the window. */
@Mixin(Window.class)
abstract class WindowMixin {
	@ModifyReturnValue(method = "getWidth", at = @At("RETURN"))
	private int teseract$width(int own) {
		return Canvas.isOn() ? Canvas.width() : own;
	}

	@ModifyReturnValue(method = "getHeight", at = @At("RETURN"))
	private int teseract$height(int own) {
		return Canvas.isOn() ? Canvas.height() : own;
	}

	@ModifyReturnValue(method = "getGuiScale", at = @At("RETURN"))
	private int teseract$scale(int own) {
		return Canvas.isOn() ? Canvas.scale() : own;
	}

	@ModifyReturnValue(method = "getGuiScaledWidth", at = @At("RETURN"))
	private int teseract$scaledWidth(int own) {
		return Canvas.isOn() ? Math.ceilDiv(Canvas.width(), Canvas.scale()) : own;
	}

	@ModifyReturnValue(method = "getGuiScaledHeight", at = @At("RETURN"))
	private int teseract$scaledHeight(int own) {
		return Canvas.isOn() ? Math.ceilDiv(Canvas.height(), Canvas.scale()) : own;
	}
}
