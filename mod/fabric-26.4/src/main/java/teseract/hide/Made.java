package teseract.hide;

import net.minecraft.core.particles.ParticleType;
import org.jspecify.annotations.Nullable;

/** What a particle does not know by itself: its kind, and what it comes from: a creature, or the state of a block. Null if nobody knows. */
public interface Made {
	@Nullable ParticleType<?> teseract$kind();

	void teseract$kind(ParticleType<?> kind);

	@Nullable Object teseract$maker();

	void teseract$maker(@Nullable Object maker);
}
