package teseract.replay.mixin;

import net.minecraft.client.particle.SpellParticle;
import net.minecraft.util.RandomSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** All bits of potions share one chance. */
@Mixin(SpellParticle.class)
public interface SpellAccess {
	@Accessor("RANDOM")
	static RandomSource teseract$random() {
		throw new AssertionError();
	}
}
