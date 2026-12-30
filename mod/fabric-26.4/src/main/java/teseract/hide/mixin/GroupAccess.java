package teseract.hide.mixin;

import java.util.Queue;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleGroup;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ParticleGroup.class)
public interface GroupAccess {
	@Accessor("particles")
	Queue<Particle> teseract$queue();

	@Mutable
	@Final
	@Accessor("particles")
	void teseract$queue(Queue<Particle> particles);
}
