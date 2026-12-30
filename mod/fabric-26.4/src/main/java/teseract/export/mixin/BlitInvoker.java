package teseract.export.mixin;

import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Draws a picture without its holes: the game leaves some where stars are. */
@Mixin(GuiGraphicsExtractor.class)
public interface BlitInvoker {
	@Invoker("innerBlit")
	void teseract$blit(GuiPipeline pipeline, GpuTextureView picture, GpuSampler sampler, int x0, int y0, int x1, int y1, float u0, float u1, float v0, float v1, int color);
}
