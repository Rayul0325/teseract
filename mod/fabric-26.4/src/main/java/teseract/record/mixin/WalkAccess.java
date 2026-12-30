package teseract.record.mixin;

import net.minecraft.world.entity.WalkAnimationState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Where the legs are. The game's own method for it gives another number for small creatures. */
@Mixin(WalkAnimationState.class)
public interface WalkAccess {
	@Accessor("position")
	float teseract$walked();

	@Accessor("position")
	void teseract$walked(float position);
}
