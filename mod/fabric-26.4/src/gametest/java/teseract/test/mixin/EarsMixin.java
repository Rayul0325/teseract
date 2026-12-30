package teseract.test.mixin;

import com.mojang.blaze3d.audio.ListenerTransform;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.sounds.SoundEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import teseract.test.DrawnWith;

@Mixin(SoundEngine.class)
abstract class EarsMixin {
	@ModifyExpressionValue(method = "updateSource", at = @At(value = "NEW", target = "com/mojang/blaze3d/audio/ListenerTransform"))
	private ListenerTransform teseract$look(ListenerTransform told) {
		DrawnWith.toldEars = told.position();
		DrawnWith.toldForward = told.forward();
		DrawnWith.toldUp = told.up();
		return told;
	}
}
