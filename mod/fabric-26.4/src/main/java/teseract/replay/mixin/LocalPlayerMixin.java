package teseract.replay.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.level.material.FogType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import teseract.replay.Replays;
import teseract.replay.Viewer;

/** The viewer has no body of its own that moves, steps or sends anything. {@link Viewer} puts it where the camera is. */
@Mixin(LocalPlayer.class)
abstract class LocalPlayerMixin {
	@WrapMethod(method = "tick")
	private void teseract$standsStill(Operation<Void> original) {
		if (!Replays.isOn()) original.call();
	}

	@ModifyReturnValue(method = "isUnderWater", at = @At("RETURN"))
	private boolean teseract$atTheCamera(boolean under) {
		return Replays.isOn() ? Replays.shown().viewer().isUnder() : under;
	}

	/** Eyes get used to water after half a minute. Those of a camera are used to it, from the frame in which it dives. */
	@ModifyReturnValue(method = "getWaterVision", at = @At("RETURN"))
	private float teseract$clear(float vision) {
		return Replays.isOn() ? Minecraft.getInstance().gameRenderer.mainCamera().getFogType() == FogType.WATER ? 1 : 0 : vision;
	}
}
