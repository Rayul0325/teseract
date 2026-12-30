package teseract.replay.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.replay.ReplayKeys;
import teseract.replay.Replays;
import teseract.worker.Worker;

/**
 * In a replay the game's own ticks only move its menus. The world moves when the replay says so, right before a frame is drawn.
 */
@Mixin(Minecraft.class)
abstract class MinecraftMixin {
	@ModifyExpressionValue(method = "tick", at = @At(value = "FIELD", target = "Lnet/minecraft/client/Minecraft;pause:Z"))
	private boolean teseract$standsStill(boolean paused) {
		return paused || Replays.isOn();
	}

	@WrapWithCondition(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/sounds/MusicManager;tick()V"))
	private boolean teseract$noMusic(net.minecraft.client.sounds.MusicManager music) {
		return !Replays.isOn();
	}

	@WrapWithCondition(method = "runTick", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/resources/model/sprite/AtlasManager;tick()V"))
	private boolean teseract$byTheTick(net.minecraft.client.resources.model.sprite.AtlasManager textures) {
		return !Replays.isOn();
	}

	@Inject(method = "runTick", at = @At(value = "CONSTANT", args = "stringValue=Render"))
	private void teseract$frame(CallbackInfo info) {
		Replays.frame();
	}

	@WrapMethod(method = "renderFrame")
	private void teseract$making(boolean advance, Operation<Void> original) {
		Replays.making(() -> original.call(advance));
	}

	@Inject(method = "runTick", at = @At("TAIL"))
	private void teseract$drawn(CallbackInfo info) {
		Replays.frameEnded();
	}

	/** Nobody presses keys in a hidden game. */
	@WrapMethod(method = "handleKeybinds")
	private void teseract$keys(Operation<Void> original) {
		if (!Replays.isOn()) original.call();
		else if (!Worker.isActive()) ReplayKeys.handle((Minecraft) (Object) this);
	}

	/** Points at nothing, unless it is what the recorded player pointed at. */
	@WrapMethod(method = "pick")
	private void teseract$pick(float partial, Operation<Void> original) {
		Minecraft self = (Minecraft) (Object) this;
		if (!Replays.isOn() || Replays.shown().viewer().showsHud()) {
			original.call(partial);
			return;
		}
		self.hitResult = null;
		self.crosshairPickEntity = null;
	}

	/** Nothing is missed while the user looks at another window. */
	@Inject(method = "pauseIfInactive", at = @At("HEAD"), cancellable = true)
	private void teseract$goesOn(CallbackInfo info) {
		if (Replays.isOn()) info.cancel();
	}

	@Inject(method = "disconnect(Lnet/minecraft/client/gui/screens/Screen;ZZ)V", at = @At("HEAD"))
	private void teseract$leaves(Screen screen, boolean keepPacks, boolean stopSound, CallbackInfo info) {
		Replays.leaving();
	}

	@Inject(method = "disconnect(Lnet/minecraft/client/gui/screens/Screen;ZZ)V", at = @At("RETURN"))
	private void teseract$left(Screen screen, boolean keepPacks, boolean stopSound, CallbackInfo info) {
		Replays.left();
	}
}
