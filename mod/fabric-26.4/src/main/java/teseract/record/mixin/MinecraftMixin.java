package teseract.record.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.record.Capture;
import teseract.record.KeptPicture;
import teseract.record.Recording;

/** Keys that become actions, the ways a world ends, and pictures the player takes. */
@Mixin(Minecraft.class)
abstract class MinecraftMixin {
	@WrapMethod(method = "handleKeybinds")
	private void teseract$own(Operation<Void> original) {
		Capture.ownBegins();
		try {
			original.call();
		} finally {
			Capture.ownEnds();
		}
	}

	@Inject(method = "disconnect(Lnet/minecraft/client/gui/screens/Screen;ZZ)V", at = @At("HEAD"))
	private void teseract$leaves(Screen screen, boolean keepPacks, boolean stopSound, CallbackInfo info) {
		Recording.leftWorld();
	}

	@Inject(method = "clearClientLevel", at = @At("HEAD"))
	private void teseract$saysAnew(Screen screen, CallbackInfo info) {
		Recording.saysAnew();
	}

	@Inject(method = "emergencySaveAndCrash", at = @At("HEAD"))
	private void teseract$crashes(CallbackInfo info) {
		Recording.gameCrashes();
	}

	@WrapOperation(method = "handleGlobalKeyPress", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Screenshot;grab(Lnet/minecraft/client/Minecraft;Z)V"))
	private void teseract$picture(Minecraft game, boolean panorama, Operation<Void> original) {
		KeptPicture.take(() -> original.call(game, panorama));
	}

	@Inject(method = "runTick", at = @At("TAIL"))
	private void teseract$drawn(CallbackInfo info) {
		KeptPicture.drawn();
	}
}
