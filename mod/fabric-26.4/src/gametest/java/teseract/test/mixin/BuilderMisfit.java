package teseract.test.mixin;

import net.minecraft.client.renderer.chunk.SectionCompiler;
import org.spongepowered.asm.mixin.Mixin;

/** Empty: {@link teseract.test.Misfit} does the work. */
@Mixin(SectionCompiler.class)
abstract class BuilderMisfit {}
