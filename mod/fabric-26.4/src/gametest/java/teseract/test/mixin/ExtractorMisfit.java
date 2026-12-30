package teseract.test.mixin;

import net.minecraft.client.renderer.extract.LevelExtractor;
import org.spongepowered.asm.mixin.Mixin;

/** Empty: {@link teseract.test.Misfit} does the work. */
@Mixin(LevelExtractor.class)
abstract class ExtractorMisfit {}
