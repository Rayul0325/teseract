package teseract.replay.mixin;

import net.minecraft.client.renderer.texture.SpriteContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Where a moving texture is in its round. */
@Mixin(SpriteContents.AnimationState.class)
public interface AnimationAccess {
	@Accessor("frame")
	int teseract$frame();

	@Accessor("frame")
	void teseract$frame(int frame);

	@Accessor("subFrame")
	int teseract$part();

	@Accessor("subFrame")
	void teseract$part(int part);

	@Accessor("isDirty")
	void teseract$changed(boolean on);
}
