package teseract.camera.mixin;

import net.minecraft.core.SectionPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.replay.Replays;
import teseract.replay.SodiumLand;

/** If Sodium is there: see {@link SodiumLand}. */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager", remap = false)
abstract class SodiumChangesMixin {
	@Inject(method = "scheduleRebuild(IIIZ)V", at = @At("HEAD"), remap = false, require = 0)
	private void teseract$changed(int x, int y, int z, boolean byPlayer, CallbackInfo info) {
		if (Replays.current() != null) SodiumLand.changed(this, x, y, z);
	}

	/** From here Sodium goes through all land instead of looking for it from the camera on. */
	@Inject(method = "isOutOfGraph", at = @At("RETURN"), cancellable = true, remap = false, require = 0)
	private void teseract$outside(SectionPos camera, CallbackInfoReturnable<Boolean> info) {
		if (!info.getReturnValueZ() && Replays.isOn() && SodiumLand.isAtTheEnd(camera)) info.setReturnValue(true);
	}
}
