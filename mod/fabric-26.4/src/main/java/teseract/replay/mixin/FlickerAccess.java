package teseract.replay.mixin;

import net.minecraft.client.renderer.LightmapRenderStateExtractor;
import net.minecraft.util.RandomSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The light of torches flickers by chance. */
@Mixin(LightmapRenderStateExtractor.class)
public interface FlickerAccess {
	@Accessor("randomSource")
	RandomSource teseract$random();
}
