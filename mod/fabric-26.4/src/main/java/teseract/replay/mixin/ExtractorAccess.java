package teseract.replay.mixin;

import net.minecraft.client.SectionUpdateTracker;
import net.minecraft.client.renderer.extract.LevelExtractor;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(LevelExtractor.class)
public interface ExtractorAccess {
	@Accessor("sectionUpdateTracker")
	@Nullable SectionUpdateTracker teseract$tracker();
}
