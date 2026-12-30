package teseract.hide.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.particle.TrackingEmitter;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import teseract.hide.Hide;
import teseract.replay.Replays;

/** The sparks of a hard blow and of a totem stay with the one they are about. */
@Mixin(TrackingEmitter.class)
abstract class EmitterMixin {
	@Shadow
	@Final
	private Entity entity;

	@WrapMethod(method = "tick")
	private void teseract$by(Operation<Void> original) {
		if (Replays.isOn()) Hide.by(entity, () -> original.call());
		else original.call();
	}
}
