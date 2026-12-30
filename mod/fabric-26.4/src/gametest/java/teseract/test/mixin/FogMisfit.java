package teseract.test.mixin;

import net.minecraft.client.renderer.fog.FogRenderer;
import org.spongepowered.asm.mixin.Mixin;

/** Empty: {@link teseract.test.Misfit} does the work. */
@Mixin(FogRenderer.class)
abstract class FogMisfit {}
