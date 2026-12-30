package spike.mixin;

import net.minecraft.client.resources.sounds.AbstractSoundInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The raw numbers. getVolume() and getPitch() need a chosen sound file and fail before that. */
@Mixin(AbstractSoundInstance.class)
public interface SoundInstanceAccess {
	@Accessor("volume") float spike$volume();

	@Accessor("pitch") float spike$pitch();
}
