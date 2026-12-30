package teseract.record.mixin;

import net.minecraft.world.entity.ai.control.BodyRotationControl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Since when the head of a creature has been steady, after which its body turns. */
@Mixin(BodyRotationControl.class)
public interface BodyAccess {
	@Accessor("headStableTime")
	int teseract$ticks();

	@Accessor("headStableTime")
	void teseract$ticks(int ticks);

	@Accessor("lastStableYHeadRot")
	float teseract$head();

	@Accessor("lastStableYHeadRot")
	void teseract$head(float direction);
}
