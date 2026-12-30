package teseract.hide.mixin;

import net.minecraft.client.particle.Particle;
import net.minecraft.core.particles.ParticleType;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import teseract.hide.Made;

@Mixin(Particle.class)
abstract class ParticleMixin implements Made {
	@Unique
	private @Nullable ParticleType<?> teseract$kind;

	@Unique
	private @Nullable Object teseract$maker;

	@Override
	public @Nullable ParticleType<?> teseract$kind() {
		return teseract$kind;
	}

	@Override
	public void teseract$kind(ParticleType<?> kind) {
		teseract$kind = kind;
	}

	@Override
	public @Nullable Object teseract$maker() {
		return teseract$maker;
	}

	@Override
	public void teseract$maker(@Nullable Object maker) {
		teseract$maker = maker;
	}
}
