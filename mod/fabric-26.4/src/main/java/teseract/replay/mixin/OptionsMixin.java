package teseract.replay.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.Options;
import org.spongepowered.asm.mixin.Mixin;
import teseract.replay.Replays;

@Mixin(Options.class)
abstract class OptionsMixin {
	@WrapMethod(method = "save")
	private void teseract$ownSettings(Operation<Void> original) {
		Replays.whileSaving(original::call);
	}
}
