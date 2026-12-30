package teseract.camera.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.renderer.texture.SpriteContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import teseract.replay.Replays;

/**
 * Sodium leaves out textures that nobody has looked at since their last tick. A replay sets all of them to where they belong at its tick, many ticks at once, and Sodium took them
 * for not looked at: lava and water stayed at some other moment.
 */
@Mixin(SpriteContents.AnimationState.class)
abstract class MovingTextureMixin {
	@Shadow
	private boolean isDirty;

	@WrapMethod(method = "needsToDraw")
	private boolean teseract$always(Operation<Boolean> original) {
		return isDirty && Replays.isOn() || original.call();
	}
}
