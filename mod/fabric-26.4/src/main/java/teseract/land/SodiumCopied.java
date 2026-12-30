package teseract.land;

import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.DataLayer;
import org.jspecify.annotations.Nullable;

/** The same as Sodium makes it: with the light, and it knows where it is. */
public interface SodiumCopied extends Copied {
	SectionPos teseract$at();

	@Nullable DataLayer teseract$light(LightLayer layer);
}
