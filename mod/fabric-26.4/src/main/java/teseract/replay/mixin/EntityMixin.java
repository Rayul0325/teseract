package teseract.replay.mixin;

import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.replay.Replays;

/** Recorded places take effect after the game has moved a thing along its way and before the thing itself ticks. */
@Mixin(Entity.class)
abstract class EntityMixin {
	@Inject(method = "commonTick", at = @At("TAIL"))
	private void teseract$place(CallbackInfo info) {
		Replays.beforeTick((Entity) (Object) this);
	}
}
