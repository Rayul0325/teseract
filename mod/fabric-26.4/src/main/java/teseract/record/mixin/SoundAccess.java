package teseract.record.mixin;

import net.minecraft.client.resources.sounds.AbstractSoundInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The values before the game picks one of several files, which has its own. */
@Mixin(AbstractSoundInstance.class)
public interface SoundAccess {
	@Accessor("volume")
	float teseract$volume();

	@Accessor("pitch")
	float teseract$pitch();
}
