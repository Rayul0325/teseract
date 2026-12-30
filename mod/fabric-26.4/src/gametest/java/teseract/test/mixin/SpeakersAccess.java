package teseract.test.mixin;

import java.util.Map;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** What the game is playing on the speakers. */
@Mixin(SoundEngine.class)
public interface SpeakersAccess {
	@Accessor("instanceToChannel")
	Map<SoundInstance, ?> teseract$playing();
}
