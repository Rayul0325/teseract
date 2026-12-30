package teseract.replay.mixin;

import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** How much a boss darkens the sky, in the last two ticks. */
@Mixin(GameRenderer.class)
public interface DarkeningAccess {
	@Accessor("bossOverlayWorldDarkening")
	float teseract$darkening();

	@Accessor("bossOverlayWorldDarkening")
	void teseract$darkening(float now);

	@Accessor("bossOverlayWorldDarkeningO")
	void teseract$darkeningBefore(float before);
}
