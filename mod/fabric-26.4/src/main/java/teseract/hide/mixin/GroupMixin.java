package teseract.hide.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleGroup;
import org.spongepowered.asm.mixin.Mixin;
import teseract.hide.Hide;
import teseract.hide.Made;
import teseract.replay.Replays;

/** What comes out of a particle, such as the sparks of a firework, is from the same creature. */
@Mixin(ParticleGroup.class)
abstract class GroupMixin {
	@WrapMethod(method = "tickParticle")
	private void teseract$by(Particle one, Operation<Void> original) {
		if (Replays.isOn() && one instanceof Made made && made.teseract$maker() != null) Hide.by(made.teseract$maker(), () -> original.call(one));
		else original.call(one);
	}
}
