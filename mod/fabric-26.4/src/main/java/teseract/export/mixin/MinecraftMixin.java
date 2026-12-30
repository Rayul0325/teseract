package teseract.export.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.api.device.GpuSurface;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.export.Canvas;
import teseract.export.Exports;
import teseract.preview.Previews;
import teseract.preview.Sights;
import teseract.worker.Worker;

/** After the mixins of the replay and of the camera, which have a lower priority and so come first at the same places. */
@Mixin(value = Minecraft.class, priority = 1100)
abstract class MinecraftMixin {
	@Inject(method = "runTick", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/sounds/SoundManager;updateSource(Lnet/minecraft/client/Camera;)V"))
	private void teseract$moved(CallbackInfo info) {
		Exports.moved();
	}

	@WrapOperation(method = "runTick", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;renderFrame(Z)V"))
	private void teseract$picture(Minecraft self, boolean advance, Operation<Void> original) {
		Exports.draw(() -> original.call(self, advance));
	}

	@WrapMethod(method = "runTick")
	private void teseract$breaks(boolean advance, Operation<Void> original) {
		try {
			original.call(advance);
		} catch (Throwable why) {
			Exports.breaks(why);
			Previews.breaks(why);
			Sights.breaks(why);
			Worker.breaks(why);
			throw why;
		}
	}

	/** Pictures of a video are not for the window. */
	@WrapWithCondition(method = "renderFrame", at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/api/device/GpuSurface;acquireNextTexture()V"))
	private boolean teseract$notOnTheWindow(GpuSurface surface) {
		return !Canvas.isOn();
	}

	/** What is seen was looked for, also by Sodium. That can be done without drawing. */
	@WrapWithCondition(method = "renderFrame", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;render()V"))
	private boolean teseract$draws(GameRenderer renderer) {
		return Exports.renders();
	}

	@Inject(method = "runTick", at = @At("TAIL"))
	private void teseract$roundEnded(CallbackInfo info) {
		Exports.roundEnded();
	}
}
